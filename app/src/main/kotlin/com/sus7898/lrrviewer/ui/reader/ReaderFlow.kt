package com.sus7898.lrrviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/** Part of the viewport a tap / key scrolls in the continuous modes. */
internal const val SCROLL_FRACTION = 0.9f

/** Wheel events closer together than this belong to one gesture (a touchpad sends bursts of small steps). */
internal const val WHEEL_GESTURE_MS = 280L

/** How long the rating stars and ✕ of the end card take no input after it came up: it appears under the finger that taps "next". */
internal const val END_CARD_GUARD_MS = 600L

/** Where a step comes from; it decides what happens when there is no page left to go to ([endAction]). */
enum class StepSource {
    /** A tap or a freshly pressed key. */
    PRESS,

    /** A key held down. It turns pages but never leaves the book. */
    REPEAT,

    /** The wheel or a finger dragging on. It may show the end card but never opens the next book. */
    PULL,
}

/** One step for taps, keys and the wheel. [at] = when it was asked for: steps wait in line behind a running page turn. */
data class PageStep(val forward: Boolean, val source: StepSource, val at: Long = System.nanoTime())

/** What a step forward from the last page does. */
enum class EndAction { NOTHING, SHOW_CARD, HINT, WAIT, OPEN_NEXT, SHOW_MENU }

/**
 * The first step past the end shows the end card, the second one opens the next book. [requested] = the first step was
 * taken since the last page came up; [dismissed] = the card was closed with ✕ (a line of text tells instead).
 */
fun endAction(source: StepSource, requested: Boolean, dismissed: Boolean, hasNext: Boolean, nextPending: Boolean): EndAction = when {
    source == StepSource.REPEAT -> EndAction.NOTHING
    !requested -> if (dismissed) EndAction.HINT else EndAction.SHOW_CARD
    source == StepSource.PULL -> EndAction.NOTHING
    hasNext -> EndAction.OPEN_NEXT
    nextPending -> EndAction.WAIT
    else -> EndAction.SHOW_MENU
}

/**
 * Watches finger drags of the reader's scrolling content; it consumes nothing. Scrolls started by the app (keys, jumps,
 * auto-scroll, wheel) do not come through nested scrolling, so whatever arrives here is the user's finger.
 *
 * [forwardSign]: sign of a finger movement that goes forward (-1 up or left, +1 right for right-to-left reading).
 * [onForward]: the content moved forward by [forwardPx]. [onPull]: the finger went on for [pullPx] where nothing is left
 * to scroll, once per drag.
 */
internal class DragWatcher(
    private val vertical: () -> Boolean,
    private val forwardSign: () -> Float,
    private val forwardPx: Float,
    private val pullPx: Float,
    private val onForward: () -> Unit,
    private val onPull: () -> Unit,
) : NestedScrollConnection {
    private var moved = 0f
    private var pulled = 0f
    private var pullReported = false

    private fun along(offset: Offset): Float = (if (vertical()) offset.y else offset.x) * forwardSign()

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        val step = along(consumed)
        moved = if (step < 0f) 0f else moved + step
        if (moved > forwardPx) {
            moved = 0f
            onForward()
        }
        val rest = along(available)
        pulled = if (rest < 0f || step != 0f) 0f else pulled + rest
        if (pulled > pullPx && !pullReported) {
            pullReported = true
            onPull()
        }
        return Offset.Zero
    }

    /** The finger was lifted. */
    override suspend fun onPreFling(available: Velocity): Velocity {
        moved = 0f
        pulled = 0f
        pullReported = false
        return Velocity.Zero
    }
}
