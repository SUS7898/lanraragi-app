package com.sus7898.lrrviewer.ui.detail

import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import coil3.ImageLoader
import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.db.PageInfoDao
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.CopyOnWriteArrayList

/** Really constructs the ViewModel (TROUBLESHOOTING §I-1); docs/design/2026-12-bundle-b.md B4. */
class ArchiveDetailViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var server: MockWebServer
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var api: LrrApi
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var writeCode = 200
    private val closed = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                requests += "${request.method} $path"
                if (request.method != "GET") return MockResponse().setResponseCode(writeCode).setBody("""{"success":1}""")
                return when (path) {
                    "/api/archives/x/metadata" ->
                        MockResponse().setBody("""{"arcid":"x","title":"X","pagecount":20,"isnew":"true","tags":"artist:a, rating:2"}""")
                    "/api/tankoubons/TANK_1/full" ->
                        MockResponse().setBody("""{"result":{"id":"TANK_1","name":"T","archives":["x"],"full_data":[{"arcid":"x","title":"X","isnew":"true"}]}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}", apiKey = "key"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private inline fun <reified T : Any> fake(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, _, _ -> null } as T

    private suspend fun open(id: String = "x"): ArchiveDetailViewModel {
        val store = PageImageStore(ContextWrapper(null), fake<ImageLoader>())
        val vm = main.track(
            ArchiveDetailViewModel(
                api, ReadingProgressRepository(FakeReadingProgressDao()), FavoritesRepository(api, settings),
                PageInfoRepository(fake<PageInfoDao>(), store), settings, id, onClosed = { closed += it },
            ),
        )
        withTimeout(10_000) { vm.state.first { !it.loading } }
        return vm
    }

    private suspend fun idle(vm: ArchiveDetailViewModel) = withTimeout(10_000) { vm.state.first { !it.busy } }

    private fun reads() = requests.count { it == "GET /api/archives/x/metadata" }

    @Test
    fun `the NEW mark and the rating change in place, without loading the screen again`() = main.runTest {
        val vm = open()
        assertTrue(vm.state.value.archive!!.isnew)
        val before = reads()
        vm.toggleNew()
        assertTrue(!vm.state.value.loading)
        withTimeout(10_000) { vm.state.first { it.archive?.isnew == false } }
        assertTrue("DELETE /api/archives/x/isnew" in requests)
        idle(vm)
        vm.setRating(5)
        assertTrue(!vm.state.value.loading)
        withTimeout(10_000) { vm.state.first { it.archive?.rating == 5 } }
        assertEquals("artist:a, rating:5", idle(vm).archive!!.tags)
        assertEquals("only the read that setRating() itself needs", before + 1, reads())
        assertNull(vm.state.value.message)
    }

    @Test
    fun `a failed change keeps the old value and says so`() = main.runTest {
        val vm = open()
        writeCode = 500
        vm.toggleNew()
        val message = withTimeout(10_000) { vm.state.first { it.message != null }.message!! }
        assertTrue(message, message.startsWith("신규 표시 변경 실패"))
        assertTrue(idle(vm).archive!!.isnew)
        vm.consumeMessage("another line")
        assertEquals(message, vm.state.value.message)
        vm.consumeMessage(message)
        assertNull(vm.state.value.message)
    }

    @Test
    fun `without write access nothing is sent`() = main.runTest {
        settings.value = settings.value.copy(apiKey = "")
        val vm = open()
        assertTrue(!vm.state.value.canEdit)
        vm.toggleNew()
        assertEquals(WriteAccess.NEEDS_KEY, vm.state.value.message)
        vm.setRating(3)
        vm.toggleFavorite()
        delay(200)
        assertTrue(requests.toString(), requests.none { !it.startsWith("GET") })
    }

    @Test
    fun `a book of a tankoubon has the quick sheet and changes in place`() = main.runTest {
        val vm = open("TANK_1")
        val book = vm.state.value.tankArchives.single()
        vm.quick.open(book.arcid, known = book)
        vm.quick.rate(2)
        withTimeout(10_000) { vm.state.first { it.tankArchives.single().rating == 2 } }
        assertTrue(!vm.state.value.loading)
        assertTrue("x" in closed) // the library reads its card again
    }

    @Test
    fun `closing reports the archive`() = main.runTest {
        val vm = open()
        ViewModelStore().apply { put("detail", vm) }.clear()
        assertEquals(listOf("x"), closed.toList())
    }
}
