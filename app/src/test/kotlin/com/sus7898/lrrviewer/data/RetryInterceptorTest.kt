package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.api.LrrException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class RetryInterceptorTest {

    private lateinit var server: MockWebServer
    private lateinit var settings: MutableStateFlow<AppSettings>
    private val tracker = NetworkStatusTracker()
    private val requests = CopyOnWriteArrayList<String>()

    /** Answers of the server, one per request; the last one repeats. */
    @Volatile private var script: List<MockResponse> = emptyList()

    private val ok get() = MockResponse().setBody("""{"name":"LRR"}""")
    private fun code(code: Int) = MockResponse().setResponseCode(code)
    private val cut get() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += "${request.method} ${request.requestUrl!!.encodedPath}"
                return script[minOf(requests.size, script.size) - 1]
            }
        }
        server.start()
        // One address only: "localhost" may also mean ::1, and OkHttp would try that by itself first.
        settings = MutableStateFlow(AppSettings(serverUrl = "http://127.0.0.1:${server.port}", apiKey = "k"))
    }

    @After
    fun tearDown() = server.shutdown()

    private fun client(delays: List<Long> = listOf(10, 20), budgetMs: Long = 45_000, nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) =
        OkHttpClient.Builder()
            .addInterceptor(LrrAuthInterceptor(settings))
            .addInterceptor(RetryInterceptor(settings, tracker, delays, budgetMs, nowMs))
            .build()

    private fun api(client: OkHttpClient = client()) = LrrApi(client, settings)

    private suspend fun failure(block: suspend () -> Any?): IOException {
        try {
            block()
        } catch (e: IOException) {
            return e
        }
        throw AssertionError("expected an IOException")
    }

    @Test
    fun `a GET succeeds on the third try, after cut connections and after 502 to 504`() = runBlocking {
        for (bad in listOf(cut, code(502), code(503), code(504))) {
            requests.clear()
            script = listOf(bad, bad, ok)
            assertEquals("LRR", api().info().name)
            assertEquals(3, requests.size)
            assertFalse(tracker.status.value.retrying)
        }
    }

    @Test
    fun `three failures end with the last error`() = runBlocking {
        script = listOf(code(503))
        val e = failure { api().info() }
        assertEquals(503, (e as LrrException.HttpError).code)
        assertEquals(3, requests.size)

        requests.clear()
        script = listOf(cut)
        failure { api().info() }
        assertEquals(3, requests.size)
        assertFalse(tracker.status.value.retrying)
    }

    @Test
    fun `other errors are not repeated`() = runBlocking {
        for (status in listOf(400, 401, 404, 500)) {
            requests.clear()
            script = listOf(code(status))
            failure { api().info() }
            assertEquals("HTTP $status", 1, requests.size)
        }
    }

    @Test
    fun `writes are never repeated`() = runBlocking {
        for (bad in listOf(cut, code(503))) {
            script = listOf(bad)
            val writes = listOf<suspend (LrrApi) -> Any?>(
                { it.updateProgress("a", 1) },
                { it.clearNew("a") },
                { it.queuePlugin("p", "a") },
                { it.shinobuRestart() },
            )
            for (write in writes) {
                requests.clear()
                failure { write(api()) }
                assertEquals(requests.toString(), 1, requests.size)
            }
        }
    }

    @Test
    fun `another host is left alone`() {
        settings.value = settings.value.copy(serverUrl = "http://127.0.0.1:1")
        script = listOf(code(503))
        client().newCall(Request.Builder().url("http://127.0.0.1:${server.port}/release").build()).execute().use { assertEquals(503, it.code) }
        assertEquals(1, requests.size)
    }

    @Test
    fun `a 504 made up by OkHttp for a cache-only request is not repeated`() {
        script = listOf(ok)
        val request = Request.Builder().url("http://127.0.0.1:${server.port}/x").cacheControl(CacheControl.FORCE_CACHE).build()
        client(delays = listOf(5_000, 5_000)).newCall(request).execute().use { assertEquals(504, it.code) }
        assertEquals(0, requests.size)
    }

    @Test
    fun `no new attempt once the time budget is spent`() = runBlocking {
        script = listOf(code(503))
        var now = 0L
        // The clock moves 30 s per look: the first check is within 45 s, everything after the pause is not.
        failure { api(client(budgetMs = 45_000, nowMs = { now.also { now += 30_000 } })).info() }
        assertEquals(2, requests.size)
    }

    @Test
    fun `the status tells which retry is running`() = runBlocking {
        script = listOf(code(503), code(503), ok)
        val result = async(Dispatchers.IO) { api(client(delays = listOf(300, 300))).info() }
        withTimeout(5_000) {
            assertEquals(NetworkStatus(1, 2), tracker.status.first { it.retrying })
            val second = tracker.status.first { it.attempt == 2 }
            assertEquals("서버 응답을 기다리는 중…(다시 시도 2/2)", second.loadingText("불러오는 중…"))
            result.await()
            assertEquals("불러오는 중…", tracker.status.value.loadingText("불러오는 중…"))
        }
    }

    @Test
    fun `leaving the screen stops the retries at once`() = runBlocking {
        script = listOf(code(503))
        val job = async(Dispatchers.IO) { api(client(delays = listOf(20_000, 20_000))).info() }
        withTimeout(5_000) { tracker.status.first { it.retrying } }
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertFalse(tracker.status.value.retrying)
        assertEquals(1, requests.size)
    }

    @Test
    fun `a cancelled GET counts as cancelled, not as a network error, and a started write runs to the end`() = runBlocking {
        script = listOf(ok.setHeadersDelay(1, TimeUnit.SECONDS))
        var seen: Throwable? = null
        val get = async(Dispatchers.IO) {
            try {
                api().info()
            } catch (e: Exception) {
                seen = e
                throw e
            }
        }
        withTimeout(5_000) { while (requests.isEmpty()) delay(10) }
        withTimeout(800) { get.cancelAndJoin() }
        assertTrue("$seen", seen is kotlinx.coroutines.CancellationException)

        requests.clear()
        var written = false
        val put = async(Dispatchers.IO) { api().updateProgress("a", 1).also { written = true } }
        withTimeout(5_000) { while (requests.isEmpty()) delay(10) }
        val before = System.nanoTime()
        put.cancelAndJoin()
        assertTrue("waited for the answer", System.nanoTime() - before > 500_000_000)
        assertFalse(written)
    }
}
