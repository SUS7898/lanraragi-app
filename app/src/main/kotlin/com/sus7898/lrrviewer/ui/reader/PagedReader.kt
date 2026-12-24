package com.sus7898.lrrviewer.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.sus7898.lrrviewer.data.FitMode
import com.sus7898.lrrviewer.data.PageSize
import com.sus7898.lrrviewer.data.ReadingMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

/** A page this big is decoded for the visible slot only. */
private const val HEAVY_PAGE_PIXELS = 20_000_000L

/**
 * Page-flip reader for LTR / RTL / vertical modes. One zoomable image per page; in landscape (with the
 * setting on) two portrait pages share a slot as a spread, RTL putting the earlier page on the right.
 */
@Composable
fun PagedReader(
    pages: List<String>,
    pageSizes: Map<Int, PageSize>,
    initialPage: Int,
    mode: ReadingMode,
    fitMode: FitMode,
    twoPageLandscape: Boolean,
    coverAlone: Boolean,
    jumpEvents: SharedFlow<Int>,
    onNeedSize: (Int) -> Unit,
    onPageChanged: (Int) -> Unit,
    onTap: (TapZone) -> Unit,
    animatePageTurn: Boolean = true,
    onLongPress: (Int) -> Unit = {},
    stepEvents: SharedFlow<PageStep> = MutableSharedFlow(),
    /** A step past the last or before the first slot. */
    onPastEdge: (PageStep) -> Unit = {},
    /** The user turned a page forward (swipe, tap, key, wheel), not a jump to a page. */
    onForward: () -> Unit = {},
) {
    val currentMode by rememberUpdatedState(mode)
    val currentOnPastEdge by rememberUpdatedState(onPastEdge)
    val currentOnForward by rememberUpdatedState(onForward)
    val pullPx = with(LocalDensity.current) { 48.dp.toPx() }
    // Swiping on at the last page: the pager has nothing left to scroll there. Page turns are reported further down.
    val dragWatcher = remember(pullPx) {
        DragWatcher(
            vertical = { currentMode == ReadingMode.VERTICAL },
            forwardSign = { if (currentMode == ReadingMode.RTL) 1f else -1f },
            forwardPx = Float.MAX_VALUE,
            pullPx = pullPx,
            onForward = {},
            onPull = { currentOnPastEdge(PageStep(forward = true, source = StepSource.PULL)) },
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(dragWatcher)) {
        val twoPage = twoPageLandscape && mode != ReadingMode.VERTICAL && maxWidth > maxHeight
        val spreads = remember(pages.size, pageSizes, twoPage, coverAlone) { buildSpreads(pages.size, pageSizes, twoPage, coverAlone) }
        var currentPage by remember { mutableIntStateOf(initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) }
        val pagerState = rememberPagerState(initialPage = spreads.indexOfPage(currentPage)) { spreads.size }

        /** Slot a running jump goes to: arriving there is not a page turn. */
        val jumpSlot = remember { mutableIntStateOf(-1) }

        // Spreads are rebuilt when sizes arrive or the orientation changes: stay on the same *page*.
        LaunchedEffect(spreads) {
            val target = spreads.indexOfPage(currentPage)
            if (pagerState.currentPage != target) scrollIgnoringInterruption { pagerState.scrollToPage(target) }
            var first = true // the slot shown already
            snapshotFlow { pagerState.currentPage }.collect { index ->
                val spread = spreads.getOrNull(index) ?: return@collect
                val before = currentPage
                // The final slot reports its last page so the archive counts as finished (end card, history).
                currentPage = when {
                    index == spreads.lastIndex -> spread.pages.last()
                    currentPage !in spread.pages -> spread.first
                    else -> currentPage
                }
                if (!first && currentPage > before && index != jumpSlot.intValue) currentOnForward()
                first = false
                jumpSlot.intValue = -1
                onPageChanged(currentPage)
                if (twoPage) {
                    // Know the shape of the pages ahead so a scanned double page is shown alone before it is reached.
                    for (p in spread.first - 2..spread.pages.last() + 4) if (p in pages.indices) onNeedSize(p)
                }
            }
        }
        // These two collectors deliberately survive a rebuild of the spreads: restarting them would cancel a running page turn
        // (the pager stays stuck between two slots) and lose a key pressed during the restart.
        val currentSpreads by rememberUpdatedState(spreads)
        val currentAnimate by rememberUpdatedState(animatePageTurn)
        LaunchedEffect(stepEvents) {
            var turnedAt = Long.MIN_VALUE
            stepEvents.collect { step ->
                val target = pagerState.currentPage + if (step.forward) 1 else -1
                if (target in currentSpreads.indices) {
                    if (step.forward) currentOnForward()
                    scrollIgnoringInterruption {
                        if (currentAnimate) pagerState.animateScrollToPage(target) else pagerState.scrollToPage(target)
                    }
                    turnedAt = System.nanoTime()
                } else if (step.at >= turnedAt) {
                    // Pressed on the last page, not on the way to it: quick presses queue up behind the page turns.
                    currentOnPastEdge(step)
                }
            }
        }
        LaunchedEffect(jumpEvents, pages.size) {
            jumpEvents.collect { p ->
                if (p in pages.indices) {
                    currentPage = p
                    val target = currentSpreads.indexOfPage(p)
                    if (target != pagerState.currentPage) jumpSlot.intValue = target
                    // Neighbouring slot (tap / key) slides like a page turn; longer jumps (slider, TOC) are instant.
                    scrollIgnoringInterruption {
                        if (currentAnimate && kotlin.math.abs(target - pagerState.currentPage) == 1) pagerState.animateScrollToPage(target)
                        else pagerState.scrollToPage(target)
                    }
                    // A finger drag can refuse the jump. The page on screen stays current then, or the next rebuild of the
                    // spreads would jump there after all.
                    currentSpreads.getOrNull(pagerState.currentPage)?.let { shown ->
                        if (currentPage !in shown.pages) currentPage = shown.first
                    }
                }
            }
        }

        val contentScale = when (fitMode) {
            FitMode.FIT -> ContentScale.Fit
            FitMode.FILL_WIDTH -> ContentScale.FillWidth
            FitMode.FILL_HEIGHT -> ContentScale.FillHeight
        }
        val vertical = mode == ReadingMode.VERTICAL
        // Not spreads[it]: both pagers share pagerState. Switching spreads to "세로 넘김" in landscape changes the slot count,
        // and the leaving pager recalculates its keys once with the new count and its old list (TROUBLESHOOTING I-4).
        val slotKey: (Int) -> Any = { spreads.getOrNull(it)?.key ?: it }
        // One decoder of a big progressive JPEG holds over 100 MB natively and two-page mode keeps six pages composed: on 2 GB of
        // RAM the system killed the app while it was on screen (TROUBLESHOOTING I-5). With big pages only the visible slot stays.
        val neighbourSlots = if (remember(pageSizes) { pageSizes.values.any { it.pixels >= HEAVY_PAGE_PIXELS } }) 0 else 1
        val slotContent: @Composable (Int) -> Unit = { index ->
            val spread = spreads[index]
            if (!spread.isDouble) {
                ReaderPage(
                    url = pages[spread.first],
                    contentScale = contentScale,
                    alignment = Alignment.Center,
                    onTap = { offset, size, bounds -> onTap(zoneOf(offset, size, vertical, bounds)) },
                    onLongPress = { onLongPress(spread.first) },
                )
            } else {
                val ordered = if (mode == ReadingMode.RTL) spread.pages.reversed() else spread.pages
                SpreadSlot(
                    urls = ordered.map { pages[it] },
                    contentScale = contentScale,
                    onTap = onTap,
                    onLongPress = { slot -> onLongPress(ordered[slot]) },
                )
            }
        }

        if (vertical) {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = neighbourSlots,
                key = slotKey,
            ) { slotContent(it) }
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = neighbourSlots,
                reverseLayout = mode == ReadingMode.RTL,
                key = slotKey,
            ) { slotContent(it) }
        }
    }
}

