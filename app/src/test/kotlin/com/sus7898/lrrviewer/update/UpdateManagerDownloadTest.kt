package com.sus7898.lrrviewer.update

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class UpdateManagerDownloadTest {

    private lateinit var server: MockWebServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var metered = true
    private val release: ReleaseInfo by lazy {
        val url = "http://127.0.0.1:${server.port}"
        ReleaseInfo("v9.9.9", Version.parse("v9.9.9")!!, "t", "", url, "a.apk", "$url/a.apk", 1, "$url/SHA256SUMS.txt", null, null)
    }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun manager() = UpdateManager(ContextWrapper(null), OkHttpClient(), scope, holdDownload = { metered })

    /** The download is running or over (it fails here: the checksum file is missing). */
    private suspend fun awaitRequest(m: UpdateManager) = withTimeout(10_000) { m.state.first { it is UpdateManager.State.Error } }

    @Test
    fun `on a metered network nothing is downloaded until the user insists`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val m = manager()
        m.download(release)
        assertEquals(UpdateManager.State.WaitingForWifi(release), m.state.value)
        assertEquals(0, server.requestCount)
        m.download(release, force = true)
        awaitRequest(m)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `on Wi-Fi the same button downloads`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val m = manager()
        m.download(release)
        metered = false
        m.download(release)
        awaitRequest(m)
        assertEquals(1, server.requestCount)
    }
}
