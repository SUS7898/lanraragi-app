package com.sus7898.lrrviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class TapZone { LEFT, RIGHT, TOP, BOTTOM, CENTER }

/**
 * For a programmatic scroll inside a long-lived collector. A finger drag has a higher priority and cancels the scroll
 * (or refuses it) with a CancellationException, which must end that one scroll, not the collector around it: otherwise
 * taps and keys stop turning pages for the rest of the session.
 */
internal suspend inline fun scrollIgnoringInterruption(scroll: () -> Unit) {
    try {
        scroll()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
    }
}

/**
 * The content of a two-page spread as seen from one of its pages: both pages meet at the spine in the middle of the
 * slot, so the other page is assumed to be this one mirrored. Zones then cover the spread, and the spine is its centre.
 */
fun spreadBounds(pageBounds: Rect, slotWidth: Float): Rect =
    Rect(
        left = minOf(pageBounds.left, slotWidth - pageBounds.right),
        top = pageBounds.top,
        right = maxOf(pageBounds.right, slotWidth - pageBounds.left),
        bottom = pageBounds.bottom,
    )

/**
 * Maps a tap position to a navigation zone: outer 30% = previous/next, middle 40% = toggle UI.
 *
 * The zones are measured on the *displayed image* ([contentBounds], in viewport coordinates, clamped to the
 * viewport) rather than on the whole screen, so a page letter-boxed in the middle of a landscape tablet still
 * has its own left/center/right thirds, and taps in the empty margins beside it count as the nearest edge.
 * Without bounds (webtoon list, image not yet laid out) the viewport itself is used.
 */
fun zoneOf(offset: Offset, size: IntSize, vertical: Boolean, contentBounds: Rect? = null): TapZone {
    if (size.width <= 0 || size.height <= 0) return TapZone.CENTER
    val viewport = Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
    val bounds = contentBounds
        ?.takeIf { it.width > 1f && it.height > 1f }
        ?.intersect(viewport)
        ?.takeIf { it.width > 1f && it.height > 1f }
        ?: viewport
    return if (vertical) {
        val fy = (offset.y - bounds.top) / bounds.height
        when {
            fy < 0.3f -> TapZone.TOP
            fy > 0.7f -> TapZone.BOTTOM
            else -> TapZone.CENTER
        }
    } else {
        val fx = (offset.x - bounds.left) / bounds.width
        when {
            fx < 0.3f -> TapZone.LEFT
            fx > 0.7f -> TapZone.RIGHT
            else -> TapZone.CENTER
        }
    }
}
