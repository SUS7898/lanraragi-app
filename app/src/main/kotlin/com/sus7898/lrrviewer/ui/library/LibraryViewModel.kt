package com.sus7898.lrrviewer.ui.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.Category
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.SearchQuery
import com.sus7898.lrrviewer.data.api.ServerInfo
import com.sus7898.lrrviewer.data.api.TagStat
import com.sus7898.lrrviewer.data.api.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val api: LrrApi,
    private val settings: StateFlow<AppSettings>,
    private val favorites: FavoritesRepository,
    progress: ReadingProgressRepository,
    /** Persists a submitted search in the recent-search list (SettingsRepository.recordSearch). */
    private val recordSearch: suspend (String) -> Unit = {},
    /** Persists the sort (sortBy, order) for the next app start (AppSettings.librarySortBy / libraryOrder). */
    private val saveSort: suspend (String, String) -> Unit = { _, _ -> },
    /** Current query and search text, for when the system kills the process. The view stack is not saved. */
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val access: WriteAccess = WriteAccess(settings),
) : ViewModel() {

    data class UiState(
        val items: List<Archive> = emptyList(),
        val loading: Boolean = false,
        val refreshing: Boolean = false,
        val loadingMore: Boolean = false,
        val endReached: Boolean = false,
        /** The next page failed: no automatic request until [retryLoadMore] or a refresh. */
        val loadMoreError: String? = null,
        val error: String? = null,
        val message: String? = null,
        val filtered: Int = 0,
        val total: Int = 0,
        val skipped: Int = 0,
        val categories: List<Category> = emptyList(),
        val serverInfo: ServerInfo? = null,
        val query: SearchQuery = SearchQuery(),
        val searchText: String = "",
        val favoriteIds: Set<String> = emptySet(),
        /** Server category linked to the bookmark feature; null until the first favourite exists. */
        val bookmarkCategoryId: String? = null,
        val favoritesSupported: Boolean = true,
        /** Tag statistics for autocompletion; loaded once, the first time the search box gets focus. */
        val tagStats: List<TagStat> = emptyList(),
        /** A previous view (before a search, tag, category, filter or sort change) can be restored with Back. */
        val canGoBack: Boolean = false,
        /** Bumped whenever [pendingScroll] is set; the screen scrolls once per token. */
        val restoreToken: Int = 0,
        /**
         * (item index without the continue-reading header, offset) to scroll to once: after a view was restored, or -1 to 0
         * (the very top) when a new view was opened.
         */
        val pendingScroll: Pair<Int, Int>? = null,
    ) {
        val favoritesOnly: Boolean get() = bookmarkCategoryId != null && query.category == bookmarkCategoryId

        /** The search box holds text that was not submitted: Back drops it first, without touching the list. */
        val hasDraftText: Boolean get() = searchText != query.filter

        /** The shown results are filtered. Looks at the submitted query only, never at half-typed text ([hasDraftText]). */
        val hasActiveFilters: Boolean
            get() = query.filter.isNotEmpty() || query.category.isNotEmpty() ||
                query.newOnly || query.untaggedOnly || query.hideCompleted || query.hasRatingFilter
    }

    /**
     * Everything needed to show a previous library view again without a network request (see
     * docs/design/2026-12-library-back-stack.md and 2026-12-bundle-a.md A2). Kept in memory only; a process restart starts
     * with an empty stack.
     */
    data class LibraryView(
        val query: SearchQuery,
        val searchText: String,
        val items: List<Archive>,
        val filtered: Int,
        val total: Int,
        val skipped: Int,
        val endReached: Boolean,
        val nextStart: Int,
        val firstVisibleIndex: Int,
        val firstVisibleOffset: Int,
        /** False when the view was still loading (or had failed) when it was left: refresh it after restoring. */
        val complete: Boolean,
        /** This view was left through a tag tap on this archive's detail screen: Back opens the detail again. */
        val originArchiveId: String? = null,
    )

    private val _state = MutableStateFlow(initialState())
    val state = _state.asStateFlow()

    private val _reopenArchive = Channel<String>(Channel.UNLIMITED)

    /** One-shot: Back returned to a view that was left from this archive's detail screen; the screen opens it again. */
    val reopenArchive = _reopenArchive.receiveAsFlow()

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private var serverDataJob: Job? = null

    /** The category list of this server has been read once (it may well be empty). */
    private var categoriesLoaded = false
    private var tagStatsRequested = false

    /** The next first page belongs to a newly opened view: scroll to the top once more when it is there. */
    private var topOnArrival = false

    /** Like [topOnArrival] after an automatic refresh: only if the list is still at the top when the page arrives. */
    private var keepTopOnArrival = false

    /** Archive count of the server scan the list was last compared with ([onScanCount]). */
    private var lastScanCount: Int? = null

    /** Server URL, API key and grouping the current list was loaded with. */
    private var server: Triple<String, String, Boolean>? = null

    /** Sort last handed to [saveSort]. */
    private var savedSort = settings.value.librarySortBy to settings.value.libraryOrder

    /** Server offset of the next page: raw rows fetched so far (decoded + skipped), not `items.size`. */
    private var nextStart = 0

    /** Previous views, newest last; at most [MAX_BACK_STACK]. */
    private val backStack = ArrayDeque<LibraryView>()

    /** Scroll position of the current view, reported by the screen whenever it changes. */
    private var scrollIndex = 0
    private var scrollOffset = 0

    /** Long-press quick sheet (cards, continue-reading row); its edits update the card in place. */
    val quick = ArchiveQuickController(viewModelScope, api, favorites, progress, settings, access, onArchiveChanged = ::replaceArchive) { list ->
        // The names, and who is in: the results shown are not fetched again even when they are one of these categories.
        categoriesLoaded = true
        _state.update { it.copy(categories = list) }
    }

    init {
        refresh()
        loadServerData()
        viewModelScope.launch {
            settings
                .map { Triple(it.serverUrl, it.apiKey, it.groupByTankoubon) }
                .distinctUntilChanged()
                .collect { now ->
                    val before = server
                    server = now
                    if (before == null) return@collect
                    // Another server (or grouping): saved views and their items belong to the old one.
                    backStack.clear()
                    favorites.reset()
                    tagStatsRequested = false
                    // Category ids and searches belong to the old server too; a grouping change keeps them.
                    val newServer = before.first != now.first || before.second != now.second
                    lastScanCount = null
                    categoriesLoaded = false
                    _state.update {
                        val q = it.query.copy(groupTanks = now.third)
                        it.copy(
                            canGoBack = false,
                            query = if (newServer) q.copy(filter = "", category = "") else q,
                            searchText = if (newServer) "" else it.searchText,
                            tagStats = emptyList(),
                        )
                    }
                    scrollToTop()
                    topOnArrival = true
                    refresh()
                    loadServerData()
                }
        }
        viewModelScope.launch {
            _state.map { it.query to it.searchText }.distinctUntilChanged().collect { (query, text) -> saveForRestart(query, text) }
        }
        viewModelScope.launch {
            favorites.state.collect { f ->
                _state.update { it.copy(favoriteIds = f.ids, bookmarkCategoryId = f.categoryId, favoritesSupported = f.supported) }
            }
        }
    }

    fun onSearchTextChange(text: String) = _state.update { it.copy(searchText = text) }

    fun submitSearch() {
        val text = cleanSearch(_state.value.searchText)
        record(text)
        _state.update { it.copy(searchText = text) }
        setQuery(_state.value.query.copy(filter = text))
    }

    private fun cleanSearch(text: String) = text.trim().trimEnd(',').trim()

    private fun record(text: String) {
        if (text.isNotEmpty()) viewModelScope.launch { runCatching { recordSearch(text) } }
    }

    /** The ✕ in the search box. Without a submitted search only the text goes; the list stays as it is. */
    fun clearSearch() {
        _state.update { it.copy(searchText = "") }
        val query = _state.value.query
        if (query.filter.isNotEmpty()) setQuery(query.copy(filter = ""))
    }

    /** Runs a recent search again. */
    fun useSearch(text: String) {
        _state.update { it.copy(searchText = text) }
        submitSearch()
    }

    /** Back with an empty view stack: drop every filter and the search text, back to the plain library. The sort stays. */
    fun clearAll() {
        _state.update { it.copy(searchText = "") }
        setQuery(unfiltered(), push = false)
    }

    /** The whole library in the current sort. */
    private fun unfiltered(): SearchQuery = _state.value.query.let { q -> SearchQuery(sortBy = q.sortBy, order = q.order, groupTanks = q.groupTanks) }

    /** The system Back in the library: half-typed text first, then the previous view, then the filters. */
    fun back() {
        val s = _state.value
        when {
            s.hasDraftText -> _state.update { it.copy(searchText = it.query.filter) }
            goBack() -> Unit
            else -> clearAll()
        }
    }

    /** Applies a request made on another screen ([LibraryRequest]). */
    fun applyRequest(request: LibraryRequest) {
        when (request) {
            is LibraryRequest.Search -> {
                val text = cleanSearch(request.text)
                record(text)
                open(unfiltered().copy(filter = text), request.originArchiveId)
            }
            LibraryRequest.NewOnly -> open(unfiltered().copy(newOnly = true))
        }
    }

    /**
     * Opens [query] as a new view for another screen. Always fetched, never answered from the stack: the caller wants
     * current results (just scanned files), and with [originArchiveId] Back must lead to that archive even when the
     * results are the ones already shown.
     */
    private fun open(query: SearchQuery, originArchiveId: String? = null) {
        if (query != _state.value.query || originArchiveId != null) pushCurrentView(originArchiveId)
        _state.update { it.copy(query = query, searchText = query.filter) }
        refresh()
    }

    /**
     * Changes the query and reloads. A navigational change ([isNavigational]) first saves the current view so Back can
     * restore it. Going back to the previous view's query (chip off again, category "전체", ✕) restores that view instead
     * of stacking a copy of it.
     */
    fun setQuery(query: SearchQuery, push: Boolean = isNavigational(_state.value.query, query)) {
        if (query != _state.value.query && backStack.lastOrNull()?.query == query) {
            restorePreviousView()
            return
        }
        if (push && query != _state.value.query) pushCurrentView()
        _state.update { it.copy(query = query) }
        persistSort()
        refresh()
    }

    private fun persistSort() {
        val sort = _state.value.query.let { it.sortBy to it.order }
        if (sort == savedSort) return
        savedSort = sort
        viewModelScope.launch { saveSort(sort.first, sort.second) }
    }

    /** Remembers the current scroll position (item index without the continue-reading header, -1 = the header; offset). */
    fun snapshotScroll(index: Int, offset: Int) {
        scrollIndex = index
        scrollOffset = offset
    }

    /** The screen has scrolled to [UiState.pendingScroll]. */
    fun scrollRestored() = _state.update { it.copy(pendingScroll = null) }

    /**
     * Back: restores the previous view (query, search text, items, counts, scroll position) without a network request, and
     * reopens the detail screen that view was left from ([reopenArchive]).
     * Returns false when there is none; the caller then clears the filters or leaves the app.
     */
    fun goBack(): Boolean {
        val view = restorePreviousView() ?: return false
        view.originArchiveId?.let { _reopenArchive.trySend(it) }
        return true
    }

    private fun restorePreviousView(): LibraryView? {
        val view = backStack.removeLastOrNull() ?: return null
        topOnArrival = false
        keepTopOnArrival = false
        loadJob?.cancel()
        moreJob?.cancel()
        nextStart = view.nextStart
        scrollIndex = view.firstVisibleIndex
        scrollOffset = view.firstVisibleOffset
        _state.update {
            it.copy(
                query = view.query,
                searchText = view.searchText,
                items = view.items,
                filtered = view.filtered,
                total = view.total,
                skipped = view.skipped,
                endReached = view.endReached,
                loading = false,
                refreshing = false,
                loadingMore = false,
                loadMoreError = null,
                error = null,
                canGoBack = backStack.isNotEmpty(),
                restoreToken = it.restoreToken + 1,
                pendingScroll = view.firstVisibleIndex to view.firstVisibleOffset,
            )
        }
        persistSort()
        if (!view.complete) refresh()
        return view
    }

    private fun pushCurrentView(originArchiveId: String? = null) {
        val s = _state.value
        // Memory: a saved view keeps only what is needed around its scroll position; the rest is paged in again after
        // Back (loadMore from nextStart = kept rows, a lower bound of the raw offset; duplicates are dropped by arcid).
        // A rating-filtered view is one full fetch (start=-1) that loadMore cannot continue, so it is kept whole.
        val keep = scrollIndex.coerceAtLeast(0) + KEEP_AFTER_SCROLL
        val trim = !s.query.hasRatingFilter && s.items.size > keep
        backStack.addLast(
            LibraryView(
                query = s.query,
                searchText = s.query.filter, // what the shown results were searched with, not half-typed text
                items = if (trim) s.items.take(keep) else s.items,
                filtered = s.filtered,
                total = s.total,
                skipped = if (trim) 0 else s.skipped,
                endReached = if (trim) false else s.endReached,
                nextStart = if (trim) keep else nextStart,
                firstVisibleIndex = scrollIndex,
                firstVisibleOffset = scrollOffset,
                complete = !s.loading && !s.refreshing && s.error == null,
                originArchiveId = originArchiveId,
            ),
        )
        while (backStack.size > MAX_BACK_STACK) backStack.removeAt(0) // not removeFirst(): NewApi on API < 35
        // The new view starts at the very top. Otherwise the grid would keep the old index and show the middle of the new
        // results; and once more when they arrive, because the grid follows the key of an item both lists contain.
        _state.update { it.copy(canGoBack = true) }
        scrollToTop()
        topOnArrival = true
    }

    /** Asks the screen to scroll once to the very top (-1 = above the first item, i.e. the header when there is one). */
    private fun scrollToTop() {
        scrollIndex = -1
        scrollOffset = 0
        _state.update { it.copy(restoreToken = it.restoreToken + 1, pendingScroll = -1 to 0) }
    }

    // ------------------------------------------------------------------ process restart

    /** The first query: the one shown when the system killed the process, else the whole library in the saved sort. */
    private fun initialState(): UiState {
        val s = settings.value
        val query = SearchQuery(
            filter = saved[KEY_FILTER] ?: "",
            category = saved[KEY_CATEGORY] ?: "",
            sortBy = saved[KEY_SORT] ?: s.librarySortBy,
            order = saved[KEY_ORDER] ?: s.libraryOrder,
            newOnly = saved[KEY_NEW] ?: false,
            untaggedOnly = saved[KEY_UNTAGGED] ?: false,
            hideCompleted = saved[KEY_HIDE_COMPLETED] ?: false,
            groupTanks = s.groupByTankoubon,
            minRating = saved[KEY_MIN_RATING] ?: 0,
        )
        return UiState(query = query, searchText = saved[KEY_TEXT] ?: query.filter)
    }

    private fun saveForRestart(query: SearchQuery, searchText: String) {
        saved[KEY_FILTER] = query.filter
        saved[KEY_CATEGORY] = query.category
        saved[KEY_SORT] = query.sortBy
        saved[KEY_ORDER] = query.order
        saved[KEY_NEW] = query.newOnly
        saved[KEY_UNTAGGED] = query.untaggedOnly
        saved[KEY_HIDE_COMPLETED] = query.hideCompleted
        saved[KEY_MIN_RATING] = query.minRating
        saved[KEY_TEXT] = searchText
    }

    /** Number of saved views (tests). */
    internal val backStackSize: Int get() = backStack.size

    fun toggleFavoritesOnly() {
        val id = _state.value.bookmarkCategoryId ?: return
        val q = _state.value.query
        setQuery(q.copy(category = if (q.category == id) "" else id))
    }

    fun setMinRating(minRating: Int) = setQuery(_state.value.query.copy(minRating = minRating.coerceIn(0, 5)))

    /** Loads tag statistics once (they can be large on big servers, so only when the user starts searching). */
    fun ensureTagStats() {
        if (tagStatsRequested) return
        tagStatsRequested = true
        viewModelScope.launch {
            runCatching { api.tagStats(minWeight = 1) }
                .onSuccess { stats -> _state.update { it.copy(tagStats = stats.sortedByDescending { s -> s.weight }) } }
                .onFailure { tagStatsRequested = false }
        }
    }

    /** Pull to refresh and "다시 시도": the categories and favourites too, which may be what failed or changed. */
    fun refreshAll() {
        refresh()
        loadServerData()
    }

    fun refresh() {
        loadJob?.cancel()
        // A page request of the previous query must not append to the new results.
        moreJob?.cancel()
        _state.update { it.copy(loadingMore = false, loadMoreError = null) }
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = it.items.isEmpty(), refreshing = it.items.isNotEmpty(), error = null, endReached = false) }
            try {
                val query = _state.value.query
                val page = api.search(query, start = 0)
                nextStart = page.fetched
                _state.update {
                    it.copy(
                        items = page.items,
                        filtered = page.filtered,
                        total = page.total,
                        skipped = page.skipped,
                        loading = false,
                        refreshing = false,
                        error = null,
                        endReached = page.fetched == 0 || query.hasRatingFilter || nextStart >= page.filtered,
                    )
                }
                val toTop = topOnArrival || (keepTopOnArrival && scrollIndex <= 0)
                topOnArrival = false
                keepTopOnArrival = false
                if (toTop) scrollToTop()
                // The server answers now but did not when the categories were asked for (a NAS waking up).
                if (!categoriesLoaded && serverDataJob?.isActive != true) loadServerData()
            } catch (e: CancellationException) {
                throw e // a newer refresh replaced this one: not an error
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, refreshing = false, error = e.userMessage()) }
            }
        }
    }

    /**
     * A server scan reports [count] archives ([before] when it started). New ones refresh the list by themselves only when
     * nothing can jump under the reader's eyes: the plain library, scrolled to the top ([atTop]). Otherwise the banner tells.
     */
    fun onScanCount(count: Int, before: Int?, atTop: Boolean) {
        val grew = count > (lastScanCount ?: before ?: count)
        lastScanCount = count
        if (!grew || !atTop || _state.value.hasActiveFilters || backStack.isNotEmpty()) return
        keepTopOnArrival = true
        refresh()
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.refreshing || s.loadingMore || s.endReached || s.loadMoreError != null || s.items.isEmpty()) return
        moreJob = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                val page = api.search(s.query, start = nextStart)
                if (_state.value.query != s.query) return@launch // query changed while loading
                nextStart += page.fetched
                _state.update {
                    it.copy(
                        items = (it.items + page.items).distinctBy { a -> a.arcid },
                        filtered = page.filtered,
                        skipped = it.skipped + page.skipped,
                        loadingMore = false,
                        endReached = page.fetched == 0 || nextStart >= page.filtered,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not `error`: the grid asks again whenever its rows change, so a dead network would be asked in a loop.
                _state.update { it.copy(loadingMore = false, loadMoreError = e.userMessage()) }
            }
        }
    }

    /** "다시 시도" at the end of the list. */
    fun retryLoadMore() {
        _state.update { it.copy(loadMoreError = null) }
        loadMore()
    }

    /**
     * Picks one of the archives the current view stands for, whatever its filters; a line of text when there is none. The
     * server cannot filter by rating, but such a view is always complete, so the pick is made here.
     */
    fun random(onPick: (String) -> Unit) {
        viewModelScope.launch {
            val s = _state.value
            val q = s.query
            try {
                val found = when {
                    !q.hasRatingFilter -> api.random(q, if (q.hideCompleted) RANDOM_CANDIDATES else 1)
                    s.loading || s.refreshing || s.error != null -> api.search(q, start = 0).items
                    else -> s.items
                }
                // An old server may ignore "완독 숨김" here.
                val pick = found.filter { !q.hideCompleted || q.hasRatingFilter || !it.countsAsRead }.randomOrNull()
                when {
                    pick != null -> onPick(pick.arcid)
                    found.isNotEmpty() -> showMessage("안 읽은 작품을 고르지 못했습니다. 다시 눌러 보세요.")
                    else -> showMessage("조건에 맞는 작품이 없습니다.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("무작위 선택 실패: ${e.userMessage()}")
            }
        }
    }

    fun consumeError() = _state.update { it.copy(error = null) }

    private fun showMessage(text: String) = _state.update { it.copy(message = text) }

    /** The line [shown] is gone from the screen; a newer one stays. */
    fun consumeMessage(shown: String) = _state.update { if (it.message == shown) it.copy(message = null) else it }

    // ------------------------------------------------------------------ single cards

    /**
     * Books that were just closed: reads each one again and replaces its card, here and in the saved views. The list is
     * neither fetched again nor reordered, and a card stays even when it no longer fits the filter.
     */
    fun refreshArchives(ids: Set<String>) {
        val shown = HashSet<String>()
        _state.value.items.mapTo(shown) { it.arcid }
        backStack.forEach { view -> view.items.mapTo(shown) { it.arcid } }
        val server = settings.value.serverUrl
        for (id in ids) {
            if (id.startsWith("TANK_") || id !in shown) continue
            viewModelScope.launch {
                val fresh = try {
                    api.metadata(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@launch // the old card is better than an error nobody asked for
                }
                if (settings.value.serverUrl == server) replaceArchive(fresh)
            }
        }
    }

    private fun replaceArchive(fresh: Archive) {
        val swap = { items: List<Archive> -> items.map { if (it.arcid == fresh.arcid) fresh else it } }
        _state.update { s -> s.copy(items = swap(s.items)) }
        // Saved views too, so Back does not bring back old stars / NEW badges.
        for (i in backStack.indices) backStack[i] = backStack[i].copy(items = swap(backStack[i].items))
    }

    // ------------------------------------------------------------------ quick sheet

    /** Long press on a card ([row] = null) or on a continue-reading entry ([row] = its history row). */
    fun openQuick(arcid: String, row: ReadingProgress? = null) =
        quick.open(arcid, known = _state.value.items.firstOrNull { it.arcid == arcid }, row = row)

    fun closeQuick() = quick.close()

    /** Re-reads bookmark membership (cheap) when the library comes back on screen. */
    fun refreshFavorites() {
        viewModelScope.launch { favorites.refresh(_state.value.categories.takeIf { it.isNotEmpty() }) }
    }

    private fun loadServerData() {
        serverDataJob?.cancel()
        serverDataJob = viewModelScope.launch {
            val categories = runCatching { api.categories() }.getOrNull()
            ensureActive()
            if (categories != null) {
                categoriesLoaded = true
                _state.update { it.copy(categories = categories) }
            }
            favorites.refresh(categories)
            val server = settings.value.serverUrl
            val info = runCatching { api.info() }.getOrNull()
            ensureActive()
            if (info != null) {
                access.onServerInfo(server, info)
                _state.update { it.copy(serverInfo = info) }
            }
        }
    }

    companion object {
        const val MAX_BACK_STACK = 10

        /** Items a saved view keeps beyond its first visible one ([pushCurrentView]). */
        const val KEEP_AFTER_SCROLL = 200

        /** Asked for at once when finished ones may be among them. */
        private const val RANDOM_CANDIDATES = 10

        private const val KEY_FILTER = "library_filter"
        private const val KEY_CATEGORY = "library_category"
        private const val KEY_SORT = "library_sort"
        private const val KEY_ORDER = "library_order"
        private const val KEY_NEW = "library_new_only"
        private const val KEY_UNTAGGED = "library_untagged_only"
        private const val KEY_HIDE_COMPLETED = "library_hide_completed"
        private const val KEY_MIN_RATING = "library_min_rating"
        private const val KEY_TEXT = "library_search_text"

        /**
         * True when going from [old] to [new] shows another list that Back should undo: search, category / favourites, the
         * NEW / untagged / hide-completed chips, the rating minimum, the sort. Not the tankoubon grouping (a setting) nor the
         * list / grid view (not part of the query). Keep every such rule here.
         */
        fun isNavigational(old: SearchQuery, new: SearchQuery): Boolean = old.copy(groupTanks = new.groupTanks) != new
    }
}
