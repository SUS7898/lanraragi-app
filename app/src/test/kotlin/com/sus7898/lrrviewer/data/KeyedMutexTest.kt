package com.sus7898.lrrviewer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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
    fun `a network failure reaches everyone who was waiting, the next one starts afresh`() = runBlocking {
        val locks = KeyedMutex()
        val release = CompletableDeferred<Unit>()
        var runs = 0
        suspend fun request(result: String) = locks.withLock("url", { if (it == "broken") IOException(it) else null }, { "shared ${it.message}" }) {
            runs++
            release.await()
            result
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { request("broken") }
        val waiting = List(3) { async(start = CoroutineStart.UNDISPATCHED) { request("fine") } }
        release.complete(Unit)
        assertEquals("broken", first.await())
        assertEquals(List(3) { "shared broken" }, waiting.awaitAll())
        assertEquals(1, runs)
        assertEquals("fine", request("fine"))
        assertEquals(0, locks.activeKeys)
    }

    @Test
    fun `after a success the waiting ones still run`() = runBlocking {
        val locks = KeyedMutex()
        val release = CompletableDeferred<Unit>()
        var runs = 0
        val all = List(3) {
            async(start = CoroutineStart.UNDISPATCHED) { locks.withLock("url", { _: Int -> null }, { -1 }) { release.await(); ++runs } }
        }
        release.complete(Unit)
        assertEquals(listOf(1, 2, 3), all.awaitAll())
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
