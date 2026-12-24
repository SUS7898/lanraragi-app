package com.sus7898.lrrviewer.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sus7898.lrrviewer.AppGraph
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.ServerScanController
import com.sus7898.lrrviewer.data.ServerScanController.Scan
import com.sus7898.lrrviewer.data.ServerScanController.ScanKind
import com.sus7898.lrrviewer.data.api.Category
import com.sus7898.lrrviewer.data.api.SearchQuery
import com.sus7898.lrrviewer.data.sortCategories
import com.sus7898.lrrviewer.ui.common.EmptyView
import com.sus7898.lrrviewer.ui.common.ErrorView
import com.sus7898.lrrviewer.ui.common.LoadingView
import com.sus7898.lrrviewer.ui.settings.SCAN_QUICK_LABEL
import com.sus7898.lrrviewer.ui.settings.scanConfirmText
import com.sus7898.lrrviewer.ui.settings.scanResultText
import com.sus7898.lrrviewer.ui.settings.scanStatusText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    graph: AppGraph,
    onOpenArchive: (String) -> Unit,
    onOpenReader: (String, Int) -> Unit,
    onOpenServerScan: () -> Unit = {},
) {
    val vm: LibraryViewModel = viewModel {
        LibraryViewModel(
            api = graph.api,
            settings = graph.settingsState,
            favorites = graph.favorites,
            progress = graph.progress,
            recordSearch = graph.settings::recordSearch,
            saveSort = { sortBy, order -> graph.settings.edit { it.copy(librarySortBy = sortBy, libraryOrder = order) } },
            saved = createSavedStateHandle(),
            access = graph.writeAccess,
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by graph.settingsState.collectAsStateWithLifecycle()
    val manualOrder by graph.categoryOrder.order.collectAsStateWithLifecycle(initialValue = emptyList())
    val network by graph.networkStatus.collectAsStateWithLifecycle()
    val pendingRequest by graph.pendingLibraryRequest.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val gridState = rememberLazyGridState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val sortedCategories = remember(state.categories, settings.categorySort, manualOrder) {
        sortCategories(state.categories, settings.categorySort, manualOrder)
    }
    val historyOrNull by graph.recentHistory.collectAsStateWithLifecycle()
    // Until the history has loaded the header's presence is unknown: scroll positions are neither saved nor restored then.
    val historyLoaded by rememberUpdatedState(historyOrNull != null)
    val continueReading = remember(historyOrNull) { historyOrNull.orEmpty().filter { !it.isCompleted }.take(12) }
    val scanState by graph.serverScan.state.collectAsStateWithLifecycle()
    var confirmScan by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val suggestions = remember(state.tagStats, state.searchText) { SearchSuggest.suggest(state.tagStats, state.searchText) }

    // The field keeps the cursor and the IME composition; the ViewModel owns the text. A text it set itself (a tapped
    // suggestion, ✕, Back) comes in with the cursor at its end. Compared with the ViewModel's newest text: `state` lags one
    // frame behind the keyboard, and copying that back would swallow letters.
    var searchField by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(vm.state.value.searchText.withCursorAtEnd()) }
    LaunchedEffect(vm) {
        vm.state.collect {
            val text = vm.state.value.searchText
            if (text != searchField.text) searchField = text.withCursorAtEnd()
        }
    }

    // The continue-reading row is item 0 of the grid when shown; scroll positions are stored without it.
    val showContinueReading = settings.showContinueReading && !state.hasActiveFilters && continueReading.isNotEmpty()
    val headerCount by rememberUpdatedState(if (showContinueReading) 1 else 0)

    // Back = half-typed search text first, then the previous library view (before a search, tag, category, filter or sort
    // change), then clear the filters; only an unfiltered library with no saved view lets Back leave the app.
    BackHandler(enabled = state.hasDraftText || state.canGoBack || state.hasActiveFilters) {
        focusManager.clearFocus() // no keyboard popping up for a restored search text
        vm.back()
    }

    // Back from the results of a tag tapped in the detail screen: that detail again, on top of the restored library.
    val openArchive by rememberUpdatedState(onOpenArchive)
    val openServerScan by rememberUpdatedState(onOpenServerScan)
    LaunchedEffect(vm) { vm.reopenArchive.collect { openArchive(it) } }

    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) -> if (historyLoaded) vm.snapshotScroll(index - headerCount, offset) }
    }

    LaunchedEffect(state.restoreToken, historyLoaded) {
        if (!historyLoaded) return@LaunchedEffect
        val (index, offset) = state.pendingScroll ?: return@LaunchedEffect
        val target = (index + headerCount).coerceAtLeast(0)
        // A position inside a header that is gone now: the top of the first item instead.
        gridState.scrollToItem(target, if (index < 0 && headerCount == 0) 0 else offset)
        vm.scrollRestored()
    }

    // Coming back from the detail screen: pick up hearts toggled there.
    LaunchedEffect(Unit) { vm.refreshFavorites() }

    // Books read or changed meanwhile: only their cards are read again. A reader reports here once its last page is saved,
    // which may be a moment after this screen is back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            graph.changedArchives.ids.collect { if (it.isNotEmpty()) vm.refreshArchives(graph.changedArchives.take()) }
        }
    }

    LaunchedEffect(pendingRequest) {
        pendingRequest?.let { request ->
            graph.pendingLibraryRequest.value = null
            vm.applyRequest(request)
        }
    }

    // Infinite scrolling: request the next server page when close to the end.
    LaunchedEffect(gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) to info.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (last, total) -> if (total > 0 && last >= total - 8) vm.loadMore() }
    }

    // A server scan found files: refresh by itself when that moves nothing (see onScanCount).
    val scanCount = when (val s = scanState.scan) {
        is Scan.Running -> s.latest?.let { it to s.before }
        is Scan.Finished -> s.after?.let { it to s.before }
        else -> null
    }
    LaunchedEffect(scanCount) {
        scanCount?.let { (count, before) -> vm.onScanCount(count, before, atTop = gridState.firstVisibleItemIndex == 0) }
    }
    // Consumed in finally, by id: leaving mid-snackbar must not announce the same scan again (TROUBLESHOOTING K-6).
    LaunchedEffect(scanState.scanNotice) {
        val n = scanState.scanNotice ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(scanResultText(n.scan))
        } finally {
            graph.serverScan.consumeScanNotice(n.id)
        }
    }

    LaunchedEffect(state.message) {
        val text = state.message ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(text)
        } finally {
            vm.consumeMessage(text)
        }
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            if (state.items.isNotEmpty()) {
                snackbar.showSnackbar(it)
                vm.consumeError()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(
                value = searchField,
                onValueChange = {
                    searchField = it
                    vm.onSearchTextChange(it.text)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .onFocusChanged { f ->
                        searchFocused = f.isFocused
                        if (f.isFocused) vm.ensureTagStats()
                    },
                placeholder = { Text("검색 (예: artist:foo, \"정확한 문구\", -제외)") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchText.isNotEmpty()) {
                        IconButton(onClick = { vm.clearSearch() }) { Icon(Icons.Filled.Close, contentDescription = "지우기") }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.submitSearch(); focusManager.clearFocus() }),
            )

            // Autocomplete while typing; recent searches when the box is focused and empty.
            if (searchFocused && state.searchText.isNotBlank() && suggestions.isNotEmpty()) {
                ChipRow {
                    suggestions.forEach { tag ->
                        SuggestionChip(
                            onClick = { vm.onSearchTextChange(SearchSuggest.apply(state.searchText, tag)) },
                            label = { Text("${tag.raw} · ${tag.weight}", maxLines = 1) },
                        )
                    }
                }
            } else if (searchFocused && state.searchText.isBlank() && settings.recentSearches.isNotEmpty()) {
                ChipRow {
                    settings.recentSearches.forEach { q ->
                        AssistChip(
                            onClick = { vm.useSearch(q); focusManager.clearFocus() },
                            label = { Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Filled.History, contentDescription = null, Modifier.size(16.dp)) },
                        )
                    }
                    TextButton(onClick = { scope.launch { graph.settings.edit { it.copy(recentSearches = emptyList()) } } }) { Text("기록 지우기") }
                }
            }

            FilterRow(
                state = state,
                categories = sortedCategories,
                onQuery = vm::setQuery,
                onToggleFavorites = vm::toggleFavoritesOnly,
                onMinRating = vm::setMinRating,
                listView = settings.libraryListView,
                onToggleView = { scope.launch { graph.settings.edit { it.copy(libraryListView = !it.libraryListView) } } },
                scanEnabled = scanState.scan !is Scan.Running,
                onScan = {
                    scope.launch {
                        // Not possible here (no key, old server): the scan screen says why.
                        if (graph.serverScan.checkWritable() && scanState.scan != Scan.Unsupported) confirmScan = true else openServerScan()
                    }
                },
            )
            ScanBanner(
                state = scanState,
                onDetails = onOpenServerScan,
                onShowNew = {
                    graph.serverScan.dismissBanner()
                    vm.applyRequest(LibraryRequest.NewOnly)
                },
                onDismiss = graph.serverScan::dismissBanner,
            )

            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = { vm.refreshAll() },
                modifier = Modifier.weight(1f),
            ) {
                when {
                    state.loading && state.items.isEmpty() -> LoadingView(message = network.loadingText("서재를 불러오는 중…"))
                    state.items.isEmpty() && state.error != null -> ErrorView(state.error!!, onRetry = { vm.refreshAll() })
                    state.items.isEmpty() && state.hasActiveFilters -> EmptyView("조건에 맞는 항목이 없습니다 (뒤로 가기: 이전 보기 / 필터 초기화)")
                    // An empty library: new files may not have been picked up by the server yet.
                    state.items.isEmpty() -> Column(
                        Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("결과가 없습니다", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = onOpenServerScan) { Text("서버 스캔·정리 열기") }
                    }
                    else -> LazyVerticalGrid(
                        columns = if (settings.libraryListView) GridCells.Fixed(1) else GridCells.Adaptive(minSize = settings.gridMinColumnDp.dp),
                        state = gridState,
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (showContinueReading) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "continue_reading") {
                                ContinueReadingRow(
                                    entries = continueReading,
                                    thumbnailUrl = graph.api::thumbnailUrl,
                                    onOpen = { e ->
                                        graph.readerQueue.value = continueReading.map { it.arcid }
                                        onOpenReader(e.arcid, -1) // the later of local and server progress: another device may have read on
                                    },
                                    onLongPress = { e -> onOpenArchive(e.arcid) },
                                    onMenu = { e -> vm.openQuick(e.arcid, row = e) },
                                )
                            }
                        }
                        items(state.items, key = { it.arcid }) { archive ->
                            val open = {
                                graph.readerQueue.value = state.items.filter { !it.isTankoubon }.map { it.arcid }
                                onOpenArchive(archive.arcid)
                            }
                            if (settings.libraryListView) {
                                ArchiveListRow(
                                    archive = archive,
                                    thumbnailUrl = graph.api.thumbnailUrl(archive.arcid),
                                    favorite = archive.arcid in state.favoriteIds,
                                    onClick = open,
                                    onLongClick = { vm.openQuick(archive.arcid) },
                                )
                            } else {
                                ArchiveCard(
                                    archive = archive,
                                    thumbnailUrl = graph.api.thumbnailUrl(archive.arcid),
                                    favorite = archive.arcid in state.favoriteIds,
                                    onClick = open,
                                    onLongClick = { vm.openQuick(archive.arcid) },
                                )
                            }
                        }
                        if (state.loadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                        state.loadMoreError?.let { message ->
                            item(span = { GridItemSpan(maxLineSpan) }, key = "load_more_error") {
                                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("더 불러오지 못했습니다. $message", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = vm::retryLoadMore) { Text("다시 시도") }
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                vm.random { openArchive(it) }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) { Icon(Icons.Filled.Shuffle, contentDescription = "무작위 열기") }

        ArchiveQuickSheetHost(
            quick = vm.quick,
            favorites = graph.favorites,
            snackbar = snackbar,
            onOpenDetail = onOpenArchive,
            onRead = { id, page ->
                val inList = state.items.filter { !it.isTankoubon }.map { it.arcid }
                graph.readerQueue.value = if (id in inList) inList else continueReading.map { it.arcid }
                onOpenReader(id, page)
            },
        )

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (confirmScan) {
        AlertDialog(
            onDismissRequest = { confirmScan = false },
            title = { Text(SCAN_QUICK_LABEL) },
            text = { Text(scanConfirmText(graph.serverScan.scanEndedRecently())) },
            confirmButton = {
                TextButton(onClick = { confirmScan = false; graph.serverScan.startScan(ScanKind.Quick) }) { Text("실행") }
            },
            dismissButton = { TextButton(onClick = { confirmScan = false }) { Text("취소") } },
        )
    }
}

private fun String.withCursorAtEnd() = TextFieldValue(this, TextRange(length))

/** One line about the server scan below the filters, until it is closed; nothing when no scan was asked for. */
@Composable
private fun ScanBanner(state: ServerScanController.ScanState, onDetails: () -> Unit, onShowNew: () -> Unit, onDismiss: () -> Unit) {
    val scan = state.scan
    val text = scanStatusText(scan)
    if (text == null || state.bannerDismissed) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            when {
                scan is Scan.Finished && scan.foundNew -> TextButton(onClick = onShowNew) { Text("보기") }
                scan is Scan.Running || scan is Scan.Failed -> TextButton(onClick = onDetails) { Text("자세히") }
            }
            if (scan !is Scan.Running) {
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "알림 닫기") }
            }
        }
    }
}

