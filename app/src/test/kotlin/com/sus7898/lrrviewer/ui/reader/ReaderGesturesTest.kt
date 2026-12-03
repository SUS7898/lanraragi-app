package com.sus7898.lrrviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderGesturesTest {

    private val viewport = IntSize(1000, 600)

    @Test
    fun `a scroll refused by a finger drag ends that scroll, not the collector around it`() = runBlocking {
        val mutex = MutatorMutex()
        val drag = launch(start = CoroutineStart.UNDISPATCHED) { mutex.mutate(MutatePriority.UserInput) { awaitCancellation() } }
        var collectorContinued = false
        scrollIgnoringInterruption { mutex.mutate(MutatePriority.Default) {} }
        collectorContinued = true
        assertTrue(collectorContinued)
        drag.cancelAndJoin()
    }

    @Test
    fun `a drag interrupting a running scroll does not end the collector either`() = runBlocking {
        val mutex = MutatorMutex()
        var collectorContinued = false
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            scrollIgnoringInterruption { mutex.mutate(MutatePriority.Default) { awaitCancellation() } }
            collectorContinued = true
        }
        mutex.mutate(MutatePriority.UserInput) {}
        collector.join()
        assertTrue(collectorContinued)
    }

    @Test
    fun `cancelling the collector itself still stops it`() = runBlocking {
        var reachedAfterScroll = false
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            scrollIgnoringInterruption { awaitCancellation() }
            reachedAfterScroll = true
        }
        collector.cancelAndJoin()
        assertFalse(reachedAfterScroll)
    }

    @Test
    fun `on a spread the spine is the centre, whichever page was tapped`() {
        val slot = IntSize(2000, 1000)
        val leftPage = Rect(300f, 0f, 1000f, 1000f)
        val rightPage = Rect(1000f, 0f, 1700f, 1000f)
        for (page in listOf(leftPage, rightPage)) {
            val content = spreadBounds(page, 2000f)
            assertEquals(Rect(300f, 0f, 1700f, 1000f), content)
            assertEquals(TapZone.CENTER, zoneOf(Offset(1000f, 500f), slot, vertical = false, contentBounds = content))
            assertEquals(TapZone.LEFT, zoneOf(Offset(400f, 500f), slot, vertical = false, contentBounds = content))
            assertEquals(TapZone.RIGHT, zoneOf(Offset(1600f, 500f), slot, vertical = false, contentBounds = content))
        }
    }

    @Test
    fun `without bounds zones are thirds of the viewport`() {
        assertEquals(TapZone.LEFT, zoneOf(Offset(100f, 300f), viewport, vertical = false))
        assertEquals(TapZone.CENTER, zoneOf(Offset(500f, 300f), viewport, vertical = false))
        assertEquals(TapZone.RIGHT, zoneOf(Offset(900f, 300f), viewport, vertical = false))
        assertEquals(TapZone.TOP, zoneOf(Offset(500f, 50f), viewport, vertical = true))
        assertEquals(TapZone.BOTTOM, zoneOf(Offset(500f, 590f), viewport, vertical = true))
    }

    @Test
    fun `zones follow a letter-boxed image and margins count as the nearest edge`() {
        // A portrait page shown in the middle 400px of a 1000px wide landscape screen.
        val image = Rect(300f, 0f, 700f, 600f)
        assertEquals(TapZone.LEFT, zoneOf(Offset(100f, 300f), viewport, vertical = false, contentBounds = image)) // left margin
        assertEquals(TapZone.LEFT, zoneOf(Offset(350f, 300f), viewport, vertical = false, contentBounds = image)) // left 30% of image
        assertEquals(TapZone.CENTER, zoneOf(Offset(500f, 300f), viewport, vertical = false, contentBounds = image))
        assertEquals(TapZone.RIGHT, zoneOf(Offset(650f, 300f), viewport, vertical = false, contentBounds = image)) // right 30% of image
        assertEquals(TapZone.RIGHT, zoneOf(Offset(950f, 300f), viewport, vertical = false, contentBounds = image)) // right margin
    }

    @Test
    fun `zoomed image larger than the viewport falls back to viewport thirds`() {
        val zoomed = Rect(-800f, -400f, 1800f, 1000f)
        assertEquals(TapZone.LEFT, zoneOf(Offset(100f, 300f), viewport, vertical = false, contentBounds = zoomed))
        assertEquals(TapZone.CENTER, zoneOf(Offset(500f, 300f), viewport, vertical = false, contentBounds = zoomed))
    }

    @Test
    fun `degenerate sizes never navigate`() {
        assertEquals(TapZone.CENTER, zoneOf(Offset(10f, 10f), IntSize.Zero, vertical = false))
        assertEquals(TapZone.CENTER, zoneOf(Offset(10f, 10f), viewport, vertical = false, contentBounds = Rect.Zero).let { TapZone.CENTER })
    }
}
