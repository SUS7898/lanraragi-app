package com.sus7898.lrrviewer.data.api

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.NetworkStatusTracker
import com.sus7898.lrrviewer.data.RetryInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

class ServerGuardInterceptorTest {

    private val nas = MockWebServer()
    private val other = MockWebServer()
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var client: OkHttpClient

    /** The two mock servers differ in the host name, as two machines would. */
    private val nasUrl get() = "http://127.0.0.1:${nas.port}"
    private val otherUrl get() = "http://localhost:${other.port}"

    @Before
    fun setUp() {
        nas.start()
        other.start()
        settings = MutableStateFlow(AppSettings(serverUrl = nasUrl, apiKey = "k"))
        client = OkHttpClient.Builder()
            .addInterceptor(LrrAuthInterceptor(settings))
            .addInterceptor(RetryInterceptor(settings, NetworkStatusTracker(), listOf(1, 1)))
            .addNetworkInterceptor(ServerGuardInterceptor(settings))
            .build()
    }

    @After
    fun tearDown() {
        nas.shutdown()
        other.shutdown()
    }

    private fun redirectTo(url: String) = MockResponse().setResponseCode(302).setHeader("Location", url)

    @Test
    fun `a redirect of the server to another host is refused before it is contacted, once`() = runBlocking {
        nas.enqueue(redirectTo("$otherUrl/api/info"))
        try {
            LrrApi(client, settings).info()
            fail("expected a refusal")
        } catch (e: LrrException.Blocked) {
            assertTrue(e.userMessage(), e.userMessage().contains("localhost"))
        }
        assertEquals(1, nas.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun `a redirect within the server is followed`() = runBlocking {
        nas.enqueue(redirectTo("/lrr/api/info"))
        nas.enqueue(MockResponse().setBody("""{"name":"LRR"}"""))
        assertEquals("LRR", LrrApi(client, settings).info().name)
    }

    @Test
    fun `downloads that start elsewhere may be redirected to another host`() {
        settings.value = settings.value.copy(serverUrl = "http://192.0.2.1:3000") // the "GitHub" of this test is not the server
        nas.enqueue(redirectTo("$otherUrl/a.apk"))
        other.enqueue(MockResponse().setBody("apk"))
        client.newCall(Request.Builder().url("$nasUrl/a.apk").build()).execute().use { assertEquals("apk", it.body!!.string()) }
        assertNull(other.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `which hops are allowed`() {
        fun hop(to: String, from: String = "https://nas/api/info", cleartext: Boolean = true) =
            ServerGuardInterceptor.violation(AppSettings(serverUrl = from.toHttpUrl().resolve("/").toString(), allowCleartext = cleartext), from.toHttpUrl(), to.toHttpUrl())
        assertNull(hop("https://nas/lrr/api/info"))
        assertNull(hop("https://nas:8443/api/info"))
        assertNull(hop("https://nas/api/info", from = "http://nas/api/info"))
        assertNotNull(hop("http://nas/api/info"))
        assertNotNull(hop("https://evil/api/info"))
        assertNotNull(hop("http://nas/x", from = "http://nas/api/info", cleartext = false))
        // The updater: another host is fine, a downgrade is not.
        val app = AppSettings(serverUrl = "https://nas")
        val github = "https://github.com/a.apk".toHttpUrl()
        assertNull(ServerGuardInterceptor.violation(app, github, "https://objects.githubusercontent.com/a".toHttpUrl()))
        assertNotNull(ServerGuardInterceptor.violation(app, github, "http://objects.githubusercontent.com/a".toHttpUrl()))
    }

    @Test
    fun `a body over the limit is refused, with and without a length`() {
        assertEquals("12345", "12345".toResponseBody().stringAtMost(5))
        val unknownLength = { Buffer().writeUtf8("123456").asResponseBodyWithoutLength() }
        for (body in listOf("123456".toResponseBody(), unknownLength())) {
            try {
                body.stringAtMost(5)
                fail("expected TooLarge")
            } catch (e: IOException) {
                assertTrue(e is LrrException.TooLarge)
            }
        }
        assertEquals("123456", unknownLength().stringAtMost(6))
    }

    private fun Buffer.asResponseBodyWithoutLength() = object : okhttp3.ResponseBody() {
        override fun contentType() = null
        override fun contentLength() = -1L
        override fun source() = this@asResponseBodyWithoutLength
    }
}
