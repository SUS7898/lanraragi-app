package com.sus7898.lrrviewer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class PageRequestQueueTest {

    private val queue = PageRequestQueue(prefetchLimit = 2)
    private val started = mutableListOf<String>()
    private val gates = HashMap<String, CompletableDeferred<Unit>>()

    private fun CoroutineScope.request(url: String, prefetch: Boolean) = launch(start = CoroutineStart.UNDISPATCHED) {
        queue.run(url, prefetch, failureOf = { _: Unit -> null }, failed = {}) {
            started += if (prefetch) "prefetch $url" else url
            gates.getOrPut(url) { CompletableDeferred() }.await()
        }
    }

    private suspend fun finish(url: String) {
        gates.getValue(url).complete(Unit)
        repeat(10) { yield() }
    }

    @Test
    fun `two prefetches at once, pages on screen without a limit`() = runBlocking {
        for (p in listOf("6", "7", "8", "9")) request(p, prefetch = true)
        assertEquals(listOf("prefetch 6", "prefetch 7"), started)
        for (p in listOf("1", "2", "3")) request(p, prefetch = false)
        assertEquals(listOf("prefetch 6", "prefetch 7", "1", "2", "3"), started)
        finish("6")
        assertEquals("prefetch 8", started.last())
        for (p in listOf("1", "2", "3", "7", "8", "9")) finish(p)
    }

    @Test
    fun `turning to a page whose prefetch is still queued loads it at once`() = runBlocking {
        for (p in listOf("6", "7", "8")) request(p, prefetch = true)
        request("8", prefetch = false)
        assertEquals("8", started.last())
        for (p in listOf("8", "6", "7")) finish(p)
        assertEquals(listOf("prefetch 6", "prefetch 7", "8", "prefetch 8"), started) // the late one finds the file in the disk cache
    }

    @Test
    fun `a page whose prefetch is running waits for it instead of downloading twice`() = runBlocking {
        request("6", prefetch = true)
        request("6", prefetch = false)
        assertEquals(listOf("prefetch 6"), started)
        finish("6")
        assertEquals(listOf("prefetch 6", "6"), started)
    }
}
