package com.sus7898.lrrviewer.ui.library

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.api.SearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    private lateinit var server: MockWebServer
    private lateinit var api: LrrApi
    private lateinit var settings: MutableStateFlow<AppSettings>
    private val searchStarts = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val searchFilters = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when {
                    url.encodedPath == "/api/search" -> {
                        val start = url.queryParameter("start") ?: "0"
                        val filter = url.queryParameter("filter").orEmpty()
                        val category = url.queryParameter("category").orEmpty()
                        searchStarts += start
                        searchFilters += filter
                        if (filter == "big") {
                            // 600 results, 300 per page.
                            val from = start.toInt()
                            val rows = (from until minOf(from + 300, 600)).joinToString(",") { """{"arcid":"b$it"}""" }
                            return MockResponse().setBody("""{"data":[$rows],"recordsFiltered":600,"recordsTotal":600}""")
                        }
                        if (filter.isNotEmpty() || category.isNotEmpty()) {
                            // Another result set: one row named after the filter / category.
                            val id = "r-" + filter.ifEmpty { category }
                            val response = MockResponse().setBody("""{"data":[{"arcid":"$id"}],"recordsFiltered":1,"recordsTotal":5}""")
                            if (filter == "slow") response.setBodyDelay(600, java.util.concurrent.TimeUnit.MILLISECONDS)
                            return response
                        }
                        // Page 1: 3 raw rows, one malformed (no arcid) -> 2 decoded + 1 skipped. Page 2: 2 rows.
                        val data = if (start == "0") """[{"arcid":"a"},{"title":"broken"},{"arcid":"b"}]""" else """[{"arcid":"c"},{"arcid":"d"}]"""
                        MockResponse().setBody("""{"data":$data,"recordsFiltered":5,"recordsTotal":5}""")
                    }
                    url.encodedPath == "/api/categories/bookmark_link" -> MockResponse().setBody("""{"category_id":"","success":1}""")
                    url.encodedPath == "/api/categories" -> MockResponse().setBody("[]")
                    url.encodedPath == "/api/info" -> MockResponse().setBody("""{"name":"t","version":"0.9"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
    }

    private fun newVm() =
        LibraryViewModel(api, settings, FavoritesRepository(api, settings), ReadingProgressRepository(FakeReadingProgressDao()))

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun `loadMore advances the server offset by raw rows, not by decoded items`() = runBlocking {
        val vm = newVm()
        withTimeout(10_000) { vm.state.first { !it.loading && it.items.size == 2 } }
        assertEquals(1, vm.state.value.skipped)

        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.items.size == 4 } }

        assertEquals(listOf("0", "3"), searchStarts)
        assertEquals(listOf("a", "b", "c", "d"), vm.state.value.items.map { it.arcid })
        assertTrue(vm.state.value.endReached)
    }

    @Test
    fun `clearAll resets search text and every filter`() = runBlocking {
        val vm = newVm()
        withTimeout(10_000) { vm.state.first { !it.loading } }
        vm.onSearchTextChange("artist:foo")
        vm.setQuery(vm.state.value.query.copy(newOnly = true, minRating = 3))
        assertTrue(vm.state.value.hasActiveFilters)
        vm.clearAll()
        assertTrue(!vm.state.value.hasActiveFilters)
        assertEquals("", vm.state.value.searchText)
    }

    // ------------------------------------------------------------------ view stack (docs/design/2026-12-library-back-stack.md)

    private suspend fun loaded(vm: LibraryViewModel, first: String) =
        withTimeout(10_000) { vm.state.first { !it.loading && !it.refreshing && it.items.firstOrNull()?.arcid == first } }

    @Test
    fun `search then Back restores query, items, counts and scroll without a request`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.items.size == 4 } }
        vm.snapshotScroll(3, 42)

        vm.onSearchTextChange("artist:foo")
        vm.submitSearch()
        loaded(vm, "r-artist:foo")
        assertTrue(vm.state.value.canGoBack)
        val requests = searchStarts.size

        assertTrue(vm.goBack())
        val s = vm.state.value
        assertEquals("", s.query.filter)
        assertEquals("", s.searchText)
        assertEquals(listOf("a", "b", "c", "d"), s.items.map { it.arcid })
        assertEquals(5, s.filtered)
        assertEquals(1, s.skipped)
        assertTrue(s.endReached)
        assertEquals(3 to 42, s.pendingScroll)
        assertTrue(!s.canGoBack)
        assertEquals(requests, searchStarts.size) // nothing fetched again
        vm.scrollRestored()
        assertEquals(null, vm.state.value.pendingScroll)
    }

    @Test
    fun `submitting the same search again does not push`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        vm.submitSearch()
        loaded(vm, "r-x")
        assertEquals(1, vm.backStackSize)
    }

    @Test
    fun `changing the sort order does not push`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.setQuery(vm.state.value.query.copy(sortBy = "title"))
        vm.setQuery(vm.state.value.query.copy(order = "asc"))
        vm.setMinRating(3)
        assertEquals(0, vm.backStackSize)
        assertTrue(!vm.state.value.canGoBack)
    }

    @Test
    fun `stack keeps at most ten views, dropping the oldest`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        for (i in 1..12) {
            vm.onSearchTextChange("q$i")
            vm.submitSearch()
            loaded(vm, "r-q$i")
        }
        assertEquals(LibraryViewModel.MAX_BACK_STACK, vm.backStackSize)
        // Newest saved view is q11; the oldest left is q2 (the plain library and q1 were dropped).
        assertTrue(vm.goBack())
        assertEquals("q11", vm.state.value.query.filter)
        repeat(9) { assertTrue(vm.goBack()) }
        assertEquals("q2", vm.state.value.query.filter)
        assertTrue(!vm.goBack())
    }

    @Test
    fun `goBack with an empty stack returns false`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        assertTrue(!vm.goBack())
        assertTrue(!vm.state.value.canGoBack)
    }

    @Test
    fun `tag search request pushes and Back returns to the library`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.applyRequest(LibraryRequest.Search("artist:bar"))
        loaded(vm, "r-artist:bar")
        assertEquals("artist:bar", vm.state.value.searchText)
        assertTrue(vm.goBack())
        assertEquals("", vm.state.value.searchText)
        assertEquals("a", vm.state.value.items.first().arcid)
    }

    @Test
    fun `category change pushes, clearing the search box does not`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.setQuery(vm.state.value.query.copy(category = "SET_1"))
        loaded(vm, "r-SET_1")
        assertEquals(1, vm.backStackSize)
        vm.onSearchTextChange("y")
        vm.submitSearch()
        loaded(vm, "r-y")
        vm.clearSearch()
        loaded(vm, "r-SET_1")
        assertEquals(2, vm.backStackSize)
    }

    @Test
    fun `isNavigational table`() {
        val q = SearchQuery()
        val cases = listOf(
            q.copy(filter = "x") to true,
            q.copy(category = "SET_1") to true,
            q.copy(sortBy = "title") to false,
            q.copy(order = "asc") to false,
            q.copy(minRating = 4) to false,
            q.copy(newOnly = true) to false,
            q.copy(untaggedOnly = true) to false,
            q.copy(hideCompleted = true) to false,
            q.copy(groupTanks = false) to false,
            q to false,
        )
        cases.forEach { (new, expected) -> assertEquals(new.toString(), expected, LibraryViewModel.isNavigational(q, new)) }
    }

    @Test
    fun `new-only request resets the search, keeps the sort, and Back returns to the search`() = runBlocking {
        val vm = newVm()
        loaded(vm, "a")
        vm.setQuery(vm.state.value.query.copy(sortBy = "title"))
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        vm.applyRequest(LibraryRequest.NewOnly)
        loaded(vm, "a")
        val q = vm.state.value.query
        assertTrue(q.newOnly)
        assertEquals("", q.filter)
        assertEquals("title", q.sortBy)
        assertEquals("", vm.state.value.searchText)
        assertEquals(2, vm.backStackSize)
        assertTrue(vm.goBack())
        assertEquals("x", vm.state.value.query.filter)
        assertTrue(!vm.state.value.query.newOnly)
    }

    // ------------------------------------------------------------------ review fixes

    @Test
    fun `a late page of the left view does not overwrite the restored one`() = runBlocking<Unit> {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("slow")
        vm.submitSearch() // response takes 600 ms
        assertTrue(vm.goBack())
        assertEquals("a", vm.state.value.items.first().arcid)
        kotlinx.coroutines.delay(1_000)
        assertEquals("", vm.state.value.query.filter)
        assertEquals("a", vm.state.value.items.first().arcid)
        assertTrue(!vm.state.value.loading && !vm.state.value.refreshing)
    }

    @Test
    fun `restoring a view left while loading refreshes it`() = runBlocking<Unit> {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("slow")
        vm.submitSearch() // still loading when the next search leaves it
        vm.onSearchTextChange("y")
        vm.submitSearch()
        loaded(vm, "r-y")
        assertTrue(vm.goBack())
        assertEquals("slow", vm.state.value.query.filter)
        loaded(vm, "r-slow") // fetched again: the saved items did not belong to that query yet
    }

    @Test
    fun `changing server or key clears the view stack`() = runBlocking<Unit> {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        assertTrue(vm.state.value.canGoBack)
        settings.value = settings.value.copy(apiKey = "another")
        withTimeout(10_000) { vm.state.first { !it.canGoBack } }
        assertEquals(0, vm.backStackSize)
        assertTrue(!vm.goBack())
    }

    @Test
    fun `a saved view keeps items up to scroll + 200 and pages the rest in again`() = runBlocking<Unit> {
        val vm = newVm()
        vm.onSearchTextChange("big")
        vm.submitSearch()
        loaded(vm, "b0")
        assertEquals(300, vm.state.value.items.size)
        vm.snapshotScroll(10, 0)
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        assertTrue(vm.goBack())
        val s = vm.state.value
        assertEquals(10 + LibraryViewModel.KEEP_AFTER_SCROLL, s.items.size)
        assertTrue(!s.endReached)
        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.items.size == 510 } }
        assertTrue("210" in searchStarts)
        assertEquals(510, vm.state.value.items.map { it.arcid }.distinct().size)
    }
}
