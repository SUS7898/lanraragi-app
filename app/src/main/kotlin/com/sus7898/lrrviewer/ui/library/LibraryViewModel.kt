package com.sus7898.lrrviewer.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.Category
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.SearchQuery
import com.sus7898.lrrviewer.data.api.ServerInfo
import com.sus7898.lrrviewer.data.api.TagStat
import com.sus7898.lrrviewer.data.api.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val api: LrrApi,
    private val settings: StateFlow<AppSettings>,
    private val favorites: FavoritesRepository,
    progress: ReadingProgressRepository,
    /** Persists a submitted search in the recent-search list (SettingsRepository.recordSearch). */
    private val recordSearch: suspend (String) -> Unit = {},
) : ViewModel() {

    data class UiState(
        val items: List<Archive> = emptyList(),
        val loading: Boolean = false,
        val refreshing: Boolean = false,
        val loadingMore: Boolean = false,
        val endReached: Boolean = false,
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
        /** A previous view (before a search / tag / category change) can be restored with Back. */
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

        /** True when Back should reset the library instead of leaving the app. */
        val hasActiveFilters: Boolean
            get() = searchText.isNotEmpty() || query.filter.isNotEmpty() || query.category.isNotEmpty() ||
                query.newOnly || query.untaggedOnly || query.hideCompleted || query.hasRatingFilter
    }

    /**
     * Everything needed to show a previous library view again without a network request (see
     * docs/design/2026-12-library-back-stack.md). Kept in memory only; a process restart starts with an empty stack.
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
    )

    private val _state = MutableStateFlow(UiState(query = SearchQuery(groupTanks = settings.value.groupByTankoubon)))
    val state = _state.asStateFlow()

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private var tagStatsRequested = false

    /** Server offset of the next page: raw rows fetched so far (decoded + skipped), not `items.size`. */
    private var nextStart = 0

    /** Previous views, newest last; at most [MAX_BACK_STACK]. */
    private val backStack = ArrayDeque<LibraryView>()

    /** Scroll position of the current view, reported by the screen whenever it changes. */
    private var scrollIndex = 0
    private var scrollOffset = 0

    /** Long-press quick sheet (cards, continue-reading row); its edits update the card in place. */
    val quick = ArchiveQuickController(viewModelScope, api, favorites, progress, settings) { fresh ->
        val swap = { items: List<Archive> -> items.map { if (it.arcid == fresh.arcid) fresh else it } }
        _state.update { s -> s.copy(items = swap(s.items)) }
        // Saved views too, so Back does not bring back old stars / NEW badges.
        for (i in backStack.indices) backStack[i] = backStack[i].copy(items = swap(backStack[i].items))
    }

    init {
        refresh()
        loadServerData()
        viewModelScope.launch {
            settings
                .map { Triple(it.serverUrl, it.apiKey, it.groupByTankoubon) }
                .distinctUntilChanged()
                .drop(1)
                .collect { (_, _, groupTanks) ->
                    // Another server (or grouping): saved views and their items belong to the old one.
                    backStack.clear()
                    _state.update { it.copy(canGoBack = false, pendingScroll = null) }
                    favorites.reset()
                    tagStatsRequested = false
                    _state.update { it.copy(query = it.query.copy(groupTanks = groupTanks), tagStats = emptyList()) }
                    refresh()
                    loadServerData()
                }
        }
        viewModelScope.launch {
            favorites.state.collect { f ->
                _state.update { it.copy(favoriteIds = f.ids, bookmarkCategoryId = f.categoryId, favoritesSupported = f.supported) }
            }
        }
    }

    fun onSearchTextChange(text: String) = _state.update { it.copy(searchText = text) }

    fun submitSearch() {
        val text = _state.value.searchText.trim().trimEnd(',').trim()
        if (text.isNotEmpty()) viewModelScope.launch { runCatching { recordSearch(text) } }
        setQuery(_state.value.query.copy(filter = text))
    }

    /** The ✕ in the search box: not a navigation (Back still returns to the views before the search). */
    fun clearSearch() {
        _state.update { it.copy(searchText = "") }
        setQuery(_state.value.query.copy(filter = ""), push = false)
    }

    /** Runs a recent search again. */
    fun useSearch(text: String) {
        _state.update { it.copy(searchText = text) }
        submitSearch()
    }

    /** Back with an empty view stack: drop every filter and the search text, back to the plain library. */
    fun clearAll() {
        _state.update { it.copy(searchText = "") }
        setQuery(SearchQuery(groupTanks = settings.value.groupByTankoubon), push = false)
    }

    /** Search for a tag coming from another screen (e.g. tapping a tag chip in the detail view). */
    fun searchTag(tag: String) {
        _state.update { it.copy(searchText = tag) }
        submitSearch()
    }

    /** Applies a request made on another screen ([LibraryRequest]). */
    fun applyRequest(request: LibraryRequest) {
        when (request) {
            is LibraryRequest.Search -> searchTag(request.text)
            // Keeps the sort; a new-only change alone is not "navigational", so push explicitly.
            LibraryRequest.NewOnly -> {
                val q = _state.value.query
                _state.update { it.copy(searchText = "") }
                setQuery(SearchQuery(sortBy = q.sortBy, order = q.order, groupTanks = q.groupTanks, newOnly = true), push = true)
            }
        }
    }

    /**
     * Changes the query and reloads. A navigational change ([isNavigational]: search, category, favourites) first saves
     * the current view so Back can restore it; adjustments (sort, rating, chips) do not.
     */
    fun setQuery(query: SearchQuery, push: Boolean = isNavigational(_state.value.query, query)) {
        if (push && query != _state.value.query) pushCurrentView()
        _state.update { it.copy(query = query) }
        refresh()
    }

    /** Remembers the current scroll position (item index without the continue-reading header, -1 = the header; offset). */
    fun snapshotScroll(index: Int, offset: Int) {
        scrollIndex = index
        scrollOffset = offset
    }

    /** The screen has scrolled to [UiState.pendingScroll]. */
    fun scrollRestored() = _state.update { it.copy(pendingScroll = null) }

    /**
     * Back: restores the previous view (query, search text, items, counts, scroll position) without a network request.
     * Returns false when there is none; the caller then clears the filters or leaves the app.
     */
    fun goBack(): Boolean {
        val view = backStack.removeLastOrNull() ?: return false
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
                error = null,
                canGoBack = backStack.isNotEmpty(),
                restoreToken = it.restoreToken + 1,
                pendingScroll = view.firstVisibleIndex to view.firstVisibleOffset,
            )
        }
        if (!view.complete) refresh()
        return true
    }

    private fun pushCurrentView() {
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
            ),
        )
        while (backStack.size > MAX_BACK_STACK) backStack.removeAt(0) // not removeFirst(): NewApi on API < 35
        // The new view starts at the very top (-1 = above the first item, i.e. the header when there is one).
        // Otherwise the grid would keep the old index and show the middle of the new results.
        scrollIndex = -1
        scrollOffset = 0
        _state.update { it.copy(canGoBack = true, restoreToken = it.restoreToken + 1, pendingScroll = -1 to 0) }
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

    fun refresh() {
        loadJob?.cancel()
        // A page request of the previous query must not append to the new results.
        moreJob?.cancel()
        _state.update { it.copy(loadingMore = false) }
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
            } catch (e: CancellationException) {
                throw e // a newer refresh replaced this one: not an error
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, refreshing = false, error = e.userMessage()) }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.refreshing || s.loadingMore || s.endReached || s.items.isEmpty()) return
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
                _state.update { it.copy(loadingMore = false, error = e.userMessage()) }
            }
        }
    }

    fun random(onResult: (Archive?) -> Unit) {
        viewModelScope.launch {
            val result = runCatching { api.random(_state.value.query, 1).firstOrNull() }.getOrNull()
            onResult(result)
        }
    }

    fun consumeError() = _state.update { it.copy(error = null) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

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
        viewModelScope.launch {
            val categories = runCatching { api.categories() }.getOrNull()
            if (categories != null) _state.update { it.copy(categories = categories) }
            favorites.refresh(categories)
            runCatching { api.info() }.onSuccess { i -> _state.update { it.copy(serverInfo = i) } }
        }
    }

    companion object {
        const val MAX_BACK_STACK = 10

        /** Items a saved view keeps beyond its first visible one ([pushCurrentView]). */
        const val KEEP_AFTER_SCROLL = 200

        /**
         * True when going from [old] to [new] is a "move" to another result set that Back should undo: a different search,
         * category or favourites view. Sort order, view mode, the rating minimum and the NEW / untagged / hide-completed chips
         * adjust the same set and are undone by tapping them again. Keep every such rule here.
         */
        fun isNavigational(old: SearchQuery, new: SearchQuery): Boolean =
            old.filter != new.filter || old.category != new.category
    }
}
