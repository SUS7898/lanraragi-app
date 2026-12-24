package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.ServerScanController.JobOp
import com.sus7898.lrrviewer.data.ServerScanController.Scan
import com.sus7898.lrrviewer.data.ServerScanController.ScanKind
import com.sus7898.lrrviewer.data.ServerScanController.ScanResult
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

/** docs/design/2026-12-server-scan.md §6, 2026-12-bundle-a.md A4. MockWebServer with a path dispatcher and localhost (§F-3, §F-5). */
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
    /** This many `/api/info` calls fail first. */
    private val infoFailures = AtomicInteger(0)
    @Volatile private var hasPassword = true
    @Volatile private var shinobuMissing = false
    /** Body of the restart / rescan answer. */
    @Volatile private var scanBody = """{"operation":"x","success":1,"new_pid":1727}"""
    /** This many metadata PUTs answer 423 (locked) first. */
    private val lockedPuts = AtomicInteger(0)
    private val putAttempts = AtomicInteger(0)
    /** Clock of the controllers made by [controller]. */
    @Volatile private var clock = 1_000_000L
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
                        if (infoFailures.getAndDecrement() > 0) return MockResponse().setResponseCode(500)
                        val n = infoCalls.getAndIncrement()
                        json("""{"version":"0.9.30","has_password":"${if (hasPassword) 1 else 0}","total_archives":"${infoCounts[minOf(n, infoCounts.size - 1)]}"}""")
                    }
                    path == "/api/shinobu" -> if (shinobuMissing) MockResponse().setResponseCode(404) else json("""{"success":1,"is_alive":1,"pid":"1608"}""")
                    path == "/api/shinobu/rescan" || path == "/api/shinobu/restart" ->
                        if (shinobuMissing) MockResponse().setResponseCode(404) else json(scanBody)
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
                        putAttempts.incrementAndGet()
                        if (lockedPuts.getAndDecrement() > 0) return MockResponse().setResponseCode(423).setBody("""{"error":"locked"}""")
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
        scanIntervalMs = 5, jobIntervalMs = 10, tagJobTimeoutMs = 60_000, now = { clock },
    )

    /** Starts a scan, polls it like a visible screen until it ends. */
    private suspend fun scanToEnd(c: ServerScanController, kind: ScanKind): Scan.Finished {
        val poll = scope.launch { c.pollWhileVisible() }
        assertTrue(c.startScan(kind))
        val done = withTimeout(20_000) { c.state.first { it.scan is Scan.Finished }.scan as Scan.Finished }
        poll.cancelAndJoin()
        return done
    }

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
        assertFalse(c.checkWritable())
        assertFalse(c.startScan(ScanKind.Quick))
        c.regenThumbnails(false)
        c.clearSearchCache()
        c.startTagging("chaika")
        delay(100)
        assertEquals(Scan.Idle, c.state.value.scan)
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
    fun `quick scan restarts the watcher and waits for a late first archive`() = runBlocking<Unit> {
        infoCounts = List(16) { 10 } + 12
        val done = scanToEnd(controller(), ScanKind.Quick)
        assertEquals(Scan.Finished(ScanKind.Quick, before = 10, after = 12, result = ScanResult.Added(2), watcherAlive = true, newTotal = 7), done)
        assertTrue("POST /api/shinobu/restart" in seen())
        assertFalse("POST /api/shinobu/rescan" in seen())
    }

    @Test
    fun `full scan clears the file list and waits longer for the first archive`() = runBlocking<Unit> {
        infoCounts = List(50) { 10 } + 13
        val done = scanToEnd(controller(), ScanKind.Full)
        assertEquals(ScanResult.Added(3), done.result)
        assertTrue("POST /api/shinobu/rescan" in seen())
        assertFalse("POST /api/shinobu/restart" in seen())
    }

    @Test
    fun `a long gap between two archives does not end the scan`() = runBlocking<Unit> {
        infoCounts = listOf(10) + List(ServerScanController.SETTLED_POLLS) { 11 } + 12
        assertEquals(ScanResult.Added(2), scanToEnd(controller(), ScanKind.Quick).result)
    }

    @Test
    fun `no change ends as nothing yet, later for a full scan`() = runBlocking<Unit> {
        infoCounts = listOf(500)
        val done = scanToEnd(controller(), ScanKind.Quick)
        assertEquals(ScanResult.NoneYet, done.result)
        assertEquals(500, done.after)
        assertEquals(1 + ServerScanController.QUICK_NONE_POLLS, infoCalls.get())
        infoCalls.set(0)
        assertEquals(ScanResult.NoneYet, scanToEnd(controller(), ScanKind.Full).result)
        assertEquals(1 + ServerScanController.FULL_NONE_POLLS, infoCalls.get())
    }

    @Test
    fun `a scan that never settles gives up with maybe still running`() = runBlocking<Unit> {
        infoCounts = (10..100_000).toList()
        val done = scanToEnd(controller(), ScanKind.Quick)
        assertEquals(ScanResult.StillRunningMaybe, done.result)
        assertEquals(ServerScanController.MAX_POLLS, done.added)
    }

    @Test
    fun `success 0 in a 200 answer is a failure`() = runBlocking<Unit> {
        scanBody = """{"operation":"shinobu_restart","success":0,"error":"no watcher"}"""
        val c = controller()
        c.startScan(ScanKind.Quick)
        val failed = withTimeout(5_000) { c.state.first { it.scan is Scan.Failed }.scan as Scan.Failed }
        assertTrue(failed.message.contains("no watcher"))
    }

    @Test
    fun `an unknown count before the scan is not turned into an increase`() = runBlocking<Unit> {
        infoFailures.set(1)
        infoCounts = listOf(12, 12, 14)
        val done = scanToEnd(controller(), ScanKind.Quick)
        assertNull(done.before)
        assertEquals(14, done.after)
        assertEquals(ScanResult.Added(null), done.result)
        assertNull(done.added)
    }

    @Test
    fun `a second scan is refused while one is running`() = runBlocking<Unit> {
        val c = controller()
        assertTrue(c.startScan(ScanKind.Quick))
        assertFalse(c.startScan(ScanKind.Full))
        withTimeout(5_000) { c.state.first { (it.scan as? Scan.Running)?.accepted == true } }
        assertFalse(c.startScan(ScanKind.Quick))
        assertEquals(1, seen().count { it.startsWith("POST /api/shinobu") })
    }

    @Test
    fun `an old server without the scan API is Unsupported`() = runBlocking<Unit> {
        shinobuMissing = true
        val c = controller()
        c.startScan(ScanKind.Quick)
        withTimeout(5_000) { c.state.first { it.scan == Scan.Unsupported } }
    }

    @Test
    fun `a server without a password takes a scan without a key`() = runBlocking<Unit> {
        settings.value = settings.value.copy(apiKey = "")
        hasPassword = false
        val c = controller()
        assertFalse(c.canWriteNow) // server info not read yet
        assertTrue(c.checkWritable())
        assertTrue(c.startScan(ScanKind.Quick))
        withTimeout(5_000) { c.state.first { (it.scan as? Scan.Running)?.accepted == true } }
        assertTrue("POST /api/shinobu/restart" in seen())
    }

    @Test
    fun `two visible screens share one polling loop and the second takes over`() = runBlocking<Unit> {
        infoCounts = listOf(500)
        val c = controller()
        val first = scope.launch { c.pollWhileVisible() }
        val second = scope.launch { c.pollWhileVisible() }
        c.startScan(ScanKind.Quick)
        withTimeout(5_000) { c.state.first { ((it.scan as? Scan.Running)?.polls ?: 0) >= 5 } }
        first.cancelAndJoin()
        withTimeout(10_000) { c.state.first { it.scan is Scan.Finished } }
        // One request per counted poll (one more when the cancelled loop had a request on its way), never two loops' worth.
        assertTrue("info calls: ${infoCalls.get()}", infoCalls.get() in 21..22)
        second.cancelAndJoin()
    }

    @Test
    fun `nothing counts down while no screen polls`() = runBlocking<Unit> {
        infoCounts = listOf(10, 13)
        val c = controller()
        c.startScan(ScanKind.Quick)
        withTimeout(5_000) { c.state.first { (it.scan as? Scan.Running)?.accepted == true } }
        delay(300) // the screens are away: longer than 20 poll intervals
        assertEquals(0, (c.state.value.scan as Scan.Running).polls)
        val poll = scope.launch { c.pollWhileVisible() }
        val done = withTimeout(10_000) { c.state.first { it.scan is Scan.Finished }.scan as Scan.Finished }
        assertEquals(ScanResult.Added(3), done.result)
        poll.cancelAndJoin()
    }

    @Test
    fun `a finished scan is announced once and warns before the next one`() = runBlocking<Unit> {
        infoCounts = listOf(10, 11)
        val c = controller()
        assertFalse(c.scanEndedRecently())
        val done = scanToEnd(c, ScanKind.Quick)
        val notice = c.state.value.scanNotice!!
        assertEquals(done, notice.scan)
        c.consumeScanNotice(notice.id + 1) // a stale snackbar must not swallow a newer notice
        assertEquals(notice, c.state.value.scanNotice)
        c.consumeScanNotice(notice.id)
        assertNull(c.state.value.scanNotice)

        c.dismissBanner()
        assertTrue(c.state.value.bannerDismissed)
        withTimeout(5_000) { while (!c.scanEndedRecently()) delay(5) }
        clock += 5 * 60_000L
        assertFalse(c.scanEndedRecently())
        c.startScan(ScanKind.Quick)
        assertFalse(c.state.value.bannerDismissed)
    }

    @Test
    fun `tagging is refused while a scan runs`() = runBlocking<Unit> {
        val c = controller()
        c.loadStatus()
        c.startScan(ScanKind.Quick)
        c.startTagging("chaika")
        assertNull(c.state.value.tagRun)
        delay(100)
        assertEquals(0, seen().count { it == "POST /api/plugins/queue" })
    }

    @Test
    fun `a locked archive is read again and retried twice`() = runBlocking<Unit> {
        lockedPuts.set(2)
        val run = runToEnd(controller())
        assertEquals(1, run.changed)
        assertEquals(1, run.failed) // u3, as always
        assertEquals(3, putAttempts.get())
        assertEquals(3, seen().count { it == "GET /api/archives/u1/metadata" })
        assertEquals("date_added:1700000000, artist:a, group:b", puts().single()["tags"])
    }

    @Test
    fun `an archive that stays locked fails after the retries`() = runBlocking<Unit> {
        lockedPuts.set(99)
        val run = runToEnd(controller())
        assertEquals(0, run.changed)
        assertEquals(2, run.failed)
        assertEquals(3, putAttempts.get())
        assertTrue(puts().isEmpty())
    }

    @Test
    fun `changing the server forgets a running scan`() = runBlocking<Unit> {
        val c = controller()
        c.startScan(ScanKind.Quick)
        withTimeout(5_000) { c.state.first { (it.scan as? Scan.Running)?.accepted == true } }
        settings.value = settings.value.copy(apiKey = "other")
        withTimeout(5_000) { c.state.first { it.scan == Scan.Idle } }
        assertFalse(c.scanEndedRecently())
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
        c.startScan(ScanKind.Quick)
        withTimeout(5_000) { c.state.first { it.scan is Scan.Running } }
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
        // Still running: leaving the screen does not end the scan, coming back resumes polling.
        assertTrue(c.state.value.scan is Scan.Running)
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
    fun `a plugin cannot set the rating or the added date`() = runBlocking<Unit> {
        resultOverride["u1"] = """{"state":"finished","task":"run_plugin","args":["chaika","u1"],"result":{"success":1,"data":{"new_tags":"rating:5, date_added:1, artist:z"}}}"""
        val c = controller()
        runToEnd(c)
        assertEquals("date_added:1700000000, artist:z", puts().single()["tags"])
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
