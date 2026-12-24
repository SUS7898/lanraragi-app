package com.sus7898.lrrviewer

import android.view.KeyEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderKeyEventsTest {

    private fun map(code: Int, shift: Boolean = false, volume: Boolean = true) = ReaderKeyEvents.map(code, shift, volume)

    @Test
    fun `page keys of a mini keyboard or remote turn pages`() {
        assertEquals(ReaderKey.NEXT, map(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(ReaderKey.NEXT, map(KeyEvent.KEYCODE_SPACE))
        assertEquals(ReaderKey.PREVIOUS, map(KeyEvent.KEYCODE_SPACE, shift = true))
        assertEquals(ReaderKey.NEXT, map(KeyEvent.KEYCODE_ENTER))
        assertEquals(ReaderKey.NEXT, map(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(ReaderKey.PREVIOUS, map(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(ReaderKey.PREVIOUS, map(KeyEvent.KEYCODE_PAGE_UP))
        assertEquals(ReaderKey.FIRST, map(KeyEvent.KEYCODE_MOVE_HOME))
        assertEquals(ReaderKey.LAST, map(KeyEvent.KEYCODE_MOVE_END))
    }

    @Test
    fun `shortcuts and exit`() {
        assertEquals(ReaderKey.TOGGLE_MENU, map(KeyEvent.KEYCODE_M))
        assertEquals(ReaderKey.PAGE_GRID, map(KeyEvent.KEYCODE_G))
        assertEquals(ReaderKey.TOGGLE_CONTINUOUS, map(KeyEvent.KEYCODE_W))
        assertEquals(ReaderKey.PLAY_PAUSE, map(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(ReaderKey.EXIT, map(KeyEvent.KEYCODE_ESCAPE))
        assertNull(map(KeyEvent.KEYCODE_Q))
    }

    @Test
    fun `back from a mouse opens the menus, every other back stays a real back`() {
        assertEquals(ReaderKey.TOGGLE_MENU, ReaderKeyEvents.map(KeyEvent.KEYCODE_BACK, shift = false, volumeKeys = true, fromMouse = true))
        assertNull(map(KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `a held arrow repeats and says so, other keys fire once`() = runBlocking<Unit> {
        val seen = mutableListOf<ReaderKeyPress>()
        val collector = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { ReaderKeyEvents.events.collect { seen += it } }
        ReaderKeyEvents.enterReader()
        try {
            for (repeat in 0..2) ReaderKeyEvents.onKey(KeyEvent.KEYCODE_DPAD_RIGHT, isDown = true, repeat = repeat)
            for (repeat in 0..2) ReaderKeyEvents.onKey(KeyEvent.KEYCODE_M, isDown = true, repeat = repeat)
        } finally {
            ReaderKeyEvents.exitReader()
            collector.cancel()
        }
        assertEquals(
            listOf(
                ReaderKeyPress(ReaderKey.NEXT),
                ReaderKeyPress(ReaderKey.NEXT, repeat = true),
                ReaderKeyPress(ReaderKey.NEXT, repeat = true),
                ReaderKeyPress(ReaderKey.TOGGLE_MENU),
            ),
            seen,
        )
    }

    @Test
    fun `volume keys only when enabled`() {
        assertNull(map(KeyEvent.KEYCODE_VOLUME_DOWN, volume = false))
        assertEquals(ReaderKey.NEXT, map(KeyEvent.KEYCODE_VOLUME_DOWN, volume = true))
    }
}
