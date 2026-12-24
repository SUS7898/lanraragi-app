package com.sus7898.lrrviewer.ui.reader

import android.content.ContextWrapper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import coil3.ImageLoader
import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.copyForRestore
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.db.PageInfoDao
import com.sus7898.lrrviewer.data.db.ReadingProgressDao
import com.sus7898.lrrviewer.data.sync.SyncMerge
import com.sus7898.lrrviewer.data.sync.SyncSnapshot
import com.sus7898.lrrviewer.data.sync.SyncedProgress
import com.sus7898.lrrviewer.routeArgumentNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression test for the v0.1.7 crash on every reader open (docs/TROUBLESHOOTING.md I-1): viewModelScope runs on
 * Dispatchers.Main.immediate, so a launch in `init` executes on the spot. It read a property declared further down
 * the class, which Kotlin had not initialized yet. This test really constructs the ViewModel the way production does.
 */
class ReaderViewModelInitTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var server: MockWebServer
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var deps: ReaderViewModel.Deps

    /** Server side of the progress tests: `progress` of the archive (1-based, 0 = unread) and the pages PUT back. */
    @Volatile private var serverProgress = 0
    @Volatile private var tracksProgress = false
    @Volatile private var infoFails = false
    @Volatile private var putsFail = false

    /** The PUT of this page (1-based) is answered only after the latch opens. */
    @Volatile private var heldPut: Pair<Int, CountDownLatch>? = null
    private val progressPuts = java.util.concurrent.CopyOnWriteArrayList<Int>()
    private val uncaught get() = main.uncaught

    /** DAOs and ImageLoader are interfaces; anything the reader does not need here answers "nothing". */
    private inline fun <reified T : Any> fake(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            when {
                method.returnType == Flow::class.java -> emptyFlow<Any>()
                method.name == "forArchive" || method.name == "all" || method.name == "tombstones" -> emptyList<Any>()
                method.returnType == Void.TYPE || method.name.startsWith("get") || method.name == "enqueue" -> null
                else -> Unit
            }
        } as T

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/api/archives/$ID/metadata" -> MockResponse().setBody("""{"arcid":"$ID","title":"t","pagecount":3,"progress":"$serverProgress"}""")
                "/api/archives/$ID/files" ->
                    MockResponse().setBody("""{"pages":["./api/archives/$ID/page?path=0","./api/archives/$ID/page?path=1","./api/archives/$ID/page?path=2"]}""")
                "/api/archives/$ID/files/thumbnails" ->
                    MockResponse().setBody("""{"operation":"generate_page_thumbnails","success":1,"message":"No job queued, all thumbnails already exist."}""")
                "/api/info" -> if (infoFails) MockResponse().setResponseCode(500) else MockResponse().setBody("""{"name":"t","version":"0.9","server_tracks_progress":"${if (tracksProgress) 1 else 0}"}""")
                else -> {
                    val path = request.requestUrl!!.encodedPath
                    if (request.method == "PUT" && path.startsWith("/api/archives/$ID/progress/")) {
                        val page = path.substringAfterLast('/').toInt()
                        progressPuts += page
                        heldPut?.let { (held, latch) -> if (held == page) latch.await(10, TimeUnit.SECONDS) }
                        if (putsFail) MockResponse().setResponseCode(500) else MockResponse().setBody("""{"success":1}""")
                    } else {
                        MockResponse().setResponseCode(404)
                    }
                }
            }
        }
        server.start()
        // prefetchPages = 0: no Coil request is built, so the Android-only parts of ImageRequest stay out of this JVM test.
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}", prefetchPages = 0, readingMode = ReadingMode.RTL))
        val api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
        val store = PageImageStore(ContextWrapper(null), fake<ImageLoader>())
        deps = ReaderViewModel.Deps(
            api = api,
            progress = ReadingProgressRepository(fake<ReadingProgressDao>()),
            pageInfo = PageInfoRepository(fake<PageInfoDao>(), store),
            store = store,
            settings = settings,
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** The handle as navigation creates it for `ReaderRoute(id, page)`: the route arguments are already in it. */
    private fun routeHandle(page: Int) = SavedStateHandle(mapOf("id" to ID, "page" to page))

    private fun reader(requestedPage: Int, readerDeps: ReaderViewModel.Deps = deps, saved: SavedStateHandle = routeHandle(requestedPage)) =
        main.track(ReaderViewModel(readerDeps, ID, requestedPage, saved = saved))

    @Test
    fun `constructing the reader view model does not crash and it follows the thumbnail state`() = main.runTest {
        val vm = reader(-1)
        assertTrue("uncaught during construction: $uncaught", uncaught.isEmpty())

        val loaded = withTimeout(10_000) { vm.state.first { !it.loading } }
        assertNull(loaded.error)
        assertEquals(3, loaded.pageCount)
        assertEquals(ThumbState.Idle, loaded.thumbs)

        // The collector started in init must really be running: this is what died in v0.1.7.
        vm.preparePageThumbnails()
        withTimeout(10_000) { vm.state.first { it.thumbs == ThumbState.Ready } }
        assertTrue(vm.pageThumbnailUrl(1).contains("thumbnail?page=2"))
        assertTrue("uncaught: $uncaught", uncaught.isEmpty())
    }

    @Test
    fun `the continuous toggle goes to webtoon and back to the previous choice`() = main.runTest {
        val vm = reader(-1)
        withTimeout(10_000) { vm.state.first { !it.loading } }

        vm.toggleContinuous()
        assertEquals(ReadingMode.WEBTOON, vm.state.value.readingModeOverride)
        vm.toggleContinuous()
        assertNull(vm.state.value.readingModeOverride)

        vm.setReadingModeOverride(ReadingMode.LTR)
        vm.toggleContinuous()
        assertEquals(ReadingMode.WEBTOON, vm.state.value.readingModeOverride)
        vm.toggleContinuous()
        assertEquals(ReadingMode.LTR, vm.state.value.readingModeOverride)
        assertTrue("uncaught: $uncaught", uncaught.isEmpty())
    }

    @Test
    fun `a failing local database does not take the reader down`() = main.runTest {
        val broken = Proxy.newProxyInstance(ReadingProgressDao::class.java.classLoader, arrayOf(ReadingProgressDao::class.java)) { _, method, _ ->
            if (method.returnType == Flow::class.java) emptyFlow<Any>() else throw IllegalStateException("database or disk is full")
        } as ReadingProgressDao
        val brokenDeps = ReaderViewModel.Deps(deps.api, ReadingProgressRepository(broken), deps.pageInfo, deps.store, settings, deps.appScope)
        val vm = reader(-1, readerDeps = brokenDeps)
        val loaded = withTimeout(10_000) { vm.state.first { !it.loading } }
        assertNull(loaded.error)
        assertEquals(3, loaded.pageCount)

        vm.setReadingModeOverride(ReadingMode.LTR)
        assertEquals(ReadingMode.LTR, vm.state.value.readingModeOverride)
        assertTrue(vm.state.value.message != null)
        assertTrue("uncaught: $uncaught", uncaught.isEmpty())
    }

    // ------------------------------------------------------------------ start page (docs/design/2026-12-bundle-a.md A3)

    private suspend fun loaded(vm: ReaderViewModel) = withTimeout(10_000) { vm.state.first { !it.loading } }

    /** Waits until the current page was sent to the server, and longer than the 0.7 s write delay for a stray later write. */
    private suspend fun awaitProgressPut(vm: ReaderViewModel) {
        // Each call saves the current page at once; repeated because the server's "tracks progress" flag loads after the pages.
        withTimeout(10_000) { while (progressPuts.isEmpty()) { vm.setReadingModeOverride(null); delay(50) } }
        delay(1_000)
    }

    @Test
    fun `refreshing stays on the current page and never sends the old one to the server`() = main.runTest {
        tracksProgress = true
        val vm = reader(0)
        assertEquals(0, loaded(vm).currentPage)
        vm.onPageChanged(2)
        vm.load()
        assertTrue(vm.state.value.loading)
        assertEquals(2, loaded(vm).currentPage)
        vm.onPageChanged(vm.state.value.currentPage) // what the pager reports once it is shown again
        awaitProgressPut(vm)
        assertEquals(setOf(3), progressPuts.toSet())
    }

    @Test
    fun `a reader recreated after process death continues on the saved page`() = main.runTest {
        for (requested in listOf(0, -1)) {
            val saved = routeHandle(requested)
            val vm = reader(requested, saved = saved)
            loaded(vm)
            vm.onPageChanged(1)
            assertEquals(1, loaded(reader(requested, saved = saved.copyForRestore())).currentPage)
        }
    }

    @Test
    fun `the reader leaves the route arguments in its handle alone`() = main.runTest {
        assertTrue("id" in routeArgumentNames && "page" in routeArgumentNames)
        val saved = SavedStateHandle()
        val vm = reader(0, saved = saved)
        loaded(vm)
        vm.onPageChanged(1)
        assertTrue(saved.keys().isNotEmpty())
        assertEquals(emptySet<String>(), saved.keys() intersect routeArgumentNames)
    }

    /** Opens the 3-page book; [local] = 0-based page of this device's history (null = none), [server] = 1-based server progress. */
    private suspend fun open(
        requested: Int,
        local: Int?,
        server: Int,
        progress: ReadingProgressRepository = ReadingProgressRepository(FakeReadingProgressDao()),
        tracks: Boolean = true,
    ): ReaderViewModel {
        tracksProgress = tracks
        serverProgress = server
        progressPuts.clear()
        if (local != null) progress.record(ID, "t", page = local, pageCount = 3)
        val vm = reader(requested, ReaderViewModel.Deps(deps.api, progress, deps.pageInfo, deps.store, settings, deps.appScope))
        loaded(vm)
        return vm
    }

    @Test
    fun `resuming starts at the later of local and server progress and does not pull the server back`() = main.runTest {
        for ((local, server) in listOf(0 to 2, 1 to 1)) {
            val vm = open(requested = -1, local = local, server = server)
            assertEquals("local $local, server $server", 1, vm.state.value.currentPage)
            vm.onPageChanged(vm.state.value.currentPage)
            awaitProgressPut(vm)
            assertEquals(setOf(2), progressPuts.toSet())
        }
    }

    @Test
    fun `reading from the start opens page 0 whatever was read`() = main.runTest {
        assertEquals(0, open(requested = 0, local = 1, server = 2).state.value.currentPage)
    }

    @Test
    fun `a book finished on another device only opens at its last page`() = main.runTest {
        val vm = open(requested = -1, local = 0, server = 3)
        assertEquals(2, vm.state.value.currentPage)
        vm.onPageChanged(2)
        awaitProgressPut(vm)
        assertEquals(setOf(3), progressPuts.toSet())
    }

    @Test
    fun `a book finished here, or on the server without local history, starts over`() = main.runTest {
        assertEquals(0, open(requested = -1, local = 2, server = 3).state.value.currentPage)
        assertEquals(0, open(requested = -1, local = 2, server = 1).state.value.currentPage)
        assertEquals(0, open(requested = -1, local = null, server = 3).state.value.currentPage)
    }

    // ------------------------------------------------------------------ progress rules (docs/DESIGN.md §5d; numbers = table rows)

    private fun history() = ReadingProgressRepository(FakeReadingProgressDao())

    /** What SyncManager.merge does with the history rows of the other device's file ([remote]). */
    private suspend fun syncInto(local: ReadingProgressRepository, remote: ReadingProgressRepository) {
        suspend fun rows(r: ReadingProgressRepository) = SyncSnapshot(
            progress = r.all().map { SyncedProgress(it.arcid, it.title, it.page, it.pageCount, it.lastReadAt) },
            deletedProgress = r.tombstones(),
        )
        val (_, merged) = SyncMerge.plan(rows(local), rows(remote))
        merged.deletedProgress.forEach { (id, at) -> local.applyTombstone(id, at) }
        merged.progress.forEach { local.putIfNewer(ReadingProgress(it.arcid, it.title, it.page, it.pageCount, it.lastReadAt)) }
    }

    @Test
    fun `rule 8 - the page is saved on this device after the delay and overwrites a later one`() = main.runTest {
        val progress = history()
        val vm = open(requested = 0, local = 2, server = 3, progress = progress)
        vm.onPageChanged(1)
        assertEquals(2, progress.get(ID)!!.page) // not yet: 0.7 s
        withTimeout(10_000) { while (progress.get(ID)!!.page != 1) delay(50) }
        awaitProgressPut(vm)
        assertEquals(setOf(2), progressPuts.toSet()) // the server goes back too
    }

    @Test
    fun `rule 9 - the server gets no progress when the setting is off or it does not track progress`() = main.runTest {
        for ((setting, tracks) in listOf(false to true, true to false)) {
            settings.value = settings.value.copy(syncProgress = setting)
            val progress = history()
            val vm = open(requested = -1, local = null, server = 0, progress = progress, tracks = tracks)
            repeat(10) { vm.setReadingModeOverride(null); delay(50) } // each call saves; the tracking flag has loaded by the end
            vm.onPageChanged(1)
            delay(1_200)
            assertEquals(1, progress.get(ID)!!.page)
            assertEquals("setting $setting, tracks $tracks", emptyList<Int>(), progressPuts.toList())
        }
    }

    @Test
    fun `rule 9 - a server info that failed at first is asked for again`() = main.runTest {
        infoFails = true
        val vm = open(requested = 0, local = null, server = 0)
        vm.setReadingModeOverride(null)
        delay(300)
        assertEquals(emptyList<Int>(), progressPuts.toList())
        infoFails = false
        vm.onPageChanged(1)
        awaitProgressPut(vm)
        assertEquals(setOf(2), progressPuts.toSet())
    }

    @Test
    fun `rule 10 - closing the reader saves the current page without waiting`() = main.runTest {
        val progress = history()
        val vm = open(requested = 0, local = null, server = 0, progress = progress)
        vm.onPageChanged(2)
        ViewModelStore().apply { put("reader", vm) }.clear() // = the screen is gone: onCleared()
        withTimeout(690) { while (progress.get(ID)?.page != 2) delay(10) } // sooner than the 0.7 s delay
    }

    @Test
    fun `rule 10 - a page saved before is not written again when the reader closes later`() = main.runTest {
        val progress = history()
        val vm = open(requested = 0, local = null, server = 0, progress = progress)
        vm.onPageChanged(1)
        awaitProgressPut(vm)
        // Its title was tapped, and from the details the same book was opened and read on in another reader.
        progress.record(ID, "t", 2, 3)
        progressPuts.clear()
        ViewModelStore().apply { put("reader", vm) }.clear()
        delay(500)
        assertEquals(2, progress.get(ID)!!.page)
        assertEquals(emptyList<Int>(), progressPuts.toList())
    }

    private fun close(vm: ReaderViewModel) = ViewModelStore().apply { put("reader", vm) }.clear()

    /** Sooner than the 0.7 s delay, which would save by itself. */
    private suspend fun awaitRow(progress: ReadingProgressRepository, page: Int) =
        withTimeout(600) { while (progress.get(ID)?.page != page) delay(10) }

    /** A reader on page 1 (0-based) with that page saved here and on the server. */
    private suspend fun savedOnPage1(progress: ReadingProgressRepository): ReaderViewModel {
        val vm = open(requested = 0, local = null, server = 0, progress = progress)
        vm.onPageChanged(1)
        awaitProgressPut(vm)
        assertEquals(1, progress.get(ID)!!.page)
        return vm
    }

    @Test
    fun `rule 10 - back on a page saved before, after another page was written and its sending failed`() = main.runTest {
        val progress = history()
        val vm = savedOnPage1(progress)
        putsFail = true
        vm.onPageChanged(2)
        withTimeout(10_000) { while (progress.get(ID)!!.page != 2 || 3 !in progressPuts) delay(10) }
        delay(100)
        vm.onPageChanged(1)
        close(vm)
        awaitRow(progress, 1)
    }

    @Test
    fun `rule 10 - back on a page saved before, while another page is still being sent`() = main.runTest {
        val progress = history()
        val vm = savedOnPage1(progress)
        val latch = CountDownLatch(1)
        heldPut = 3 to latch
        try {
            vm.onPageChanged(2)
            withTimeout(10_000) { while (3 !in progressPuts) delay(10) }
            assertEquals(2, progress.get(ID)!!.page)
            vm.onPageChanged(1)
            close(vm)
            awaitRow(progress, 1)
        } finally {
            latch.countDown()
        }
    }

    @Test
    fun `rule 10 - a slow save that ends after a newer one does not count as the last`() = main.runTest {
        val progress = history()
        val vm = savedOnPage1(progress)
        progressPuts.clear()
        val latch = CountDownLatch(1)
        heldPut = 2 to latch
        try {
            vm.setReadingModeOverride(null) // saves page 1 again, and turning the page does not cancel it
            withTimeout(10_000) { while (2 !in progressPuts) delay(10) }
            vm.onPageChanged(2)
            withTimeout(10_000) { while (3 !in progressPuts) delay(10) }
            delay(100)
            vm.onPageChanged(1)
        } finally {
            latch.countDown()
        }
        delay(100)
        close(vm)
        awaitRow(progress, 1)
    }

    @Test
    fun `rule 10 - a row replaced by a sync yields to a page turned here, not to closing alone`() = main.runTest {
        for (turned in listOf(true, false)) {
            val progress = history()
            val vm = savedOnPage1(progress)
            progress.record(ID, "t", 2, 3) // the sync brought a newer row
            if (turned) {
                vm.onPageChanged(2)
                vm.onPageChanged(1)
            }
            close(vm)
            delay(500)
            assertEquals(if (turned) 1 else 2, progress.get(ID)!!.page)
        }
    }

    @Test
    fun `the closed book is reported after its last page has reached the server`() = main.runTest {
        val closed = java.util.concurrent.CopyOnWriteArrayList<List<Int>>()
        tracksProgress = true
        val reporting = ReaderViewModel.Deps(
            deps.api, history(), deps.pageInfo, deps.store, settings, deps.appScope,
            onClosed = { id -> if (id == ID) closed += progressPuts.toList() },
        )
        val vm = reader(0, reporting)
        loaded(vm)
        vm.onPageChanged(2)
        ViewModelStore().apply { put("reader", vm) }.clear()
        withTimeout(10_000) { while (closed.isEmpty()) delay(20) }
        assertEquals(listOf(listOf(3)), closed.toList())
    }

    @Test
    fun `two devices - what the other one read further opens here through the sync file alone`() = main.runTest {
        val here = history()
        here.record(ID, "t", 0, 3)
        delay(5)
        val there = history()
        there.record(ID, "t", 1, 3)
        syncInto(here, there)
        assertEquals(1, open(requested = -1, local = null, server = 0, progress = here, tracks = false).state.value.currentPage)
    }

    @Test
    fun `two devices - an older row of the other one changes nothing`() = main.runTest {
        val there = history()
        there.record(ID, "t", 0, 3)
        delay(5)
        val here = history()
        here.record(ID, "t", 1, 3)
        syncInto(here, there)
        assertEquals(1, open(requested = -1, local = null, server = 0, progress = here, tracks = false).state.value.currentPage)
    }

    @Test
    fun `two devices - reading again on the other one is followed after a sync but not before (conflict K1)`() = main.runTest {
        val here = history()
        here.record(ID, "t", 2, 3) // finished here
        delay(5)
        val there = history()
        there.record(ID, "t", 1, 3) // reading it again there; the server has page 2
        assertEquals(0, open(requested = -1, local = null, server = 2, progress = here).state.value.currentPage)
        syncInto(here, there)
        assertEquals(1, open(requested = -1, local = null, server = 2, progress = here).state.value.currentPage)
    }

    @Test
    fun `two devices - starting over on the other one loses to the later page here (conflict K2)`() = main.runTest {
        // Here page 2 (older), there started again at page 1: the open rule takes the larger page, not the latest one.
        assertEquals(1, open(requested = -1, local = 1, server = 1).state.value.currentPage)
    }

    @Test
    fun `undoing the completion mark opens the book where it was`() = main.runTest {
        val progress = history()
        progress.record(ID, "t", 1, 3)
        val before = progress.markCompleted(ID, "t", null)!!
        assertEquals(0, open(requested = -1, local = null, server = 2, progress = progress).state.value.currentPage)
        progress.undoCompletion(before)
        assertEquals(1, open(requested = -1, local = null, server = 2, progress = progress).state.value.currentPage)
    }

    @Test
    fun `a deleted history row still resumes at the server progress (conflict K3)`() = main.runTest {
        val progress = history()
        progress.record(ID, "t", 1, 3)
        progress.remove(ID)
        assertEquals(1, open(requested = -1, local = null, server = 2, progress = progress).state.value.currentPage)
    }

    @Test
    fun `the prefetch count follows the network`() = main.runTest {
        settings.value = settings.value.copy(prefetchPages = 2, prefetchPagesMetered = 1)
        for ((metered, expected) in listOf(false to 2, true to 1)) {
            val enqueued = java.util.concurrent.atomic.AtomicInteger()
            val loader = Proxy.newProxyInstance(ImageLoader::class.java.classLoader, arrayOf(ImageLoader::class.java)) { _, method, _ ->
                if (method.name == "enqueue") enqueued.incrementAndGet()
                null
            } as ImageLoader
            val store = PageImageStore(ContextWrapper(null), loader)
            val metering = ReaderViewModel.Deps(deps.api, history(), deps.pageInfo, store, settings, deps.appScope, network = { metered })
            loaded(reader(0, metering))
            withTimeout(10_000) { while (enqueued.get() < expected) delay(20) }
            delay(200)
            assertEquals("metered $metered", expected, enqueued.get())
        }
    }

    private companion object {
        const val ID = "abc123"
    }
}
