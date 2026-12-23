package com.sus7898.lrrviewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * `Dispatchers.Main` for every ViewModel test (docs/TROUBLESHOOTING.md §K-7). One real thread plays the Android main
 * thread, with the same `Main.immediate` behaviour (a launch in `init` runs on the spot, §I-1), and [runTest] runs the
 * test body on it, so ViewModel state is touched by one thread only, as in the app.
 *
 * Create ViewModels through [track]: after the test (and after `@After`, which stops the mock server) their scopes are
 * cancelled **and joined** before `resetMain()`. Resetting while a network reply is still resuming on Main makes
 * kotlinx-coroutines-test throw "Dispatchers.Main is used concurrently with setting it" in this test or in the next one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {

    /** Exceptions no coroutine handled on the main thread (the app would have crashed); the rule fails the test on any. */
    val uncaught = CopyOnWriteArrayList<Throwable>()

    private val viewModels = CopyOnWriteArrayList<ViewModel>()
    private lateinit var executor: ExecutorService
    private lateinit var main: SingleThreadMain
    @Volatile private var thread: Thread? = null

    fun <T : ViewModel> track(vm: T): T = vm.also { viewModels += it }

    /** Runs [block] on the main thread; returns Unit, so a test's last expression never changes its return type (§K-5). */
    fun runTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(main) { block() }

    override fun starting(description: Description) {
        executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "test-main").apply {
                isDaemon = true
                setUncaughtExceptionHandler { _, e -> uncaught += e }
                thread = this
            }
        }
        main = SingleThreadMain(executor) { Thread.currentThread() === thread }
        Dispatchers.setMain(main)
    }

    override fun finished(description: Description) {
        try {
            runBlocking {
                withTimeout(JOIN_TIMEOUT_MS) {
                    viewModels.forEach { vm -> vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
                }
            }
        } finally {
            Dispatchers.resetMain()
            executor.shutdown()
        }
        assertTrue("uncaught on the main thread: $uncaught", uncaught.isEmpty())
    }

    private class SingleThreadMain(private val executor: Executor, private val isMain: () -> Boolean) : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher = Immediate()

        override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)

        private inner class Immediate : MainCoroutineDispatcher() {
            override val immediate: MainCoroutineDispatcher get() = this
            override fun isDispatchNeeded(context: CoroutineContext): Boolean = !isMain()
            override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)
        }
    }

    private companion object {
        const val JOIN_TIMEOUT_MS = 20_000L
    }
}
