package com.sus7898.lrrviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** docs/design/2026-12-bundle-b.md B2 (F4-F6). */
class ReaderFlowTest {

    private fun action(
        source: StepSource,
        requested: Boolean = false,
        dismissed: Boolean = false,
        hasNext: Boolean = true,
        nextPending: Boolean = false,
    ) = endAction(source, requested, dismissed, hasNext, nextPending)

    @Test
    fun `the first press past the end shows the card and the second opens the next book`() {
        assertEquals(EndAction.SHOW_CARD, action(StepSource.PRESS))
        assertEquals(EndAction.OPEN_NEXT, action(StepSource.PRESS, requested = true))
        assertEquals(EndAction.WAIT, action(StepSource.PRESS, requested = true, hasNext = false, nextPending = true))
        assertEquals(EndAction.SHOW_MENU, action(StepSource.PRESS, requested = true, hasNext = false))
    }

    @Test
    fun `a key held down never does anything past the end`() {
        for (requested in listOf(false, true)) assertEquals(EndAction.NOTHING, action(StepSource.REPEAT, requested = requested))
    }

    @Test
    fun `the wheel and the finger show the card but never leave the book`() {
        assertEquals(EndAction.SHOW_CARD, action(StepSource.PULL))
        assertEquals(EndAction.NOTHING, action(StepSource.PULL, requested = true))
    }

    @Test
    fun `a closed card stays closed and a line of text tells about the second press`() {
        assertEquals(EndAction.HINT, action(StepSource.PRESS, dismissed = true))
        assertEquals(EndAction.OPEN_NEXT, action(StepSource.PRESS, requested = true, dismissed = true))
    }

    private var forwards = 0
    private var pulls = 0

    private fun watcher(vertical: Boolean, sign: Float) =
        DragWatcher({ vertical }, { sign }, forwardPx = 20f, pullPx = 40f, onForward = { forwards++ }, onPull = { pulls++ })

    private fun DragWatcher.drag(consumed: Offset, available: Offset = Offset.Zero, source: NestedScrollSource = NestedScrollSource.UserInput) =
        assertEquals(Offset.Zero, onPostScroll(consumed, available, source))

    @Test
    fun `dragging the strip up is forward and down is not`() {
        val w = watcher(vertical = true, sign = -1f)
        repeat(5) { w.drag(Offset(0f, 15f)) }
        assertEquals(0, forwards)
        w.drag(Offset(0f, -15f))
        assertEquals("a small jitter", 0, forwards)
        w.drag(Offset(0f, -15f))
        assertEquals(1, forwards)
        w.drag(Offset(-100f, 0f)) // sideways in a zoomed strip
        assertEquals(1, forwards)
    }

    @Test
    fun `right to left reading goes forward with the finger moving right`() {
        val w = watcher(vertical = false, sign = 1f)
        w.drag(Offset(-50f, 0f))
        assertEquals(0, forwards)
        w.drag(Offset(50f, 0f))
        assertEquals(1, forwards)
    }

    @Test
    fun `a fling or a scroll by the app does not count`() {
        val w = watcher(vertical = true, sign = -1f)
        w.drag(Offset(0f, -500f), source = NestedScrollSource.SideEffect)
        w.drag(Offset.Zero, Offset(0f, -500f), source = NestedScrollSource.SideEffect)
        assertEquals(0, forwards + pulls)
    }

    @Test
    fun `pulling on at the end is reported once per drag`() = runBlocking<Unit> {
        val w = watcher(vertical = true, sign = -1f)
        w.drag(Offset(0f, -10f), Offset(0f, -30f)) // still scrolling
        assertEquals(0, pulls)
        repeat(5) { w.drag(Offset.Zero, Offset(0f, -30f)) }
        assertEquals(1, pulls)
        w.onPreFling(Velocity.Zero) // lifted
        w.drag(Offset.Zero, Offset(0f, 100f)) // back at the top edge
        assertEquals(1, pulls)
        repeat(2) { w.drag(Offset.Zero, Offset(0f, -30f)) }
        assertEquals(2, pulls)
    }
}
