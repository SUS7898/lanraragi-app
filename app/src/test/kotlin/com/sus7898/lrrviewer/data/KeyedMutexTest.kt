package com.sus7898.lrrviewer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyedMutexTest {

    @Test
    fun `the same key runs one at a time and the second starts only after the first ended`() = runBlocking {
        val locks = KeyedMutex()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            locks.withLock("url") {
                order += "first start"
                release.await()
                order += "first end"
            }
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            locks.withLock("url") { order += "second" }
        }
        repeat(5) { yield() }
        assertEquals(listOf("first start"), order)
        release.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf("first start", "first end", "second"), order)
        assertEquals(0, locks.activeKeys)
    }

    @Test
    fun `different keys do not wait for each other`() = runBlocking {
        val locks = KeyedMutex()
        val release = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { locks.withLock("a") { release.await() } }
        var otherRan = false
        locks.withLock("b") { otherRan = true }
        assertTrue(otherRan)
        assertEquals(1, locks.activeKeys)
        release.complete(Unit)
        first.join()
        assertEquals(0, locks.activeKeys)
    }

    @Test
    fun `a failing or cancelled holder lets the next one in`() = runBlocking {
        val locks = KeyedMutex()
        val failed = runCatching { locks.withLock<Unit>("url") { error("download failed") } }
        assertTrue(failed.isFailure)
        assertEquals(0, locks.activeKeys)

        val never = CompletableDeferred<Unit>()
        val holder = launch(start = CoroutineStart.UNDISPATCHED) { locks.withLock("url") { never.await() } }
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { locks.withLock("url") { "got it" } }
        assertFalse(waiter.isCompleted)
        holder.cancel()
        assertEquals("got it", waiter.await())
        assertEquals(0, locks.activeKeys)
    }
}
