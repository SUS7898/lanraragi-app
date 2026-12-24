package com.sus7898.lrrviewer.ui.reader

import android.graphics.Bitmap
import android.view.ViewConfiguration
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.MutatePriority
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewConfigurationCompat
import coil3.compose.SubcomposeAsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageSize
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val WEBTOON_MAX_ZOOM = 3f

/** How long a jump waits for the sizes of its target pages (a download on a slow server may take longer). */
private const val JUMP_SIZE_WAIT_MS = 3_000L

/**
 * Continuous vertical scrolling (webtoon) reader.
 *
 * Rows come from [buildWebtoonItems]: pages whose size is unknown show a placeholder while the size is read
 * ([onNeedSize]); normal pages are laid out with their real aspect ratio (so Coil decodes to the composable
 * size and the scroll position does not jump); pages taller than [MAX_TILE_HEIGHT_PX] are split into bands
 * decoded with BitmapRegionDecoder, so an 800×20000 strip never becomes one bitmap.
 *
 * Zoom is a *layout* zoom: the column is laid out `scale` times wider than the viewport inside a horizontal
 * scroller, so heights, scroll range, tap zones and tile sharpness all follow the zoom (no graphicsLayer).
 */
@Composable
fun WebtoonReader(
    pages: List<String>,
    pageSizes: Map<Int, PageSize>,
    store: PageImageStore,
    initialPage: Int,
    jumpEvents: SharedFlow<Int>,
    scrollEvents: SharedFlow<PageStep>,
    wheelEvents: SharedFlow<Float>,
    onNeedSize: (Int) -> Unit,
    sizeFailures: Set<Int>,
    onRetrySize: (Int) -> Unit,
    onPageChanged: (Int) -> Unit,
    onTap: (TapZone) -> Unit,
    onLongPress: (Int) -> Unit = {},
    gapDp: Int = 0,
    autoScroll: Boolean = false,
    autoScrollSpeed: Int = 3,
    onAutoScrollEnd: () -> Unit = {},
    /** A step forward from the very end. */
    onPastEdge: (PageStep) -> Unit = {},
    /** The user scrolled forward (finger, tap, key, wheel), not a jump to a page. */
    onForward: () -> Unit = {},
) {
    val items = remember(pages.size, pageSizes) { buildWebtoonItems(pages.size, pageSizes) }
    // Gesture handlers live in pointerInput(Unit) blocks: read the latest rows/callbacks, never the first composition's.
    val currentItems by rememberUpdatedState(items)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnAutoScrollEnd by rememberUpdatedState(onAutoScrollEnd)
    val currentOnPastEdge by rememberUpdatedState(onPastEdge)
    val currentOnForward by rememberUpdatedState(onForward)
    val currentSizeFailures by rememberUpdatedState(sizeFailures)
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = items.firstIndexOfPage(initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) ?: 0,
    )

    /** At the end for good: not on a placeholder that is about to grow into the real last page. */
    fun atEnd(): Boolean {
        val last = currentItems.lastOrNull()
        return !listState.canScrollForward && !(last is WebtoonItem.Pending && last.page !in currentSizeFailures)
    }
    val dragDensity = LocalDensity.current
    val dragWatcher = remember(dragDensity) {
        DragWatcher(
            vertical = { true },
            forwardSign = { -1f },
            forwardPx = with(dragDensity) { 24.dp.toPx() },
            pullPx = with(dragDensity) { 48.dp.toPx() },
            onForward = { currentOnForward() },
            onPull = { if (atEnd()) currentOnPastEdge(PageStep(forward = true, source = StepSource.PULL)) },
        )
    }

    LaunchedEffect(listState, items) {
        // At the very bottom a short last page is never the first visible row: report the last page then.
        snapshotFlow { if (!listState.canScrollForward && items.isNotEmpty()) items.lastIndex else listState.firstVisibleItemIndex }
            .collect { index -> items.getOrNull(index)?.let { onPageChanged(it.page) } }
    }
    // A page of unknown size is a short placeholder row. Jumping onto it near the end clamps the scroll, and when the
    // row grows to its real height the list stays put: End on a new book stopped at the top of the last page.
    // So read the sizes of the target and the next two pages first (briefly; a broken page does not hold the jump).
    LaunchedEffect(jumpEvents) {
        jumpEvents.collect { p ->
            val wanted = p..minOf(p + 2, currentItems.lastOrNull()?.page ?: p)
            wanted.forEach(onNeedSize)
            withTimeoutOrNull(JUMP_SIZE_WAIT_MS) {
                snapshotFlow {
                    currentItems.none { it is WebtoonItem.Pending && it.page in wanted && it.page !in currentSizeFailures }
                }.first { it }
            }
            currentItems.firstIndexOfPage(p)?.let { scrollIgnoringInterruption { listState.scrollToItem(it) } }
        }
    }
    // Taps on the top/bottom zones and page keys scroll by a fraction of the viewport, not by whole (tall) items.
    LaunchedEffect(scrollEvents) {
        var scrolledAt = Long.MIN_VALUE
        scrollEvents.collect { step ->
            val viewport = listState.layoutInfo.viewportSize.height
            if (viewport <= 0) return@collect
            if (step.forward && !listState.canScrollForward) {
                // Pressed at the end, not on the way to it: quick presses queue up behind the running scroll.
                if (step.at >= scrolledAt && atEnd()) currentOnPastEdge(step)
                return@collect
            }
            if (step.forward) currentOnForward()
            scrollIgnoringInterruption { listState.animateScrollBy(viewport * if (step.forward) SCROLL_FRACTION else -SCROLL_FRACTION) }
            scrolledAt = System.nanoTime()
        }
    }
    // The wheel moves without animation: a touchpad sends many small steps, and the platform's step size feels native.
    val context = LocalContext.current
    val wheelStepPx = remember { ViewConfigurationCompat.getScaledVerticalScrollFactor(ViewConfiguration.get(context), context) }
    LaunchedEffect(wheelEvents) {
        var lastWheelAt = 0L
        wheelEvents.collect { notches ->
            val now = System.currentTimeMillis()
            val sameGesture = now - lastWheelAt <= WHEEL_GESTURE_MS
            lastWheelAt = now
            if (notches > 0f && !listState.canScrollForward) {
                if (!sameGesture && atEnd()) currentOnPastEdge(PageStep(forward = true, source = StepSource.PULL))
                return@collect
            }
            if (notches > 0f) currentOnForward()
            scrollIgnoringInterruption { listState.scrollBy(notches * wheelStepPx) }
        }
    }
    // Read sizes for the rows on screen and the next two, so tall pages are tiled before they are reached.
    LaunchedEffect(listState, items) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
            .distinctUntilChanged()
            .collect { visible ->
                val last = visible.lastOrNull() ?: return@collect
                (visible + listOf(last + 1, last + 2))
                    .mapNotNull { items.getOrNull(it) }
                    .filterIsInstance<WebtoonItem.Pending>()
                    .forEach { onNeedSize(it.page) }
            }
    }

    BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(dragWatcher)) {
        val viewportWidthPx = constraints.maxWidth
        val density = LocalDensity.current

        // Auto-scroll: one long scroll block that a finger drag (higher priority) cancels; resume once the user lets go.
        LaunchedEffect(autoScroll, autoScrollSpeed) {
            if (!autoScroll) return@LaunchedEffect
            val pxPerSecond = autoScrollPxPerSecond(autoScrollSpeed, density.density)
            while (isActive) {
                snapshotFlow { listState.isScrollInProgress }.first { !it }
                try {
                    listState.scroll(MutatePriority.Default) {
                        var last = withFrameNanos { it }
                        while (listState.canScrollForward) {
                            val now = withFrameNanos { it }
                            scrollBy((now - last) / 1_000_000_000f * pxPerSecond)
                            last = now
                        }
                    }
                    if (!listState.canScrollForward) { currentOnAutoScrollEnd(); break }
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                    delay(700)
                }
            }
        }
        val scope = rememberCoroutineScope()
        var scale by remember { mutableFloatStateOf(1f) }
        val hScroll = rememberScrollState()
        var viewportSize by remember { mutableStateOf(IntSize.Zero) }

        /** Zooms around the viewport centre: item heights change with the width, so re-anchor the list. */
        fun applyZoom(zoomChange: Float) {
            val old = scale
            val new = (old * zoomChange).coerceIn(1f, WEBTOON_MAX_ZOOM)
            if (new == old) return
            val ratio = new / old
            val index = listState.firstVisibleItemIndex
            val offset = listState.firstVisibleItemScrollOffset
            val centerY = listState.layoutInfo.viewportSize.height / 2f
            val centerX = viewportWidthPx / 2f
            scale = new
            scope.launch {
                val targetX = ((hScroll.value + centerX) * ratio - centerX).roundToInt().coerceAtLeast(0)
                listState.scrollToItem(index, (offset * ratio + centerY * (ratio - 1f)).roundToInt().coerceAtLeast(0))
                // The wider column is laid out on the next frame; scrolling before that would clamp to the old max.
                withFrameNanos { }
                hScroll.scrollTo(targetX.coerceAtMost(hScroll.maxValue))
            }
        }
        val transformState = rememberTransformableState { zoomChange, _, _ -> applyZoom(zoomChange) }

        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { viewportSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { offset -> currentOnTap(zoneOf(offset, viewportSize, vertical = true)) },
                        onDoubleTap = { if (scale != 1f) applyZoom(1f / scale) else applyZoom(2f) },
                        onLongPress = { offset ->
                            // Rows are laid out in viewport y coordinates (zoom only widens the column).
                            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { offset.y.toInt() in it.offset until it.offset + it.size }
                            row?.let { currentItems.getOrNull(it.index) }?.let { currentOnLongPress(it.page) }
                        },
                    )
                }
                .transformable(transformState, canPan = { false })
                .horizontalScroll(hScroll),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .requiredWidth(with(density) { (viewportWidthPx * scale).toDp() })
                    .fillMaxHeight(),
            ) {
                itemsIndexed(items, key = { _, it -> it.key }) { index, item ->
                    Box(if (gapDp > 0 && items.isPageEnd(index)) Modifier.padding(bottom = gapDp.dp) else Modifier) {
                        when (item) {
                            is WebtoonItem.Pending -> PendingPage(failed = item.page in sizeFailures, onRetry = { onRetrySize(item.page) })
                            is WebtoonItem.Whole -> WholePage(url = pages[item.page], aspect = item.aspect)
                            is WebtoonItem.Tile -> TileBand(store = store, url = pages[item.page], tile = item)
                        }
                    }
                }
            }
        }
    }
}