/** Two pages side by side meeting in the middle; tap zones are measured on the whole slot, not per page. */
@Composable
private fun SpreadSlot(urls: List<String>, contentScale: ContentScale, onTap: (TapZone) -> Unit, onLongPress: (Int) -> Unit) {
    var slotSize by remember { mutableStateOf(IntSize.Zero) }
    Row(Modifier.fillMaxSize().onSizeChanged { slotSize = it }) {
        urls.forEachIndexed { slot, url ->
            Box(Modifier.weight(1f).fillMaxHeight()) {
                ReaderPage(
                    url = url,
                    contentScale = contentScale,
                    alignment = if (slot == 0) Alignment.CenterEnd else Alignment.CenterStart,
                    onTap = { offset, size, bounds ->
                        val dx = slot * size.width.toFloat()
                        val content = spreadBounds(bounds.translate(dx, 0f), slotSize.width.toFloat())
                        onTap(zoneOf(offset + Offset(dx, 0f), slotSize, vertical = false, contentBounds = content))
                    },
                    onLongPress = { onLongPress(slot) },
                )
            }
        }
    }
}

/** [onTap] receives the tap position, the viewport size and the displayed image bounds (viewport coordinates). */
@Suppress("DEPRECATION") // transformedContentBounds: its replacement coordinateSystem is still experimental in telephoto 0.19
@Composable
private fun ReaderPage(
    url: String,
    contentScale: ContentScale,
    alignment: Alignment,
    onTap: (Offset, IntSize, Rect) -> Unit,
    onLongPress: () -> Unit = {},
) {
    val context = LocalContext.current
    var retry by remember(url) { mutableIntStateOf(0) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    val request = remember(url, retry) {
        ImageRequest.Builder(context)
            .data(url)
            .memoryCacheKeyExtra("retry", retry.toString())
            // A retry downloads again instead of reading a broken file back from the disk cache.
            .apply { if (retry > 0) diskCachePolicy(CachePolicy.WRITE_ONLY) }
            .listener(object : ImageRequest.Listener {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    error = result.throwable.message ?: "이미지를 불러오지 못했습니다"
                }
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    error = null
                }
            })
            .build()
    }
    val zoomableState = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 6f))
    val imageState = rememberZoomableImageState(zoomableState)

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it },
    ) {
        ZoomableAsyncImage(
            model = request,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            state = imageState,
            contentScale = contentScale,
            alignment = alignment,
            onClick = { offset -> onTap(offset, size, zoomableState.transformedContentBounds) },
            onLongClick = { onLongPress() },
        )
        if (!imageState.isImageDisplayed && error == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        }
        error?.let { message ->
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(message, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { error = null; retry++ }) { Text("다시 시도") }
            }
        }
    }
}
