package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.ServerScanController.JobOp
import com.sus7898.lrrviewer.data.ServerScanController.Rescan
import com.sus7898.lrrviewer.data.ServerScanController.Watcher
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.api.LrrJson
import com.sus7898.lrrviewer.data.api.MinionJobDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** docs/design/2026-12-server-scan.md §6. MockWebServer with a path dispatcher and localhost (§F-3, §F-5). */
class ServerScanControllerTest {

    private lateinit var server: MockWebServer
    private lateinit var api: LrrApi
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var scope: CoroutineScope
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val metadataPuts = Collections.synchronizedList(mutableListOf<Map<String, String>>())

    /** Archive counts returned by successive `/api/info` calls; the last one repeats. */
    @Volatile private var infoCounts = listOf(1234)
    private val infoCalls = AtomicInteger(0)
    @Volatile private var shinobuMissing = false
    private val detailPolls = ConcurrentHashMap<String, AtomicInteger>()
    private val thumbPolls = AtomicInteger(0)

    @Volatile private var untaggedIds = listOf("u1", "u2", "u3")
    @Volatile private var untaggedCode = 200

    /** Response code for `POST /api/plugins/queue` (200 = normal). */
    @Volatile private var queueCode = 200
    /** Response code for `GET /api/archives/u1/metadata`. */
    @Volatile private var metadataCode = 200
    /** Finished-job body per arcid; overrides the defaults below. */
    private val resultOverride = ConcurrentHashMap<String, String>()