/** A row whose page size is not known yet. [failed]: the file could not be read, which only a new download can fix. */
@Composable
private fun PendingPage(failed: Boolean, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(PENDING_ASPECT), contentAlignment = Alignment.Center) {
        if (failed) LoadError(onRetry = onRetry) else CircularProgressIndicator(color = Color.White)
    }
}

/** A page that fits in one bitmap: Coil decodes it at the size of this composable (width × width/aspect). */
@Composable
private fun WholePage(url: String, aspect: Float) {
    val context = LocalContext.current
    var retry by remember(url) { mutableIntStateOf(0) }
    val request = remember(url, retry) {
        ImageRequest.Builder(context).data(url).memoryCacheKeyExtra("retry", retry.toString())
            // A retry downloads again instead of reading a broken file back from the disk cache.
            .apply { if (retry > 0) diskCachePolicy(CachePolicy.WRITE_ONLY) }
            .build()
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = null,
        // Not FillWidth: a very narrow page gets a row wider than itself (MIN_ROW_ASPECT), and its lower part would be cut off.
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().aspectRatio(aspect),
        loading = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        },
        error = { LoadError(onRetry = { retry++ }) },
    )
}

private sealed interface TileState {
    data object Loading : TileState
    data class Ready(val bitmap: Bitmap) : TileState
    data object Failed : TileState
}

/** One horizontal band of a tall page, decoded from the cached file with BitmapRegionDecoder. */
@Composable
private fun TileBand(store: PageImageStore, url: String, tile: WebtoonItem.Tile) {
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(tile.aspect)) {
        val targetWidthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val sample = sampleSizeFor(tile.width, targetWidthPx)
        var retry by remember(url, tile.index) { mutableIntStateOf(0) }
        var state by remember(url, tile.index, sample, retry) { mutableStateOf<TileState>(TileState.Loading) }
        LaunchedEffect(url, tile.index, sample, retry) {
            val bitmap = runCatching { store.decodeRegion(url, tile.top, tile.width, tile.height, sample) }.getOrNull()
            state = if (bitmap != null) TileState.Ready(bitmap) else TileState.Failed
        }
        when (val s = state) {
            is TileState.Ready -> Image(
                bitmap = s.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxSize(),
            )
            TileState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (tile.index == 0) CircularProgressIndicator(color = Color.White)
            }
            TileState.Failed -> LoadError(onRetry = { store.evict(url); retry++ })
        }
    }
}

@Composable
private fun LoadError(onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = Color.White)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onRetry) { Text("다시 시도") }
    }
}
