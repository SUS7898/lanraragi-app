package com.sus7898.lrrviewer.ui.reader

import android.view.ViewConfiguration
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewConfigurationCompat
import coil3.compose.SubcomposeAsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.sus7898.lrrviewer.data.PageSize
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Horizontal continuous ("가로 연속") reader: pages sit side by side at full screen height and the user drags
 * through them freely instead of flipping (RTL puts the first page on the right). Page widths come from the
 * page-size cache ([onNeedSize]) so the strip does not jump when images arrive. No zoom here — paged modes zoom.
 */
@Composable
fun HorizontalStripReader(
    pages: List<String>,
    pageSizes: Map<Int, PageSize>,
    initialPage: Int,
    rightToLeft: Boolean,
    gapDp: Int,
    jumpEvents: SharedFlow<Int>,
    scrollEvents: SharedFlow<PageStep>,
    wheelEvents: SharedFlow<Float>,
    onNeedSize: (Int) -> Unit,
    onPageChanged: (Int) -> Unit,
    onTap: (TapZone) -> Unit,
    onLongPress: (Int) -> Unit,
    /** A step forward from the very end. */
    onPastEdge: (PageStep) -> Unit,
    /** The user scrolled forward (finger, tap, key, wheel), not a jump to a page. */
    onForward: () -> Unit,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
    var size by remember { mutableStateOf(IntSize.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    /** Page bounds in root coordinates, for mapping a long press to a page regardless of layout direction. */
    val bounds = remember { mutableStateMapOf<Int, Rect>() }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnPastEdge by rememberUpdatedState(onPastEdge)
    val currentOnForward by rememberUpdatedState(onForward)
    val currentRightToLeft by rememberUpdatedState(rightToLeft)
    val density = LocalDensity.current
    val dragWatcher = remember(density) {
        DragWatcher(
            vertical = { false },
            forwardSign = { if (currentRightToLeft) 1f else -1f },
            forwardPx = with(density) { 24.dp.toPx() },
            pullPx = with(density) { 48.dp.toPx() },
            onForward = { currentOnForward() },
            onPull = { currentOnPastEdge(PageStep(forward = true, source = StepSource.PULL)) },
        )
    }

    LaunchedEffect(listState) {
        snapshotFlow { if (!listState.canScrollForward && pages.isNotEmpty()) pages.lastIndex else listState.firstVisibleItemIndex }
            .collect { onPageChanged(it) }
    }
    LaunchedEffect(jumpEvents) {
        jumpEvents.collect { p -> if (p in pages.indices) scrollIgnoringInterruption { listState.scrollToItem(p) } }
    }
    // Taps and page keys move by most of a screen (scroll deltas follow item order, also with reverseLayout).
    LaunchedEffect(scrollEvents) {
        var scrolledAt = Long.MIN_VALUE
        scrollEvents.collect { step ->
            val viewport = listState.layoutInfo.viewportSize.width
            if (viewport <= 0) return@collect
            if (step.forward && !listState.canScrollForward) {
                // Pressed at the end, not on the way to it: quick presses queue up behind the running scroll.
                if (step.at >= scrolledAt) currentOnPastEdge(step)
                return@collect
            }
            if (step.forward) currentOnForward()
            scrollIgnoringInterruption { listState.animateScrollBy(viewport * if (step.forward) SCROLL_FRACTION else -SCROLL_FRACTION) }
            scrolledAt = System.nanoTime()
        }
    }
    // The wheel moves without animation: a touchpad sends many small steps, and animated ones would queue up for seconds.
    val context = LocalContext.current
    val wheelStepPx = remember { ViewConfigurationCompat.getScaledHorizontalScrollFactor(ViewConfiguration.get(context), context) }
    LaunchedEffect(wheelEvents) {
        var lastWheelAt = 0L
        wheelEvents.collect { notches ->
            val now = System.currentTimeMillis()
            val sameGesture = now - lastWheelAt <= WHEEL_GESTURE_MS
            lastWheelAt = now
            if (notches > 0f && !listState.canScrollForward) {
                if (!sameGesture) currentOnPastEdge(PageStep(forward = true, source = StepSource.PULL))
                return@collect
            }
            if (notches > 0f) currentOnForward()
            scrollIgnoringInterruption { listState.scrollBy(notches * wheelStepPx) }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
            .distinctUntilChanged()
            .collect { visible ->
                val last = visible.maxOrNull() ?: return@collect
                (visible + listOf(last + 1, last + 2)).filter { it in pages.indices && it !in pageSizes }.forEach(onNeedSize)
            }
    }

    Box(
        Modifier
            .fillMaxSize()
            .nestedScroll(dragWatcher)
            .onSizeChanged { size = it }
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset -> currentOnTap(zoneOf(offset, size, vertical = false)) },
                    onLongPress = { offset ->
                        val p = origin + offset
                        bounds.entries.firstOrNull { (_, r) -> r.contains(p) }?.let { currentOnLongPress(it.key) }
                    },
                )
            },
    ) {
        LazyRow(
            state = listState,
            reverseLayout = rightToLeft,
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gapDp.dp),
        ) {
            itemsIndexed(pages, key = { index, _ -> index }) { index, url ->
                val aspect = pageSizes[index]?.takeIf { it.width > 0 && it.height > 0 }?.stripAspect ?: PENDING_ASPECT
                Box(
                    Modifier
                        .fillMaxHeight()
                        .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                        .onGloballyPositioned { bounds[index] = it.boundsInRoot() },
                ) {
                    StripPage(url)
                }
            }
        }
    }
}

@Composable
private fun StripPage(url: String) {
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
        contentScale = ContentScale.FillHeight,
        modifier = Modifier.fillMaxSize(),
        loading = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) } },
        error = {
            Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Color.White)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { retry++ }) { Text("다시 시도") }
            }
        },
    )
}
