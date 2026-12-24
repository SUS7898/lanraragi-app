package com.sus7898.lrrviewer.ui.library

import androidx.lifecycle.SavedStateHandle
import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.copyForRestore
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.api.SearchQuery
import com.sus7898.lrrviewer.routeArgumentNames
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

class LibraryViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var server: MockWebServer
    private lateinit var api: LrrApi
    private lateinit var settings: MutableStateFlow<AppSettings>
    private val searchStarts = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** Full query strings of the searches. */
    private val searchUrls = java.util.Collections.synchronizedList(mutableListOf<okhttp3.HttpUrl>())
    private val metadataRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var hasPassword = 1
    private val randomUrls = java.util.concurrent.CopyOnWriteArrayList<okhttp3.HttpUrl>()
    @Volatile private var randomRows = ""
    private val savedSorts = mutableListOf<Pair<String, String>>()
    /** Status of the second page (`start` > 0) and of the category list. */
    @Volatile private var moreCode = 200
    @Volatile private var categoriesCode = 200
    @Volatile private var categoriesBody = "[]"
    private val categoryRequests = java.util.concurrent.atomic.AtomicInteger()
    private val searchFilters = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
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
                        searchUrls += url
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
                        if (start != "0" && moreCode != 200) return MockResponse().setResponseCode(moreCode)
                        // Page 1: 3 raw rows, one malformed (no arcid) -> 2 decoded + 1 skipped. Page 2: 2 rows.
                        val data = if (start == "0") """[{"arcid":"a"},{"title":"broken"},{"arcid":"b"}]""" else """[{"arcid":"c"},{"arcid":"d"}]"""
                        MockResponse().setBody("""{"data":$data,"recordsFiltered":5,"recordsTotal":5}""")
                    }
                    url.encodedPath == "/api/search/random" -> {
                        randomUrls += url
                        MockResponse().setBody("""{"data":[$randomRows],"recordsTotal":1}""")
                    }
                    url.encodedPath == "/api/categories/bookmark_link" -> MockResponse().setBody("""{"category_id":"","success":1}""")
                    url.encodedPath == "/api/categories" -> {
                        categoryRequests.incrementAndGet()
                        if (categoriesCode != 200) MockResponse().setResponseCode(categoriesCode) else MockResponse().setBody(categoriesBody)
                    }
                    url.encodedPath == "/api/info" -> MockResponse().setBody("""{"name":"t","version":"0.9","has_password":"$hasPassword"}""")
                    url.encodedPath.endsWith("/metadata") -> {
                        val id = url.pathSegments[2]
                        metadataRequests += id
                        MockResponse().setBody("""{"arcid":"$id","title":"fresh $id","isnew":"false","progress":7,"pagecount":9,"tags":"rating:4"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        settings = MutableStateFlow(AppSettings(serverUrl = "http://localhost:${server.port}"))
        api = LrrApi(OkHttpClient.Builder().addInterceptor(LrrAuthInterceptor(settings)).build(), settings)
    }

    private fun newVm(saved: SavedStateHandle = SavedStateHandle(), access: WriteAccess = WriteAccess(settings)) = main.track(
        LibraryViewModel(
            api = api,
            settings = settings,
            favorites = FavoritesRepository(api, settings),
            progress = ReadingProgressRepository(FakeReadingProgressDao()),
            saveSort = { sortBy, order -> savedSorts += sortBy to order },
            saved = saved,
            access = access,
        ),
    )

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `loadMore advances the server offset by raw rows, not by decoded items`() = main.runTest {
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
    fun `clearAll resets search text and every filter but keeps the sort`() = main.runTest {
        val vm = newVm()
        withTimeout(10_000) { vm.state.first { !it.loading } }
        vm.onSearchTextChange("artist:foo")
        vm.setQuery(vm.state.value.query.copy(newOnly = true, minRating = 3, sortBy = "title", order = "asc"))
        assertTrue(vm.state.value.hasActiveFilters)
        vm.clearAll()
        assertTrue(!vm.state.value.hasActiveFilters)
        assertEquals("", vm.state.value.searchText)
        assertEquals(SearchQuery(sortBy = "title", order = "asc"), vm.state.value.query)
    }

    // ------------------------------------------------------------------ view stack (docs/design/2026-12-library-back-stack.md)

    private suspend fun loaded(vm: LibraryViewModel, first: String) =
        withTimeout(10_000) { vm.state.first { !it.loading && !it.refreshing && it.items.firstOrNull()?.arcid == first } }

    @Test
    fun `search then Back restores query, items, counts and scroll without a request`() = main.runTest {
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
    fun `submitting the same search again does not push`() = main.runTest {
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
    fun `sort and rating changes push, and Back undoes them one by one`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.setQuery(vm.state.value.query.copy(sortBy = "title"))
        vm.setQuery(vm.state.value.query.copy(order = "asc"))
        vm.setMinRating(3)
        assertEquals(3, vm.backStackSize)
        vm.back()
        assertEquals(SearchQuery(sortBy = "title", order = "asc"), vm.state.value.query)
        vm.back()
        vm.back()
        assertEquals(SearchQuery(), vm.state.value.query)
        assertTrue(!vm.state.value.canGoBack)
        // The sort shown last is the one kept for the next start.
        assertEquals("date_added" to "desc", savedSorts.last())
        assertEquals("title" to "desc", savedSorts.first())
    }

    @Test
    fun `stack keeps at most ten views, dropping the oldest`() = main.runTest {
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
    fun `goBack with an empty stack returns false`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        assertTrue(!vm.goBack())
        assertTrue(!vm.state.value.canGoBack)
    }

    @Test
    fun `tag search request pushes and Back returns to the library`() = main.runTest {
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
    fun `clearing the search box returns to the view before the search`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.setQuery(vm.state.value.query.copy(category = "SET_1"))
        loaded(vm, "r-SET_1")
        assertEquals(1, vm.backStackSize)
        vm.onSearchTextChange("y")
        vm.submitSearch()
        loaded(vm, "r-y")
        val requests = searchStarts.size
        vm.clearSearch()
        assertEquals("r-SET_1", vm.state.value.items.first().arcid)
        assertEquals(1, vm.backStackSize)
        assertEquals(requests, searchStarts.size)
    }

    @Test
    fun `isNavigational table`() {
        val q = SearchQuery()
        val cases = listOf(
            q.copy(filter = "x") to true,
            q.copy(category = "SET_1") to true,
            q.copy(sortBy = "title") to true,
            q.copy(order = "asc") to true,
            q.copy(minRating = 4) to true,
            q.copy(newOnly = true) to true,
            q.copy(untaggedOnly = true) to true,
            q.copy(hideCompleted = true) to true,
            q.copy(groupTanks = false) to false,
            q to false,
        )
        cases.forEach { (new, expected) -> assertEquals(new.toString(), expected, LibraryViewModel.isNavigational(q, new)) }
    }

    @Test
    fun `new-only request resets the search, keeps the sort, and Back returns to the search`() = main.runTest {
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
        assertEquals(3, vm.backStackSize) // plain, sorted, search
        assertTrue(vm.goBack())
        assertEquals("x", vm.state.value.query.filter)
        assertTrue(!vm.state.value.query.newOnly)
    }

    // ------------------------------------------------------------------ review fixes

    @Test
    fun `a late page of the left view does not overwrite the restored one`() = main.runTest {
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
    fun `restoring a view left while loading refreshes it`() = main.runTest {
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
    fun `changing server or key clears the view stack`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        assertTrue(vm.state.value.canGoBack)
        settings.value = settings.value.copy(apiKey = "another")
        withTimeout(10_000) { vm.state.first { !it.canGoBack } }
        // The old server's search is gone too, and the new list starts at the top.
        assertEquals("", vm.state.value.query.filter)
        assertEquals("", vm.state.value.searchText)
        assertEquals(-1 to 0, vm.state.value.pendingScroll)
        assertEquals(0, vm.backStackSize)
        assertTrue(!vm.goBack())
    }

    @Test
    fun `a saved view keeps items up to scroll + 200 and pages the rest in again`() = main.runTest {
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

    // ------------------------------------------------------------------ bundle A2 (docs/design/2026-12-bundle-a.md)

    @Test
    fun `turning a chip on and off again restores the first view without a request`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.items.size == 4 } }
        vm.snapshotScroll(3, 7)
        val q = vm.state.value.query
        vm.setQuery(q.copy(hideCompleted = true))
        loaded(vm, "a")
        assertEquals(1, vm.backStackSize)
        val requests = searchStarts.size
        vm.setQuery(q)
        val s = vm.state.value
        assertEquals(listOf("a", "b", "c", "d"), s.items.map { it.arcid })
        assertEquals(3 to 7, s.pendingScroll)
        assertEquals(0, vm.backStackSize)
        assertEquals(requests, searchStarts.size)
    }

    @Test
    fun `category back to all restores the library view`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.snapshotScroll(1, 5)
        vm.setQuery(vm.state.value.query.copy(category = "SET_1"))
        loaded(vm, "r-SET_1")
        val requests = searchStarts.size
        vm.setQuery(vm.state.value.query.copy(category = ""))
        assertEquals("a", vm.state.value.items.first().arcid)
        assertEquals(1 to 5, vm.state.value.pendingScroll)
        assertTrue(!vm.state.value.canGoBack)
        assertEquals(requests, searchStarts.size)
    }

    @Test
    fun `Back drops half-typed text first, without a request or a pop`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange("x")
        vm.submitSearch()
        loaded(vm, "r-x")
        val requests = searchStarts.size
        vm.onSearchTextChange("x and mor")
        assertTrue(vm.state.value.hasDraftText)
        vm.back()
        assertEquals("x", vm.state.value.searchText)
        assertEquals("x", vm.state.value.query.filter)
        assertEquals(1, vm.backStackSize)
        assertEquals(requests, searchStarts.size)
        vm.back()
        assertEquals("a", vm.state.value.items.first().arcid)
        assertEquals("", vm.state.value.searchText)
    }

    @Test
    fun `clearing text that was never submitted does not reload`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        val requests = searchStarts.size
        vm.onSearchTextChange("half")
        assertTrue(!vm.state.value.hasActiveFilters)
        vm.clearSearch()
        assertEquals("", vm.state.value.searchText)
        assertTrue(!vm.state.value.loading && !vm.state.value.refreshing)
        assertEquals(requests, searchStarts.size)
    }

    @Test
    fun `a submitted search leaves no draft even when it was trimmed`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.onSearchTextChange(" x , ")
        vm.submitSearch()
        assertEquals("x", vm.state.value.searchText)
        assertTrue(!vm.state.value.hasDraftText)
    }

    @Test
    fun `a new view scrolls to the top again when its first page arrives`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.snapshotScroll(30, 0)
        vm.setQuery(vm.state.value.query.copy(sortBy = "title"))
        assertEquals(-1 to 0, vm.state.value.pendingScroll)
        vm.scrollRestored() // the screen scrolled the old list, whose keys the grid may follow
        val token = vm.state.value.restoreToken
        withTimeout(10_000) { vm.state.first { it.restoreToken > token } }
        assertEquals(-1 to 0, vm.state.value.pendingScroll)
        vm.scrollRestored()
        // An ordinary refresh leaves the position alone.
        vm.refresh()
        withTimeout(10_000) { vm.state.first { !it.refreshing } }
        assertNull(vm.state.value.pendingScroll)
    }

    private suspend fun reopened(vm: LibraryViewModel) = withTimeoutOrNull(200) { vm.reopenArchive.first() }

    @Test
    fun `Back from a tag tapped in the detail screen reopens that archive once`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.applyRequest(LibraryRequest.Search("artist:bar", originArchiveId = "a"))
        loaded(vm, "r-artist:bar")
        // The same tag from the detail of one of its results: same list, but Back still leads to that detail.
        vm.applyRequest(LibraryRequest.Search("artist:bar", originArchiveId = "r-artist:bar"))
        loaded(vm, "r-artist:bar")
        vm.back()
        assertEquals("r-artist:bar", reopened(vm))
        assertEquals("artist:bar", vm.state.value.query.filter)
        vm.back()
        assertEquals("a", reopened(vm))
        assertEquals("a", vm.state.value.items.first().arcid)
        assertNull(reopened(vm))
    }

    @Test
    fun `clearing a tag search with the X does not reopen the detail`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.applyRequest(LibraryRequest.Search("artist:bar", originArchiveId = "a"))
        loaded(vm, "r-artist:bar")
        vm.clearSearch()
        assertEquals("a", vm.state.value.items.first().arcid)
        assertNull(reopened(vm))
    }

    @Test
    fun `a tag search from another screen resets the filters and keeps the sort`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        val filtered = SearchQuery(
            category = "SET_1", sortBy = "title", order = "asc", newOnly = true, untaggedOnly = true, hideCompleted = true, minRating = 4,
        )
        vm.setQuery(filtered)
        vm.applyRequest(LibraryRequest.Search("artist:bar", originArchiveId = "a"))
        assertEquals(SearchQuery(filter = "artist:bar", sortBy = "title", order = "asc"), vm.state.value.query)
        vm.back()
        assertEquals(filtered, vm.state.value.query)
    }

    @Test
    fun `the saved sort is used at start and a sort change is saved`() = main.runTest {
        settings.value = settings.value.copy(librarySortBy = "title", libraryOrder = "asc")
        val vm = newVm()
        loaded(vm, "a")
        assertEquals("title", searchUrls.first().queryParameter("sortby"))
        assertEquals("asc", searchUrls.first().queryParameter("order"))
        assertTrue(savedSorts.isEmpty())
        vm.setQuery(vm.state.value.query.copy(sortBy = "lastread"))
        assertEquals(listOf("lastread" to "asc"), savedSorts.toList())
    }

    @Test
    fun `query and search text survive a process restart, the view stack does not`() = main.runTest {
        val saved = SavedStateHandle()
        val vm = newVm(saved)
        loaded(vm, "a")
        val query = SearchQuery(filter = "x", category = "SET_1", sortBy = "title", order = "asc", hideCompleted = true, minRating = 2)
        vm.setQuery(query)
        vm.onSearchTextChange("x half")
        assertEquals(emptySet<String>(), saved.keys() intersect routeArgumentNames) // navigation owns those (K-12)

        val restored = newVm(saved.copyForRestore())
        assertEquals(query, restored.state.value.query)
        assertEquals("x half", restored.state.value.searchText)
        assertTrue(!restored.state.value.canGoBack)
        restored.back() // the half-typed text
        restored.back() // no saved view: the filters
        assertEquals(SearchQuery(sortBy = "title", order = "asc"), restored.state.value.query)
    }

    // ------------------------------------------------------------------ bad network (docs/design/2026-12-bundle-b.md B1)

    @Test
    fun `a failed next page is not asked for again until the user retries`() = main.runTest {
        moreCode = 500
        val vm = newVm()
        loaded(vm, "a")
        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.loadMoreError != null } }
        assertTrue(!vm.state.value.loadingMore)
        assertNull(vm.state.value.error)
        val requests = searchStarts.size
        repeat(5) { vm.loadMore() } // what the grid does as its rows change
        assertTrue(!vm.state.value.loadingMore)
        assertEquals(requests, searchStarts.size)

        moreCode = 200
        vm.retryLoadMore()
        assertNull(vm.state.value.loadMoreError)
        withTimeout(10_000) { vm.state.first { it.items.size == 4 } }
        assertEquals(requests + 1, searchStarts.size)
    }

    @Test
    fun `a refresh or another view lifts the stop after a failed next page`() = main.runTest {
        moreCode = 500
        val vm = newVm()
        for (leave in listOf<() -> Unit>({ vm.refreshAll() }, { vm.setQuery(vm.state.value.query.copy(sortBy = "title")) }, { vm.goBack() })) {
            loaded(vm, "a")
            vm.loadMore()
            withTimeout(10_000) { vm.state.first { it.loadMoreError != null } }
            leave()
            assertNull(vm.state.value.loadMoreError)
        }
    }

    @Test
    fun `categories that failed at start come with the next refresh`() = main.runTest {
        categoriesCode = 500
        val vm = newVm()
        loaded(vm, "a")
        withTimeout(10_000) { while (categoryRequests.get() < 1) delay(10) }
        delay(200) // the failure has arrived
        categoriesCode = 200
        categoriesBody = """[{"id":"SET_1","name":"A"}]"""
        vm.refresh() // any refresh: nothing was loaded yet
        withTimeout(10_000) { vm.state.first { it.categories.size == 1 } }

        val requests = categoryRequests.get()
        vm.refresh() // loaded now: only a refresh by the user reads them again
        withTimeout(10_000) { vm.state.first { !it.refreshing } }
        delay(200)
        assertEquals(requests, categoryRequests.get())
        categoriesBody = """[{"id":"SET_1","name":"A"},{"id":"SET_2","name":"B"}]"""
        vm.refreshAll()
        withTimeout(10_000) { vm.state.first { it.categories.size == 2 } }
    }

    // ------------------------------------------------------------------ single cards (docs/design/2026-12-bundle-b.md B4)

    @Test
    fun `a closed book replaces its card in place, in the saved views too, without another search`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.loadMore()
        withTimeout(10_000) { vm.state.first { it.items.size == 4 } }
        vm.setQuery(vm.state.value.query.copy(hideCompleted = true)) // the same rows again in another view
        withTimeout(10_000) { vm.state.first { !it.refreshing && !it.loading } }
        val searches = searchStarts.size
        val token = vm.state.value.restoreToken

        vm.refreshArchives(setOf("b", "TANK_1", "elsewhere"))
        withTimeout(10_000) { vm.state.first { s -> s.items.any { it.title == "fresh b" } } }
        val s = vm.state.value
        assertEquals(listOf("a", "b"), s.items.map { it.arcid })
        val card = s.items[1]
        assertEquals(7, card.progress)
        assertEquals(4, card.rating)
        assertEquals("", s.items[0].title)
        assertEquals(token, s.restoreToken) // no scrolling

        vm.back()
        assertEquals(listOf("a", "b", "c", "d"), vm.state.value.items.map { it.arcid })
        assertEquals("fresh b", vm.state.value.items[1].title)
        assertEquals(searches, searchStarts.size)
        assertEquals(listOf("b"), metadataRequests.toList())
    }

    private suspend fun random(vm: LibraryViewModel): String? {
        var picked: String? = null
        vm.random { picked = it }
        withTimeout(10_000) { while (picked == null && vm.state.value.message == null) delay(10) }
        return picked
    }

    @Test
    fun `random follows every filter of the view`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        randomRows = """{"arcid":"r1"}"""
        assertEquals("r1", random(vm))
        assertEquals("false", randomUrls.last().queryParameter("hidecompleted"))

        vm.setQuery(vm.state.value.query.copy(hideCompleted = true, newOnly = true))
        // An old server that ignores the parameter: the finished one is not taken.
        randomRows = """{"arcid":"done","progress":90,"pagecount":100},{"arcid":"r2","progress":10,"pagecount":100}"""
        assertEquals("r2", random(vm))
        assertEquals("true", randomUrls.last().queryParameter("hidecompleted"))
        assertEquals("true", randomUrls.last().queryParameter("newonly"))
        randomRows = """{"arcid":"done","progress":90,"pagecount":100}"""
        assertNull(random(vm))
        vm.consumeMessage(vm.state.value.message!!)
        randomRows = ""
        assertNull(random(vm))
        assertEquals("조건에 맞는 작품이 없습니다.", vm.state.value.message)
    }

    @Test
    fun `random with a rating filter picks from the complete list of the view`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.setMinRating(3) // nothing in the mock library is rated
        withTimeout(10_000) { vm.state.first { !it.loading && !it.refreshing && it.items.isEmpty() } }
        assertNull(random(vm))
        assertEquals("조건에 맞는 작품이 없습니다.", vm.state.value.message)
        assertEquals(0, randomUrls.size)
    }

    @Test
    fun `the server info read at start decides about writing for everyone`() = main.runTest {
        hasPassword = 0
        val access = WriteAccess(settings)
        assertTrue(!access.allowed)
        val vm = newVm(access = access)
        withTimeout(10_000) { access.changes.first { it } }
        assertTrue(vm.quick.canEdit)
    }

    // ------------------------------------------------------------------ server scan (docs/design/2026-12-bundle-a.md A4)

    @Test
    fun `new archives of a scan refresh the plain library at the top only`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        val requests = searchStarts.size
        suspend fun refreshes(): Int {
            withTimeout(10_000) { vm.state.first { !it.loading && !it.refreshing } }
            return searchStarts.size - requests
        }
        vm.onScanCount(10, before = 10, atTop = true)
        assertEquals("nothing new", 0, refreshes())
        vm.onScanCount(12, before = 10, atTop = true)
        assertEquals("two more at the top", 1, refreshes())
        vm.onScanCount(12, before = 10, atTop = true)
        assertEquals("the same count again", 1, refreshes())
        vm.onScanCount(13, before = 10, atTop = false)
        assertEquals("scrolled down", 1, refreshes())
        vm.setQuery(vm.state.value.query.copy(category = "SET_1"))
        assertEquals("the category itself", 2, refreshes())
        vm.onScanCount(14, before = 10, atTop = true)
        assertEquals("filtered", 2, refreshes())
    }

    @Test
    fun `the banner opens NEW only, fetched again even when it was the previous view`() = main.runTest {
        val vm = newVm()
        loaded(vm, "a")
        vm.applyRequest(LibraryRequest.NewOnly)
        loaded(vm, "a")
        assertEquals("true", searchUrls.last().queryParameter("newonly"))
        vm.setQuery(vm.state.value.query.copy(category = "SET_1"))
        loaded(vm, "r-SET_1")
        val requests = searchStarts.size
        vm.applyRequest(LibraryRequest.NewOnly)
        withTimeout(10_000) { vm.state.first { !it.refreshing && !it.loading } }
        assertEquals(SearchQuery(newOnly = true), vm.state.value.query)
        assertEquals(requests + 1, searchStarts.size)
        vm.back()
        assertEquals("SET_1", vm.state.value.query.category)
    }
}
