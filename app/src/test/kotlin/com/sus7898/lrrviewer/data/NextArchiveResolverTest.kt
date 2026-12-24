package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.NextArchiveResolver.Companion.nextIn
import com.sus7898.lrrviewer.data.NextArchiveResolver.Companion.queueWith
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** docs/design/2026-12-bundle-b.md B3. */
class NextArchiveResolverTest {

    private lateinit var server: MockWebServer
    private lateinit var api: LrrApi

    /** Path → JSON; anything else answers 404, as an old server does. */
    private val answers = ConcurrentHashMap<String, String>()
    private val searches = CopyOnWriteArrayList<HttpUrl>()
    private val titles = ConcurrentHashMap<String, String>()
    @Volatile private var hanging: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                if (path == hanging) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                if (path == "/api/search") {
                    searches += url
                    val from = url.queryParameter("start")!!.toInt()
                    val all = titles.entries.sortedBy { it.key }
                    val page = all.drop(from).take(PAGE).joinToString(",") { (id, t) -> """{"arcid":"$id","title":"$t"}""" }
                    return MockResponse().setBody("""{"data":[$page],"recordsFiltered":${all.size},"recordsTotal":${all.size}}""")
                }
                val id = Regex("/api/archives/([^/]+)/metadata").matchEntire(path)?.groupValues?.get(1)
                if (id != null && titles.containsKey(id)) return MockResponse().setBody("""{"arcid":"$id","title":"${titles[id]}"}""")
                return answers[path]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private suspend fun resolve(arcid: String, queue: List<String> = emptyList(), timeoutMs: Long = 8_000) =
        NextArchiveResolver(api, timeoutMs).resolve(arcid, titles[arcid], queue)

    @Test
    fun `the order of the tankoubon comes first`() = runBlocking<Unit> {
        titles += mapOf("a" to "제목 1권", "b" to "제목 2권", "x" to "전혀 다른 이름")
        answers["/api/archives/a/tankoubons"] = """{"operation":"find_arc_tankoubons","success":1,"tankoubons":["TANK_0","TANK_1"]}"""
        answers["/api/tankoubons/TANK_0"] = """{"id":"TANK_0","name":"other","archives":["z","a"]}""" // the last one there
        answers["/api/tankoubons/TANK_1"] = """{"id":"TANK_1","name":"t","archives":["a","TANK_2","x","b"]}"""
        val next = resolve("a", queue = listOf("a", "q"))!!
        assertEquals("x", next.archive.arcid)
        assertTrue(next.isVolume)
        assertEquals(0, searches.size)
    }

    @Test
    fun `an old server answers the order inside result`() = runBlocking<Unit> {
        titles += mapOf("a" to "A", "b" to "B")
        answers["/api/archives/a/tankoubons"] = """{"tankoubons":["TANK_1"]}"""
        answers["/api/tankoubons/TANK_1"] = """{"result":{"id":"TANK_1","archives":["a","b"]},"total":2,"filtered":2}"""
        assertEquals("b", resolve("a")!!.archive.arcid)
    }

    @Test
    fun `without a tankoubon the smallest later number of the same series`() = runBlocking<Unit> {
        titles += mapOf(
            "a" to "제목 3권 [한글]", "b" to "제목 10권 [한글]", "c" to "제목 5권 [한글]", "d" to "제목 2권",
            "e" to "제목 외전 4권", "f" to "제목 4화", "g" to "제목 5권 [영어]",
        )
        val next = resolve("a")!!
        assertEquals("c", next.archive.arcid)
        assertTrue(next.isVolume)
        val url = searches.single()
        assertEquals("제목", url.queryParameter("filter")) // no quotes: those match whole titles only
        assertEquals("title", url.queryParameter("sortby"))
        assertEquals("false", url.queryParameter("groupby_tanks"))
        assertEquals("the same label wins", "g", NextArchiveResolver(api).resolve("a", "제목 3권 [영어]", emptyList())!!.archive.arcid)
    }

    @Test
    fun `later result pages are looked through`() = runBlocking<Unit> {
        for (i in 1..25) titles["id%02d".format(i)] = "Title $i"
        assertEquals("id15", resolve("id14")!!.archive.arcid)
        assertEquals(2, searches.size)
    }

