package com.sus7898.lrrviewer.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellationTest {

    @Test
    fun `a cancelled call ends the coroutine, a failed one is a result`() = runBlocking<Unit> {
        var wentOn = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingCancellable { delay(60_000) }
            wentOn = true
        }
        job.cancelAndJoin()
        assertTrue(!wentOn)
        assertEquals(1, runCatchingCancellable { 1 }.getOrNull())
        assertTrue(runCatchingCancellable { check(false) }.isFailure)
    }
}
