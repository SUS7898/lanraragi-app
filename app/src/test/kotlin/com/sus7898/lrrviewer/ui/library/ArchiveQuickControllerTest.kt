package com.sus7898.lrrviewer.ui.library

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections

/** docs/design/2026-12-continue-reading-long-press.md §6. MockWebServer per §F-3 (localhost) and §F-5 (path dispatcher). */
class ArchiveQuickControllerTest {

    private lateinit var server: MockWebServer
    private lateinit var api: LrrApi
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var scope: CoroutineScope
    private lateinit var dao: FakeReadingProgressDao
    private lateinit var progress: ReadingProgressRepository
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var tracksProgress = true
    @Volatile private var flakyFailures = 1

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                requests += "${request.method} $path"
                return when {
                    path == "/api/archives/x/metadata" -> MockResponse().setBody("""{"arcid":"x","title":"X","pagecount":"20","isnew":"false"}""")
                    path == "/api/archives/gone/metadata" -> MockResponse().setResponseCode(404).setBody("""{"error":"no"}""")
                    path == "/api/archives/flaky/metadata" ->
                        if (flakyFailures-- > 0) MockResponse().setResponseCode(500) else MockResponse().setBody("""{"arcid":"flaky","title":"F"}""")
                    path.startsWith("/api/archives/x/progress/") -> MockResponse().setBody("""{"success":1}""")
                    path == "/api/info" -> MockResponse().setBody("""{"server_tracks_progress":"${if (tracksProgress) 1 else 0}"}""")
                    path == "/api/categories/bookmark_link" -> MockResponse().setBody("""{"category_id":"","success":1}""")
                    path == "/api/categories" -> MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}", apiKey = "key", syncProgress = true))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        dao = FakeReadingProgressDao()
        progress = ReadingProgressRepository(dao)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun controller() = ArchiveQuickController(scope, api, FavoritesRepository(api, settings), progress, settings)

    /** Copy under the list's lock: the server thread may still be adding (favourites refresh). */
    private fun seen(): List<String> = synchronized(requests) { requests.toList() }

    private fun metadataCalls(id: String) = seen().count { it == "GET /api/archives/$id/metadata" }

    private suspend fun waitFor(what: String, cond: () -> Boolean) = withTimeout(5_000) {
        while (!cond()) delay(20)
        assertTrue(what, cond())
    }

    @Test
    fun `an archive from the library opens at once without a request`() = runBlocking {
        val c = controller()
        c.open("x", known = Archive(arcid = "x", title = "Known"))
        val s = c.state.value!!
        assertEquals("Known", s.title)
        assertNotNull(s.archive)
        assertTrue(!s.loading)
        assertEquals(0, metadataCalls("x"))
    }

    @Test
    fun `an unknown archive reads metadata once, then from the cache`() = runBlocking {
        val c = controller()
        c.open("x")
        val s = withTimeout(5_000) { c.state.first { it?.archive != null }!! }
        assertEquals("X", s.title)
        assertEquals(20, s.archive!!.pagecount)
        assertTrue(!s.loading)
        c.close()
        c.open("x")
        assertNotNull(c.state.value!!.archive)
        assertEquals(1, metadataCalls("x"))
    }

    @Test
    fun `a 404 gives the reduced sheet`() = runBlocking {
        progress.record("gone", "Deleted book", 3, 10)
        val row = progress.get("gone")!!
        val c = controller()
        c.open("gone", row = row)
        assertEquals("Deleted book", c.state.value!!.title) // the history title while loading
        val s = withTimeout(5_000) { c.state.first { it?.error != null }!! }
        assertNull(s.archive)
        assertTrue(!s.loading)
        assertEquals("서버에서 찾을 수 없음", s.error)
        // "기록에서 삭제" still works there.
        c.removeProgress()
        waitFor("row deleted") { runBlocking { progress.get("gone") } == null }
        assertNull(c.state.value)
        assertTrue(dao.tombstoneRows.value.keys.any { it.second == "gone" })
    }

    @Test
    fun `retry after a failure loads the archive`() = runBlocking {
        val c = controller()
        c.open("flaky")
        withTimeout(5_000) { c.state.first { it?.error != null } }
        c.retry()
        val s = withTimeout(5_000) { c.state.first { it?.archive != null }!! }
        assertNull(s.error)
        assertEquals("F", s.title)
    }

    private fun progressPuts() = seen().count { it.startsWith("PUT /api/archives/x/progress/") }

    private suspend fun completeX(c: ArchiveQuickController): ArchiveQuickController.Notice {
        progress.record("x", "X", 4, 20)
        c.open("x", row = progress.get("x")!!)
        withTimeout(5_000) { c.state.first { it?.archive != null } }
        c.markCompleted()
        return withTimeout(5_000) { c.notice.first { it?.undoable == true }!! }
    }

    @Test
    fun `mark completed sends server progress only after the snackbar ends without undo`() = runBlocking<Unit> {
        val c = controller()
        val n = completeX(c)
        assertEquals("완독으로 표시함", n.text)
        val done = progress.get("x")!!
        assertEquals(19, done.page)
        assertTrue(done.isCompleted)
        delay(200)
        assertEquals(0, progressPuts()) // not while undo is still possible
        c.consumeNotice(n.id)
        waitFor("PUT progress/20") { "PUT /api/archives/x/progress/20" in seen() }
        assertNull(c.notice.value)
    }

