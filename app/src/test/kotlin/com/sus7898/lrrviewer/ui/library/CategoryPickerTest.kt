package com.sus7898.lrrviewer.ui.library

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Category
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** docs/design/2026-12-bundle-b.md B4, "카테고리에 추가…". */
class CategoryPickerTest {

    private lateinit var server: MockWebServer
    private lateinit var settings: MutableStateFlow<AppSettings>
    private lateinit var api: LrrApi
    private lateinit var favorites: FavoritesRepository
    private lateinit var scope: CoroutineScope
    private val requests = CopyOnWriteArrayList<String>()
    private val lines = CopyOnWriteArrayList<String>()
    private val published = CopyOnWriteArrayList<List<Category>>()
    @Volatile private var listCode = 200
    @Volatile private var writeCode = 200
    @Volatile private var heldWrites: CountDownLatch? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                requests += "${request.method} ${url.encodedPath}"
                if (request.method != "GET") heldWrites?.await(10, TimeUnit.SECONDS)
                return when {
                    url.encodedPath == "/api/categories/bookmark_link" -> MockResponse().setBody("""{"category_id":"SET_FAV","success":1}""")
                    request.method != "GET" && writeCode != 200 -> MockResponse().setResponseCode(writeCode).setBody("""{"error":"no"}""")
                    request.method == "PUT" && url.encodedPath == "/api/categories" -> MockResponse().setBody("""{"category_id":"SET_NEW","success":1}""")
                    request.method != "GET" -> MockResponse().setBody("""{"success":1}""")
                    listCode != 200 -> MockResponse().setResponseCode(listCode)
                    else -> MockResponse().setBody(
                        """[{"id":"SET_B","name":"B","search":"","archives":["x","y"]},{"id":"SET_DYN","name":"Dynamic","search":"artist:a","archives":[]},
                           {"id":"SET_FAV","name":"Favs","search":"","archives":["x"]},{"id":"SET_A","name":"A","archives":["y"]}]""",
                    )
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}", apiKey = "key"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
        favorites = FavoritesRepository(api, settings)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun picker() = CategoryPicker(scope, api, favorites, WriteAccess(settings), notify = { lines += it }, onCategoriesChanged = { published += it })

    private suspend fun opened(): CategoryPicker {
        val p = picker()
        p.open("x", "X")
        withTimeout(5_000) { p.state.first { it?.loading == false } }
        return p
    }

    private fun CategoryPicker.members(id: String) = state.value!!.categories.first { it.id == id }.archives

    private suspend fun CategoryPicker.settled() = withTimeout(5_000) { state.first { it!!.busy.isEmpty() && !it.creating } }

    private fun lists() = requests.count { it == "GET /api/categories" }

    @Test
    fun `only static categories are listed, without the bookmark one`() = runBlocking<Unit> {
        val p = opened()
        assertEquals(listOf("SET_A", "SET_B"), p.state.value!!.categories.map { it.id })
        assertTrue("x" in p.members("SET_B"))
        assertEquals("the owner gets the whole list", 4, published.single().size)
    }

    @Test
    fun `a tap adds or removes and nothing is fetched again`() = runBlocking<Unit> {
        val p = opened()
        val before = lists()
        p.toggle("SET_A")
        withTimeout(5_000) { while ("x" !in p.members("SET_A")) delay(10) }
        p.settled()
        p.toggle("SET_B")
        withTimeout(5_000) { while ("x" in p.members("SET_B")) delay(10) }
        p.settled()
        assertTrue("PUT /api/categories/SET_A/x" in requests)
        assertTrue("DELETE /api/categories/SET_B/x" in requests)
        assertEquals(listOf("y"), published.last().first { it.id == "SET_B" }.archives)
        assertEquals(before, lists())
        assertEquals(emptyList<String>(), lines.toList())
    }

    @Test
    fun `a new category is created with the archive in it, an existing name is reused`() = runBlocking<Unit> {
        val p = opened()
        p.create("  Later ")
        withTimeout(5_000) { p.state.first { s -> s!!.categories.any { it.id == "SET_NEW" && "x" in it.archives } } }
        p.settled()
        assertTrue("PUT /api/categories/SET_NEW/x" in requests)
        assertEquals(1, requests.count { it == "PUT /api/categories" })
        p.create("A")
        withTimeout(5_000) { while ("x" !in p.members("SET_A")) delay(10) }
        p.create("  ")
        assertEquals(1, requests.count { it == "PUT /api/categories" })
    }

    @Test
    fun `a failed change leaves the check mark and says so`() = runBlocking<Unit> {
        val p = opened()
        writeCode = 423
        p.toggle("SET_A")
        withTimeout(5_000) { p.state.first { it!!.failure?.startsWith("카테고리 변경 실패") == true } }
        p.settled()
        assertTrue("x" !in p.members("SET_A"))
        assertEquals("shown in the dialog, not behind it", emptyList<String>(), lines.toList())
    }

    @Test
    fun `a failed creation keeps the name, a later success gives it back`() = runBlocking<Unit> {
        val p = opened()
        val done = CopyOnWriteArrayList<String>()
        writeCode = 423
        p.create("Later") { done += "first" }
        withTimeout(5_000) { p.state.first { it!!.failure?.startsWith("카테고리 만들기 실패") == true && !it.creating } }
        assertEquals(emptyList<String>(), done.toList())
        writeCode = 200
        p.create("Later") { done += "second" }
        withTimeout(5_000) { while (done.isEmpty()) delay(10) }
        p.settled()
        assertEquals(listOf("second"), done.toList())
        assertNull(p.state.value!!.failure)
        assertTrue("x" in p.members("SET_NEW"))
    }

    @Test
    fun `a change that fails after the dialog was closed goes to the snackbar`() = runBlocking<Unit> {
        val p = opened()
        val latch = CountDownLatch(1)
        heldWrites = latch
        writeCode = 423
        p.toggle("SET_A")
        withTimeout(5_000) { while ("PUT /api/categories/SET_A/x" !in requests) delay(10) }
        p.close()
        latch.countDown()
        withTimeout(5_000) { while (lines.isEmpty()) delay(10) }
        assertTrue(lines.single(), lines.single().startsWith("카테고리 변경 실패"))
        assertNull(p.state.value)
    }

    @Test
    fun `without write access nothing is sent`() = runBlocking<Unit> {
        settings.value = settings.value.copy(apiKey = "")
        val p = opened()
        p.toggle("SET_A")
        p.create("Later")
        assertEquals(WriteAccess.NEEDS_KEY, p.state.value!!.failure)
        delay(100)
        assertTrue(requests.none { !it.startsWith("GET") })
    }

    @Test
    fun `a list that failed can be read again`() = runBlocking<Unit> {
        listCode = 500
        val p = opened()
        assertTrue(p.state.value!!.error != null)
        assertTrue(published.isEmpty())
        listCode = 200
        p.retry()
        withTimeout(5_000) { p.state.first { it?.loading == false } }
        assertNull(p.state.value!!.error)
        assertEquals(2, p.state.value!!.categories.size)
        p.close()
        assertNull(p.state.value)
    }
}