@Composable
private fun FilterRow(
    state: LibraryViewModel.UiState,
    categories: List<Category>,
    onQuery: (SearchQuery) -> Unit,
    onToggleFavorites: () -> Unit,
    onMinRating: (Int) -> Unit,
    listView: Boolean = false,
    onToggleView: () -> Unit = {},
    scanEnabled: Boolean = true,
    onScan: () -> Unit = {},
) {
    val q = state.query
    var categoryMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var ratingMenu by remember { mutableStateOf(false) }
    var customSortDialog by remember { mutableStateOf(false) }
    val selectedCategory = categories.firstOrNull { it.id == q.category }
    val sortLabel = SearchQuery.sortLabel(q.sortBy)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AssistChip(
            onClick = onToggleView,
            label = { Text(if (listView) "목록" else "격자") },
            leadingIcon = {
                Icon(if (listView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, contentDescription = "보기 방식 전환", Modifier.size(18.dp))
            },
        )
        Box {
            AssistChip(
                onClick = { categoryMenu = true },
                label = {
                    Text(
                        if (state.favoritesOnly) "즐겨찾기" else selectedCategory?.name ?: "전체 카테고리",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Folder, contentDescription = null, Modifier.size(18.dp)) },
                trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
            )
            DropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                DropdownMenuItem(text = { Text("전체") }, onClick = { onQuery(q.copy(category = "")); categoryMenu = false })
                categories.forEach { c ->
                    DropdownMenuItem(
                        text = { Text((if (c.pinned) "📌 " else "") + c.name + (if (c.id == q.category) " ✓" else "")) },
                        onClick = { onQuery(q.copy(category = c.id)); categoryMenu = false },
                    )
                }
            }
        }

        Box {
            AssistChip(
                onClick = { sortMenu = true },
                label = { Text(sortLabel + if (q.order == "desc") " ↓" else " ↑") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, Modifier.size(18.dp)) },
            )
            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                SearchQuery.SORT_OPTIONS.forEach { (key, label) ->
                    DropdownMenuItem(
                        text = { Text(if (key == q.sortBy) "✓ $label" else label) },
                        onClick = { onQuery(q.copy(sortBy = key)); sortMenu = false },
                    )
                }
                DropdownMenuItem(
                    text = { Text("다른 네임스페이스로 정렬…") },
                    onClick = { sortMenu = false; customSortDialog = true },
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(if (q.order == "desc") "오름차순으로" else "내림차순으로") },
                    onClick = { onQuery(q.copy(order = if (q.order == "desc") "asc" else "desc")); sortMenu = false },
                )
            }
        }

        FilterChip(
            selected = state.favoritesOnly,
            enabled = state.bookmarkCategoryId != null,
            onClick = onToggleFavorites,
            leadingIcon = { Icon(Icons.Filled.Favorite, contentDescription = null, Modifier.size(18.dp)) },
            label = { Text("즐겨찾기") },
        )

        Box {
            FilterChip(
                selected = q.hasRatingFilter,
                onClick = { ratingMenu = true },
                leadingIcon = { Icon(Icons.Filled.Star, contentDescription = null, Modifier.size(18.dp)) },
                label = { Text(if (q.hasRatingFilter) "${q.minRating}점 이상" else "평점") },
            )
            DropdownMenu(expanded = ratingMenu, onDismissRequest = { ratingMenu = false }) {
                DropdownMenuItem(text = { Text("평점 필터 끄기") }, onClick = { onMinRating(0); ratingMenu = false })
                (5 downTo 1).forEach { n ->
                    DropdownMenuItem(
                        text = { Text("★".repeat(n) + "  ${n}점 이상" + if (q.minRating == n) " ✓" else "") },
                        onClick = { onMinRating(n); ratingMenu = false },
                    )
                }
            }
        }

        FilterChip(selected = q.newOnly, onClick = { onQuery(q.copy(newOnly = !q.newOnly)) }, label = { Text("신규") })
        FilterChip(selected = q.untaggedOnly, onClick = { onQuery(q.copy(untaggedOnly = !q.untaggedOnly)) }, label = { Text("미태그") })
        FilterChip(selected = q.hideCompleted, onClick = { onQuery(q.copy(hideCompleted = !q.hideCompleted)) }, label = { Text("완독 숨김") })

        if (state.filtered > 0 || state.skipped > 0) {
            Text(
                "${state.filtered}개" + if (state.skipped > 0) " · ${state.skipped}개는 서버 응답 오류로 제외" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AssistChip(
            onClick = onScan,
            enabled = scanEnabled,
            label = { Text(SCAN_QUICK_LABEL) },
            leadingIcon = { Icon(Icons.Filled.Sync, contentDescription = null, Modifier.size(18.dp)) },
        )
    }

    if (customSortDialog) {
        var text by remember { mutableStateOf(if (SearchQuery.SORT_OPTIONS.none { it.first == q.sortBy }) q.sortBy else "") }
        AlertDialog(
            onDismissRequest = { customSortDialog = false },
            title = { Text("네임스페이스로 정렬") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("태그 네임스페이스 이름을 입력하면 그 값으로 정렬합니다 (예: character, language, parody).", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("네임스페이스") })
                }
            },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = { onQuery(q.copy(sortBy = text.trim().lowercase())); customSortDialog = false },
                ) { Text("정렬") }
            },
            dismissButton = { TextButton(onClick = { customSortDialog = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * "이어 읽기": unfinished archives from the local history, newest first. Tap resumes reading, long press opens the details
 * (the opposite of a tap, as on a library card), ⋮ opens the quick sheet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReadingRow(
    entries: List<ReadingProgress>,
    thumbnailUrl: (String) -> String,
    onOpen: (ReadingProgress) -> Unit,
    onLongPress: (ReadingProgress) -> Unit,
    onMenu: (ReadingProgress) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("이어 읽기", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("탭: 이어 읽기 · 길게: 상세", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            rowItems(entries, key = { it.arcid }) { e ->
                Box {
                    Column(
                        Modifier
                            .width(96.dp)
                            .clip(MaterialTheme.shapes.small)
                            // combinedClickable gives the long-press haptic itself (Compose Foundation 1.8+).
                            .combinedClickable(onClick = { onOpen(e) }, onLongClick = { onLongPress(e) }, onLongClickLabel = "상세 보기"),
                    ) {
                        Box {
                            AsyncImage(
                                model = thumbnailUrl(e.arcid),
                                contentDescription = e.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.width(96.dp).aspectRatio(0.7f).clip(MaterialTheme.shapes.small),
                            )
                            if (e.pageCount > 0) {
                                LinearProgressIndicator(
                                    progress = { ((e.page + 1).toFloat() / e.pageCount).coerceIn(0f, 1f) },
                                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                                )
                            }
                        }
                        Text(e.title.ifBlank { e.arcid }, style = MaterialTheme.typography.labelSmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                        if (e.pageCount > 0) {
                            Text("${e.page + 1} / ${e.pageCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // Outside the clickable column, so ⋮ and the entry's tap / long press never share a gesture.
                    IconButton(onClick = { onMenu(e) }, modifier = Modifier.align(Alignment.TopEnd).size(48.dp)) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "메뉴",
                            tint = Color.White,
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(3.dp).size(18.dp),
                        )
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}