    @Test
    fun `undo restores locally and the server is never told`() = runBlocking<Unit> {
        val c = controller()
        val n = completeX(c)
        c.undo(n.id)
        c.consumeNotice(n.id) // the host's finally
        waitFor("restored") { runBlocking { progress.get("x") }?.page == 4 }
        delay(200)
        assertEquals(0, progressPuts())
    }

    @Test
    fun `a cancelled snackbar is consumed, so no undo afterwards and no second showing`() = runBlocking<Unit> {
        val c = controller()
        val n = completeX(c)
        c.consumeNotice(n.id) // host left composition mid-snackbar
        assertNull(c.notice.value)
        progress.record("x", "X", 0, 20) // read again in the reader meanwhile
        c.undo(n.id) // a stale undo must not overwrite that
        delay(200)
        assertEquals(0, progress.get("x")!!.page)
        waitFor("completion committed") { progressPuts() == 1 }
    }

    @Test
    fun `consuming an older notice keeps the newer one`() = runBlocking<Unit> {
        val c = controller()
        val n = completeX(c) // closes the sheet
        c.open("x", row = progress.get("x")!!)
        c.removeProgress()
        val newer = withTimeout(5_000) { c.notice.first { it != null && it.id != n.id }!! }
        c.consumeNotice(n.id)
        assertEquals(newer, c.notice.value)
    }

    @Test
    fun `mark completed without server tracking stays local`() = runBlocking<Unit> {
        tracksProgress = false
        val c = controller()
        val n = completeX(c)
        c.consumeNotice(n.id)
        waitFor("info read") { "GET /api/info" in seen() }
        delay(200)
        assertEquals(0, progressPuts())
        assertTrue(progress.get("x")!!.isCompleted)
    }

    @Test
    fun `mark completed with the setting off never asks the server`() = runBlocking<Unit> {
        settings.value = settings.value.copy(syncProgress = false)
        val c = controller()
        val n = completeX(c)
        c.consumeNotice(n.id)
        delay(200)
        assertTrue(seen().none { it.startsWith("PUT /api/archives/x/progress/") || it == "GET /api/info" })
    }

    // ------------------------------------------------------------------ library cards (docs/design/2026-12-bundle-b.md B4)

    @Test
    fun `a library card can be finished without a history row, and undo removes the row again`() = runBlocking<Unit> {
        val c = controller()
        c.open("x", known = Archive(arcid = "x", title = "X", pagecount = 20))
        assertTrue(c.state.value!!.canComplete)
        c.markCompleted()
        val n = withTimeout(5_000) { c.notice.first { it?.undoable == true }!! }
        assertNull(c.state.value) // closed: the sheet would cover the snackbar
        assertTrue(progress.get("x")!!.isCompleted)
        c.undo(n.id)
        c.consumeNotice(n.id)
        waitFor("row gone") { runBlocking { progress.get("x") } == null }
        assertTrue(dao.tombstoneRows.value.isEmpty())
        delay(200)
        assertEquals(0, progressPuts())
    }

    @Test
    fun `finishing for good reads the card again after the server knows`() = runBlocking<Unit> {
        val changed = Collections.synchronizedList(mutableListOf<Archive>())
        val c = ArchiveQuickController(scope, api, FavoritesRepository(api, settings), progress, settings, onArchiveChanged = { changed += it })
        c.open("x", known = Archive(arcid = "x", title = "X", pagecount = 20))
        c.markCompleted()
        val n = withTimeout(5_000) { c.notice.first { it?.undoable == true }!! }
        c.consumeNotice(n.id)
        waitFor("card changed") { changed.size == 1 }
        val order = seen().filter { it.contains("/archives/x/") }
        assertEquals(listOf("PUT /api/archives/x/progress/20", "GET /api/archives/x/metadata"), order)
    }

    @Test
    fun `the read row says where reading goes on`() = runBlocking<Unit> {
        val known = Archive(arcid = "x", title = "X", pagecount = 20, progress = 5)
        val c = controller()
        c.open("x", known = known)
        assertEquals(4, c.state.value!!.resumePage)
        assertNull(c.state.value!!.local)
        progress.record("x", "X", 9, 20)
        waitFor("follows the reader") { c.state.value?.resumePage == 9 }
        assertNull(c.state.value!!.progress) // no "기록에서 삭제" on a library card
        progress.remove("x")
        waitFor("stays open without the row") { c.state.value?.resumePage == 4 }
        c.open("x", known = known.copy(progress = 20))
        assertEquals(0, c.state.value!!.resumePage)
        assertTrue(!c.state.value!!.canComplete)
        c.open("TANK_1", known = Archive(arcid = "TANK_1", pagecount = 200))
        assertTrue(!c.state.value!!.canComplete)
    }

    @Test
    fun `the sheet follows the history row and closes when it is deleted elsewhere`() = runBlocking {
        progress.record("x", "X", 4, 20)
        val c = controller()
        c.open("x", row = progress.get("x")!!)
        progress.record("x", "X", 9, 20)
        waitFor("header updated") { c.state.value?.progress?.page == 9 }
        progress.remove("x")
        waitFor("closed") { c.state.value == null }
    }
}