    private fun seen(): List<String> = synchronized(requests) { requests.toList() }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                requests += "${request.method} $path"
                fun json(body: String) = MockResponse().setBody(body)
                return when {
                    path == "/api/info" -> {
                        val n = infoCalls.getAndIncrement()
                        json("""{"version":"0.9.30","total_archives":"${infoCounts[minOf(n, infoCounts.size - 1)]}"}""")
                    }
                    path == "/api/shinobu" -> if (shinobuMissing) MockResponse().setResponseCode(404) else json("""{"success":1,"is_alive":1,"pid":"1608"}""")
                    path == "/api/shinobu/rescan" -> json("""{"operation":"shinobu_rescan","success":1,"new_pid":1727}""")
                    path == "/api/shinobu/restart" -> json("""{"operation":"shinobu_restart","success":1,"new_pid":1728}""")
                    path == "/api/archives/untagged" ->
                        if (untaggedCode != 200) MockResponse().setResponseCode(untaggedCode)
                        else json(untaggedIds.joinToString(",", "[", "]") { "\"$it\"" })
                    path == "/api/plugins/metadata" -> json(
                        """[{"namespace":"chaika","name":"Chaika","type":"metadata","icon":"data:xx","oneshot_arg":null,
                           "parameters":[{"type":"bool","desc":"x"}],"registry":null,"future_field":{"a":[1,2]}}]""",
                    )
                    path == "/api/plugins/queue" -> {
                        if (queueCode != 200) return MockResponse().setResponseCode(queueCode).setBody("""{"error":"x"}""")
                        val id = url.queryParameter("id")!!
                        assertEquals("chaika", url.queryParameter("plugin"))
                        json("""{"operation":"queue_plugin_exec","success":1,"job":${100 + id.last().digitToInt()}}""")
                    }
                    path.startsWith("/api/minion/") && path.endsWith("/detail") -> {
                        val job = path.split("/")[3]
                        val arc = "u" + job.last()
                        val args = """"task":"run_plugin","args":["chaika","$arc",null]"""
                        val polls = detailPolls.getOrPut(job) { AtomicInteger(0) }.incrementAndGet()
                        if (polls < 2) return json("""{"state":"active",$args}""")
                        resultOverride[arc]?.let { return json(it) }
                        when (job) {
                            "101" -> json("""{"state":"finished",$args,"result":{"type":"metadata","success":1,"data":{"new_tags":" artist:a, group:b"}}}""")
                            "102" -> json("""{"state":"finished",$args,"result":{"type":"metadata","success":1,"data":{"new_tags":""}}}""")
                            else -> json("""{"state":"finished",$args,"result":{"type":"metadata","success":0,"error":"No matching gallery","data":{"error":"No matching gallery"}}}""")
                        }
                    }
                    path == "/api/archives/u1/metadata" && request.method == "GET" && metadataCode != 200 ->
                        MockResponse().setResponseCode(metadataCode)
                    path == "/api/archives/u1/metadata" && request.method == "GET" ->
                        json("""{"arcid":"u1","title":"Title 1","tags":"date_added:1700000000","summary":"sum"}""")
                    path == "/api/archives/u1/metadata" && request.method == "PUT" -> {
                        val form = request.body.readUtf8().split("&").associate {
                            val (k, v) = it.split("=", limit = 2)
                            k to URLDecoder.decode(v, "UTF-8")
                        }
                        metadataPuts += form
                        json("""{"success":1}""")
                    }
                    path == "/api/search" -> json("""{"data":[],"recordsFiltered":"7","recordsTotal":"1241"}""")
                    path == "/api/regen_thumbs" -> json("""{"operation":"regen_thumbnails","success":1,"job":55}""")
                    path == "/api/minion/55" -> {
                        if (thumbPolls.incrementAndGet() < 2) json("""{"state":"active"}""") else json("""{"state":"finished","error":""}""")
                    }
                    path == "/api/search/cache" -> json("""{"operation":"clear_cache","success":1}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}", apiKey = "key"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun controller() = ServerScanController(
        api, settings, scope,
        rescanIntervalMs = 10, jobIntervalMs = 10, rescanTimeoutMs = 60_000, tagJobTimeoutMs = 60_000,
    )

    @Test
    fun `without an API key the status is read but nothing is written`() = runBlocking<Unit> {
        settings.value = settings.value.copy(apiKey = "")
        val c = controller()
        c.loadStatus()
        val s = c.state.value
        assertEquals(1234, s.info?.total_archives)
        assertEquals(Watcher.Unknown, s.watcher)
        assertEquals(listOf("u1", "u2", "u3"), s.untagged)
        assertTrue(s.plugins.isEmpty())
        c.rescan()
        c.regenThumbnails(false)
        c.clearSearchCache()
        c.startTagging("chaika")
        delay(100)
        assertEquals(Rescan.Idle, c.state.value.rescan)
        assertEquals(JobOp.Idle, c.state.value.thumbs)
        assertNull(c.state.value.tagRun)
        assertTrue(seen().none { it.startsWith("POST") || it.startsWith("DELETE") || it.endsWith("/api/shinobu") })
    }

    @Test
    fun `a server without the shinobu API is Unsupported and the rest still works`() = runBlocking<Unit> {
        shinobuMissing = true
        val c = controller()
        c.loadStatus()
        assertEquals(Watcher.Unsupported, c.state.value.watcher)
        assertEquals(1, c.state.value.plugins.size)
        c.clearSearchCache()
        withTimeout(5_000) { c.state.first { it.cache == JobOp.Done } }
    }

    @Test
    fun `plugin list with unknown fields parses`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        val p = c.state.value.plugins.single()
        assertEquals("chaika", p.namespace)
        assertEquals("Chaika", p.name)
        assertEquals("", p.oneshot_arg)
        assertEquals(Watcher.Status(alive = true, pid = 1608), c.state.value.watcher)
    }

    @Test
    fun `rescan follows the archive count until it settles`() = runBlocking<Unit> {
        infoCounts = listOf(1234, 1241)
        val c = controller()
        val poll = scope.launch { c.pollWhileVisible() }
        c.rescan()
        val done = withTimeout(10_000) { c.state.first { it.rescan is Rescan.Done }.rescan as Rescan.Done }
        assertEquals(Rescan.Done(before = 1234, after = 1241, newCount = 7, timedOut = false), done)
        assertTrue("POST /api/shinobu/rescan" in seen())
        poll.cancelAndJoin()
    }

    @Test
    fun `rescan with no new files ends after the count stays the same`() = runBlocking<Unit> {
        infoCounts = listOf(500)
        val c = controller()
        val poll = scope.launch { c.pollWhileVisible() }
        c.rescan()
        val done = withTimeout(10_000) { c.state.first { it.rescan is Rescan.Done }.rescan as Rescan.Done }
        assertEquals(500, done.before)
        assertEquals(500, done.after)
        poll.cancelAndJoin()
    }

    @Test
    fun `tagging queues every untagged archive and writes the plugin result back`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        c.startTagging("chaika")
        val run = withTimeout(10_000) { c.state.first { it.tagRun?.running == false }.tagRun!! }
        assertEquals(3, run.total)
        assertEquals(2, run.done)
        assertEquals(1, run.failed)
        assertEquals(1, run.changed)
        assertEquals("No matching gallery", run.lastError)
        assertEquals(3, seen().count { it == "POST /api/plugins/queue" })
        // Only u1 had new tags: appended, title and summary re-sent unchanged (overwrite API).
        val put = metadataPuts.single()
        assertEquals("date_added:1700000000, artist:a, group:b", put["tags"])
        assertEquals("Title 1", put["title"])
        assertEquals("sum", put["summary"])
    }

    @Test
    fun `stop before start of polling queues nothing more`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        c.startTagging("chaika")
        c.stopTagging()
        val run = withTimeout(10_000) { c.state.first { it.tagRun?.running == false }.tagRun!! }
        assertTrue(run.stopRequested)
        assertTrue(run.finished <= 3)
        assertTrue(run.finished == seen().count { it == "POST /api/plugins/queue" })
    }

    @Test
    fun `thumbnail regeneration follows the minion job`() = runBlocking<Unit> {
        val c = controller()
        val poll = scope.launch { c.pollWhileVisible() }
        c.regenThumbnails(force = false)
        withTimeout(10_000) { c.state.first { it.thumbs == JobOp.Done } }
        assertTrue(seen().any { it == "POST /api/regen_thumbs" })
        poll.cancelAndJoin()
    }

    @Test
    fun `the poll loop ends cleanly when its scope is cancelled`() = runBlocking<Unit> {
        infoCounts = (1..100_000).toList() // keeps changing: never settles
        val c = controller()
        c.rescan()
        withTimeout(5_000) { c.state.first { it.rescan is Rescan.Requested } }
        var failure: Throwable? = null
        val poll = scope.launch {
            try {
                c.pollWhileVisible()
            } catch (e: Throwable) {
                failure = e
                throw e
            }
        }
        delay(100)
        poll.cancelAndJoin()
        assertTrue(poll.isCancelled)
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        // Still "requested": leaving the screen does not end the rescan, coming back resumes polling.
        assertTrue(c.state.value.rescan is Rescan.Requested)
    }

    @Test
    fun `minion detail result is read leniently`() {
        fun parse(s: String) = LrrJson.instance.decodeFromString<MinionJobDetail>(s)
        val ok = parse("""{"state":"finished","result":{"success":"1","data":{"new_tags":"a:b,","title":"T","summary":"S"}},"notes":{}}""")
        assertTrue(ok.pluginSucceeded)
        assertEquals("a:b", ok.newTags)
        assertEquals("T", ok.newTitle)
        assertEquals("S", ok.newSummary)
        val bad = parse("""{"state":"finished","result":{"success":0,"error":"boom"}}""")
        assertFalse(bad.pluginSucceeded)
        assertEquals("boom", bad.pluginError)
        val none = parse("""{"state":"active","result":null}""")
        assertFalse(none.pluginSucceeded)
        assertEquals("", none.newTags)
        assertNull(none.newTitle)
    }

    // ------------------------------------------------------------------ review fixes (TROUBLESHOOTING §J-3, §K-6)

    private suspend fun runToEnd(c: ServerScanController): ServerScanController.TagRun {
        c.loadStatus()
        c.startTagging("chaika")
        return withTimeout(10_000) { c.state.first { it.tagRun?.running == false }.tagRun!! }
    }

    private fun puts() = synchronized(metadataPuts) { metadataPuts.toList() }

    @Test
    fun `queue endpoint 404 marks tagging unsupported and ends the run at once`() = runBlocking<Unit> {
        queueCode = 404
        val c = controller()
        val run = runToEnd(c)
        assertFalse(c.state.value.taggingSupported)
        assertEquals(1, seen().count { it == "POST /api/plugins/queue" })
        assertEquals(0, run.failed)
        assertTrue(run.aborted != null)
    }

    @Test
    fun `queue endpoint 405 is also unsupported`() = runBlocking<Unit> {
        queueCode = 405
        val c = controller()
        runToEnd(c)
        assertFalse(c.state.value.taggingSupported)
    }

    @Test
    fun `401 ends the run with the API key message instead of failing every archive`() = runBlocking<Unit> {
        queueCode = 401
        val c = controller()
        val run = runToEnd(c)
        assertEquals(1, seen().count { it == "POST /api/plugins/queue" })
        assertTrue(run.aborted!!.contains("API 키"))
        assertTrue(c.state.value.taggingSupported)
    }

    @Test
    fun `repeated queue failures stop the run after three`() = runBlocking<Unit> {
        queueCode = 500
        untaggedIds = (1..9).map { "u$it" } // more archives than the limit
        val c = controller()
        val run = runToEnd(c)
        assertEquals(3, seen().count { it == "POST /api/plugins/queue" })
        assertTrue(run.aborted!!.contains("연속 3번"))
    }

    @Test
    fun `no PUT when the metadata read fails, the result is empty, the job failed or belongs to another archive`() = runBlocking<Unit> {
        metadataCode = 500 // u1: read fails
        resultOverride["u2"] = """{"state":"failed","task":"run_plugin","args":["chaika","u2"]}"""
        resultOverride["u3"] = """{"state":"finished","task":"run_plugin","args":["chaika","OTHER"],"result":{"success":1,"data":{"new_tags":"x:y"}}}"""
        val c = controller()
        val run = runToEnd(c)
        assertEquals(0, run.done)
        assertEquals(3, run.failed)
        assertTrue(puts().isEmpty())
    }

    @Test
    fun `title is replaced, a blank summary keeps the old one`() = runBlocking<Unit> {
        resultOverride["u1"] = """{"state":"finished","task":"run_plugin","args":["chaika","u1"],"result":{"success":1,"data":{"new_tags":"","title":"New title","summary":"  "}}}"""
        val c = controller()
        runToEnd(c)
        val put = puts().single()
        assertEquals("New title", put["title"])
        assertEquals("sum", put["summary"])
        assertEquals("date_added:1700000000", put["tags"])
    }

    @Test
    fun `changing the server stops the run and resets the state`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        c.startTagging("chaika")
        withTimeout(5_000) { c.state.first { it.tagRun != null } }
        settings.value = settings.value.copy(serverUrl = "http://localhost:1")
        withTimeout(5_000) { c.state.first { it.tagRun == null && it.untagged == null && it.info == null } }
        delay(300)
        assertTrue(puts().isEmpty())
        assertEquals(null, c.state.value.tagRun)
    }

    @Test
    fun `rescan timeout counts only time spent polling`() = runBlocking<Unit> {
        infoCounts = listOf(10, 13)
        val c = ServerScanController(api, settings, scope, rescanIntervalMs = 10, jobIntervalMs = 10, rescanTimeoutMs = 50)
        c.rescan()
        withTimeout(5_000) { c.state.first { it.rescan is Rescan.Requested } }
        delay(300) // the screen is away: longer than the timeout, but nothing polls
        val poll = scope.launch { c.pollWhileVisible() }
        val done = withTimeout(10_000) { c.state.first { it.rescan is Rescan.Done }.rescan as Rescan.Done }
        assertFalse(done.timedOut)
        assertEquals(13, done.after)
        poll.cancelAndJoin()
    }

    @Test
    fun `failed untagged count drops the old list`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        assertEquals(3, c.state.value.untagged!!.size)
        untaggedCode = 500
        c.recountUntagged()
        withTimeout(5_000) { c.state.first { it.untaggedError != null } }
        assertNull(c.state.value.untagged)
    }
}