    @Test
    fun `the last volume continues with the list`() = runBlocking<Unit> {
        titles += mapOf("a" to "제목 3권", "b" to "제목 2권", "q" to "다른 책")
        val next = resolve("a", queue = listOf("a", "TANK_9", "q"))!!
        assertEquals("q", next.archive.arcid)
        assertEquals("다른 책", next.archive.title)
        assertTrue(!next.isVolume)
        assertNull(resolve("a"))
        assertNull(resolve("a", queue = listOf("q")))
    }

    @Test
    fun `the last volume does not go back to earlier ones in a list with the newest first`() = runBlocking<Unit> {
        titles += mapOf("v5" to "제목 5권", "v4" to "제목 4권", "v3" to "제목 3권", "e5" to "제목 5권 [영어]", "q" to "다른 책")
        val next = resolve("v5", queue = listOf("v5", "e5", "v4", "v3", "q"))!!
        assertEquals("q", next.archive.arcid)
        assertTrue(!next.isVolume)
        assertNull("nothing else in the list", resolve("v5", queue = listOf("v5", "v4", "v3")))
    }

    @Test
    fun `earlier volumes are recognized by their own titles when the search fails`() = runBlocking<Unit> {
        titles += mapOf("v5" to "제목 5권", "v4" to "제목 4권", "c4" to "제목 4화")
        hanging = "/api/search"
        assertNull(resolve("v5", queue = listOf("v5", "v4"), timeoutMs = 500))
        assertEquals("chapters are another count", "c4", resolve("v5", queue = listOf("v5", "v4", "c4"), timeoutMs = 500)!!.archive.arcid)
        assertNull("a book without a title may be an earlier volume", resolve("v5", queue = listOf("v5", "gone"), timeoutMs = 500))
    }

    @Test
    fun `the last book of a tankoubon does not go back to the ones before it`() = runBlocking<Unit> {
        titles += mapOf("a" to "First", "b" to "Second", "c" to "Third", "q" to "Q")
        answers["/api/archives/c/tankoubons"] = """{"tankoubons":["TANK_1"]}"""
        answers["/api/tankoubons/TANK_1"] = """{"id":"TANK_1","archives":["a","b","c"]}"""
        assertEquals("q", resolve("c", queue = listOf("c", "b", "a", "q"))!!.archive.arcid)
    }

    @Test
    fun `a book without a number keeps the next entry even when its title cannot be read`() = runBlocking<Unit> {
        titles += mapOf("a" to "Best of 2024")
        assertEquals("gone", resolve("a", queue = listOf("a", "gone"))!!.archive.arcid)
    }

    @Test
    fun `a title without a number does not search`() = runBlocking<Unit> {
        titles += mapOf("a" to "Best of 2024", "q" to "Q")
        assertEquals("q", resolve("a", queue = listOf("a", "q"))!!.archive.arcid)
        assertEquals(0, searches.size)
    }

    @Test
    fun `a server that does not answer costs the timeout, not the list`() = runBlocking<Unit> {
        titles += mapOf("a" to "제목 3권", "b" to "제목 4권", "q" to "Q")
        hanging = "/api/archives/a/tankoubons"
        val next = resolve("a", queue = listOf("a", "q"), timeoutMs = 500)!!
        assertEquals("q", next.archive.arcid)
        assertTrue(!next.isVolume)
    }

    @Test
    fun `the next entry of a list skips tankoubons`() {
        val queue = listOf("a", "b", "TANK_x", "c")
        assertEquals("b", nextIn(queue, "a"))
        assertEquals("c", nextIn(queue, "b"))
        assertNull(nextIn(queue, "c"))
        assertNull(nextIn(queue, "zzz"))
        assertNull(nextIn(emptyList(), "a"))
    }

    @Test
    fun `a volume from outside the list is put behind the current book`() {
        assertEquals(listOf("a", "v", "b"), queueWith(listOf("a", "b"), current = "a", next = "v"))
        assertEquals(listOf("a", "v"), queueWith(listOf("a"), current = "a", next = "v"))
        assertEquals(listOf("a", "b", "v"), queueWith(listOf("a", "b", "v"), current = "a", next = "v"))
        assertEquals(listOf("b"), queueWith(listOf("b"), current = "a", next = "v"))
        // Newest first, from v3 on to v4: v3 must not follow v4.
        assertEquals(listOf("v4", "v2"), queueWith(listOf("v4", "v3", "v2"), current = "v3", next = "v4"))
    }

    private companion object {
        const val PAGE = 10
    }
}
