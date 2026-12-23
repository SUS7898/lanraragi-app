package com.sus7898.lrrviewer.ui.reader

import android.content.ContextWrapper
import androidx.lifecycle.SavedStateHandle
import coil3.ImageLoader
import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.db.PageInfoDao
import com.sus7898.lrrviewer.data.db.ReadingProgressDao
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
                "/api/info" -> MockResponse().setBody("""{"name":"t","version":"0.9","server_tracks_progress":"${if (tracksProgress) 1 else 0}"}""")
                else -> {
                    val path = request.requestUrl!!.encodedPath
                    if (request.method == "PUT" && path.startsWith("/api/archives/$ID/progress/")) {
                        progressPuts += path.substringAfterLast('/').toInt()
                        MockResponse().setBody("""{"success":1}""")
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

    @Test
    fun `constructing the reader view model does not crash and it follows the thumbnail state`() = main.runTest {
        val vm = main.track(ReaderViewModel(deps, ID, requestedPage = -1))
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
        val vm = main.track(ReaderViewModel(deps, ID, requestedPage = -1))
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
        val vm = main.track(ReaderViewModel(brokenDeps, ID, requestedPage = -1))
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

    @Test
    fun `refreshing stays on the current page and never sends the old one to the server`() = main.runTest {
        tracksProgress = true
        val vm = main.track(ReaderViewModel(deps, ID, requestedPage = 0))
        assertEquals(0, loaded(vm).currentPage)
        vm.onPageChanged(2)
        vm.load()
        assertTrue(vm.state.value.loading)
        assertEquals(2, loaded(vm).currentPage)
        vm.onPageChanged(vm.state.value.currentPage) // what the pager reports once it is shown again
        // Each call saves the current page at once; repeated because the server's "tracks progress" flag loads after the pages.
        withTimeout(10_000) { while (progressPuts.isEmpty()) { vm.setReadingModeOverride(null); delay(50) } }
        delay(1_000) // longer than the 0.7 s write delay: a late write of the old page would be here
        assertEquals(setOf(3), progressPuts.toSet())
    }

    @Test
    fun `a reader recreated after process death continues on the saved page`() = main.runTest {
        val saved = SavedStateHandle()
        val vm = main.track(ReaderViewModel(deps, ID, requestedPage = 0, saved = saved))
        loaded(vm)
        vm.onPageChanged(1)
        val restored = main.track(ReaderViewModel(deps, ID, requestedPage = 0, saved = SavedStateHandle(mapOf("page" to saved.get<Int>("page")))))
        assertEquals(1, loaded(restored).currentPage)
    }

    @Test
    fun `opening with -1 starts at the server page when another device has read further`() = main.runTest {
        serverProgress = 2 // 1-based: the second page
        val dao = FakeReadingProgressDao()
        val progress = ReadingProgressRepository(dao)
        progress.record(ID, "t", page = 0, pageCount = 3)
        val vm = main.track(
            ReaderViewModel(ReaderViewModel.Deps(deps.api, progress, deps.pageInfo, deps.store, settings, deps.appScope), ID, requestedPage = -1),
        )
        assertEquals(1, loaded(vm).currentPage)
    }

    private companion object {
        const val ID = "abc123"
    }
}
