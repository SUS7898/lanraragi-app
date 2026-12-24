package com.sus7898.lrrviewer.ui.reader

import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.ViewDay
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sus7898.lrrviewer.AppGraph
import com.sus7898.lrrviewer.ReaderKey
import com.sus7898.lrrviewer.ReaderKeyEvents
import com.sus7898.lrrviewer.data.ReaderBackground
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.isContinuous
import com.sus7898.lrrviewer.data.isHorizontalContinuous
import com.sus7898.lrrviewer.data.isRightToLeft
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.ui.common.ErrorView
import com.sus7898.lrrviewer.ui.common.RatingStars
import com.sus7898.lrrviewer.data.api.userMessage
import com.sus7898.lrrviewer.ui.common.findActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A page at least this many times taller than wide is treated as a webtoon strip (mode suggestion). */
private const val WEBTOON_SUGGEST_RATIO = 2.5f

/**
 * Reader host: system UI, hardware keys, chrome (top/bottom bars), sheets. Page rendering lives in PagedReader / WebtoonReader.
 * [startWithMenus] = false when the reader follows another one ("다음 작품"): reading goes on without the bars.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    graph: AppGraph,
    arcId: String,
    startPage: Int,
    startWithMenus: Boolean,
    onBack: () -> Unit,
    onOpenNext: (String) -> Unit,
    onOpenDetail: () -> Unit,
) {
    val vm: ReaderViewModel = viewModel(key = "reader_$arcId") {
        ReaderViewModel(graph.readerDeps, arcId, startPage, graph.readerQueue.value, createSavedStateHandle())
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by graph.settingsState.collectAsStateWithLifecycle()
    val network by graph.networkStatus.collectAsStateWithLifecycle()
    val readingMode = state.readingModeOverride ?: settings.readingMode
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var chromeVisible by rememberSaveable { mutableStateOf(startWithMenus) }
    /** The first page turn hides the menus once; after that they are shown and hidden by the user only. */
    var menusLeft by rememberSaveable { mutableStateOf(false) }
    /** The user tried to go on from the last page ([endAction]); until another page is shown. */
    var endRequested by remember { mutableStateOf(false) }
    var endDismissed by rememberSaveable { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var orientationLocked by rememberSaveable { mutableStateOf(false) }
    var webtoonSuggested by rememberSaveable { mutableStateOf(false) }
    /** 0-based page whose long-press menu is open. */
    var pageMenu by remember { mutableStateOf<Int?>(null) }
    var showGrid by remember { mutableStateOf(false) }
    /** Webtoon auto-scroll is on; it runs only while the menus are hidden (tapping the middle pauses it). */
    var autoScrolling by rememberSaveable { mutableStateOf(false) }
    /** Page index to show (paged modes) or scroll to (webtoon). */
    val jumpEvents = remember { MutableSharedFlow<Int>(extraBufferCapacity = 8) }
    /** Continuous modes: scroll by most of a screen. */
    val scrollEvents = remember { MutableSharedFlow<PageStep>(extraBufferCapacity = 8) }
    /** Paged modes: move one pager slot. With two-page spreads a slot holds two pages, so "page + 1" is not enough. */
    val stepEvents = remember { MutableSharedFlow<PageStep>(extraBufferCapacity = 8) }
    /** Continuous modes: mouse wheel in notches, positive = forward. */
    val wheelScroll = remember { MutableSharedFlow<Float>(extraBufferCapacity = 32) }

    // --- system UI -----------------------------------------------------------------------
    LaunchedEffect(chromeVisible) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chromeVisible) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    // One reader session: enter/exit are ref-counted (ReaderKeyEvents) so that when "next archive" cross-fades from one
    // reader to the next, the old reader's disposal does not undo the window state the new one just set up.
    var sessionId by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        sessionId = ReaderKeyEvents.enterReader()
        val window = activity?.window
        // In touch mode Android spends the next arrow/Space/Enter/Page key on giving a view focus, and that key never reaches
        // dispatchKeyEvent. Any touch or mouse click re-enters touch mode, so one key after each would be lost. With nothing
        // able to take focus in the window the key goes through; the reader handles keys in the Activity and needs no view focus.
        (window?.decorView as? ViewGroup)?.run {
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            clearFocus()
        }
        // Draw into the display cutout (punch-hole) area while reading instead of leaving a black band.
        window?.attributes = window?.attributes?.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        onDispose {
            if (ReaderKeyEvents.exitReader()) {
                (window?.decorView as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                window?.let { w ->
                    WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
                    w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    w.attributes = w.attributes.apply {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                        screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
    // Per-setting window state: always written (also the "off" value); the session effect above restores on the last exit.
    LaunchedEffect(settings.readerBrightness) {
        val window = activity?.window ?: return@LaunchedEffect
        window.attributes = window.attributes.apply {
            screenBrightness = if (settings.readerBrightness in 1..100) settings.readerBrightness / 100f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
    LaunchedEffect(settings.keepScreenOn) {
        val window = activity?.window ?: return@LaunchedEffect
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    LaunchedEffect(settings.volumeKeyNavigation) { ReaderKeyEvents.volumeKeys = settings.volumeKeyNavigation }
    LaunchedEffect(orientationLocked) {
        activity?.requestedOrientation =
            if (orientationLocked) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    // --- webtoon suggestion (P1-2): a very tall first page in a paged mode -----------------
    val startSize = state.pageSizes[state.currentPage]
    LaunchedEffect(startSize, readingMode, state.readingModeOverride) {
        val s = startSize ?: return@LaunchedEffect
        if (webtoonSuggested || readingMode == ReadingMode.WEBTOON || state.readingModeOverride != null) return@LaunchedEffect
        if (s.width <= 0 || s.height < s.width * WEBTOON_SUGGEST_RATIO) return@LaunchedEffect
        webtoonSuggested = true
        val result = snackbar.showSnackbar("세로로 긴 페이지입니다. 이 작품을 웹툰 모드로 볼까요?", actionLabel = "웹툰 모드", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.setReadingModeOverride(ReadingMode.WEBTOON)
    }

    LaunchedEffect(state.message) {
        val text = state.message ?: return@LaunchedEffect
        // In finally: opening the details mid-snackbar must not show the same line again on return (TROUBLESHOOTING K-6).
        try {
            snackbar.showSnackbar(text)
        } finally {
            vm.consumeMessage(text)
        }
    }

    val atEnd = state.pageCount > 0 && state.currentPage >= state.pageCount - 1
    LaunchedEffect(atEnd) { if (!atEnd) endRequested = false }

    // --- navigation ----------------------------------------------------------------------
    /** Next/previous for taps, keys and the wheel: a page in paged modes, most of a screen in the continuous ones. */
    fun navigate(forward: Boolean, source: StepSource = StepSource.PRESS) {
        val s = vm.state.value
        val mode = s.readingModeOverride ?: graph.settingsState.value.readingMode
        val step = PageStep(forward, source)
        if (mode.isContinuous) scrollEvents.tryEmit(step) else stepEvents.tryEmit(step)
    }

    /** The readers report a turn or scroll forward by the user: the menus make way for the page, once per opened book. */
    fun onForward() {
        if (menusLeft) return
        menusLeft = true
        chromeVisible = false
    }

    /** A step past the last page (or before the first one, in the paged modes). */
    fun onPastEdge(step: PageStep) {
        if (!step.forward) {
            if (step.source != StepSource.REPEAT) chromeVisible = true
            return
        }
        val s = vm.state.value
        val next = s.nextArchive
        val hint = if (next != null) "한 번 더 넘기면 ${s.nextLabel}: ${next.displayTitle}" else "마지막 페이지입니다."
        when (endAction(step.source, endRequested, endDismissed, hasNext = next != null, nextPending = s.nextPending)) {
            EndAction.NOTHING -> Unit
            EndAction.SHOW_CARD -> {
                endRequested = true
                if (chromeVisible) vm.showMessage(hint) // the card is there already, with the menus
            }
            EndAction.HINT -> {
                endRequested = true
                vm.showMessage(hint)
            }
            EndAction.WAIT -> vm.showMessage("다음 작품을 찾는 중입니다…")
            EndAction.OPEN_NEXT -> if (next != null) onOpenNext(next.arcid)
            EndAction.SHOW_MENU -> chromeVisible = true
        }
    }

    /** False during the fade-out of a closed reader: its collectors still run, but a key or the wheel must not turn its pages. */
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun takesInput() = sessionId == ReaderKeyEvents.currentSession && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    LaunchedEffect(Unit) {
        ReaderKeyEvents.events.collect { (key, repeat) ->
            if (!takesInput()) return@collect
            val s = vm.state.value
            val mode = s.readingModeOverride ?: graph.settingsState.value.readingMode
            val source = if (repeat) StepSource.REPEAT else StepSource.PRESS
            when (key) {
                ReaderKey.NEXT -> navigate(forward = true, source)
                ReaderKey.PREVIOUS -> navigate(forward = false, source)
                ReaderKey.FIRST -> if (s.pageCount > 0) jumpEvents.tryEmit(0)
                ReaderKey.LAST -> if (s.pageCount > 0) jumpEvents.tryEmit(s.pageCount - 1)
                ReaderKey.TOGGLE_MENU -> chromeVisible = !chromeVisible
                ReaderKey.PAGE_GRID -> { showGrid = !showGrid; if (showGrid) vm.preparePageThumbnails() }
                ReaderKey.TOGGLE_CONTINUOUS -> vm.toggleContinuous()
                ReaderKey.PLAY_PAUSE -> if (mode == ReadingMode.WEBTOON) {
                    autoScrolling = !autoScrolling
                    if (autoScrolling) chromeVisible = false
                }
                ReaderKey.EXIT -> onBack()
            }
        }
    }

    // Wheel / two-finger scroll: pages in the page-flip modes, a direct scroll in the continuous ones.
    LaunchedEffect(Unit) {
        var lastWheelAt = 0L
        ReaderKeyEvents.wheelEvents.collect { wheel ->
            if (!takesInput()) return@collect
            val mode = vm.state.value.readingModeOverride ?: graph.settingsState.value.readingMode
            // A sideways scroll follows the hand: to the right is towards the previous page in right-to-left modes.
            val forward = if (wheel.horizontal && mode.isRightToLeft) -wheel.notches else wheel.notches
            when {
                mode == ReadingMode.WEBTOON -> if (!wheel.horizontal) wheelScroll.tryEmit(forward)
                mode.isHorizontalContinuous -> wheelScroll.tryEmit(forward)
                else -> {
                    val now = System.currentTimeMillis()
                    // A touchpad sends a burst of small deltas: one page per gesture.
                    if (now - lastWheelAt > WHEEL_GESTURE_MS) navigate(forward = forward > 0, StepSource.PULL)
                    lastWheelAt = now
                }
            }
        }
    }

    fun onZoneTap(zone: TapZone) {
        val readingMode = vm.state.value.readingModeOverride ?: graph.settingsState.value.readingMode
        if (!graph.settingsState.value.tapNavigation || zone == TapZone.CENTER) {
            chromeVisible = !chromeVisible
            return
        }
        val forward = when (zone) {
            TapZone.LEFT -> readingMode.isRightToLeft
            TapZone.RIGHT -> !readingMode.isRightToLeft
            TapZone.TOP -> false
            TapZone.BOTTOM -> true
            TapZone.CENTER -> true
        }
        navigate(forward)
    }

    val background = when (settings.background) {
        ReaderBackground.BLACK -> Color.Black
        ReaderBackground.WHITE -> Color.White
        ReaderBackground.GRAY -> Color(0xFF2B2B2B)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(background)
            // Mouse / touchpad (Rii mini keyboard, DeX): right click toggles the menus. The wheel comes through MainActivity.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            chromeVisible = !chromeVisible
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            },
    ) {
        Box(Modifier.fillMaxSize().readerColorFilter(settings.colorFilter)) {
            when {
                state.loading -> ReaderLoading(network.loadingText(if (state.extracting) "서버에서 아카이브 압축을 푸는 중…" else "불러오는 중…"))
                state.error != null -> Column(Modifier.fillMaxSize()) {
                    ErrorView(state.error!!, modifier = Modifier.weight(1f), onRetry = { vm.load() })
                    TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 32.dp)) { Text("돌아가기") }
                }
                readingMode.isHorizontalContinuous -> HorizontalStripReader(
                    pages = state.pages,
                    pageSizes = state.pageSizes,
                    initialPage = state.currentPage,
                    rightToLeft = readingMode.isRightToLeft,
                    gapDp = settings.webtoonGapDp,
                    jumpEvents = jumpEvents,
                    scrollEvents = scrollEvents,
                    wheelEvents = wheelScroll,
                    onNeedSize = vm::ensureSize,
                    onPageChanged = vm::onPageChanged,
                    onTap = ::onZoneTap,
                    onLongPress = { pageMenu = it },
                    onPastEdge = ::onPastEdge,
                    onForward = ::onForward,
                )
                readingMode == ReadingMode.WEBTOON -> WebtoonReader(
                    pages = state.pages,
                    pageSizes = state.pageSizes,
                    store = graph.pageStore,
                    initialPage = state.currentPage,
                    jumpEvents = jumpEvents,
                    scrollEvents = scrollEvents,
                    wheelEvents = wheelScroll,
                    onNeedSize = vm::ensureSize,
                    sizeFailures = state.sizeFailures,
                    onRetrySize = vm::retrySize,
                    onPageChanged = vm::onPageChanged,
                    onTap = ::onZoneTap,
                    onLongPress = { pageMenu = it },
                    gapDp = settings.webtoonGapDp,
                    autoScroll = autoScrolling && !chromeVisible,
                    autoScrollSpeed = settings.autoScrollSpeed,
                    onAutoScrollEnd = { autoScrolling = false; chromeVisible = true },
                    onPastEdge = ::onPastEdge,
                    onForward = ::onForward,
                )
                else -> PagedReader(
                    pages = state.pages,
                    pageSizes = state.pageSizes,
                    initialPage = state.currentPage,
                    mode = readingMode,
                    fitMode = settings.fitMode,
                    twoPageLandscape = settings.spreadInLandscape,
                    coverAlone = settings.spreadCoverAlone,
                    jumpEvents = jumpEvents,
                    onNeedSize = vm::ensureSize,
                    onPageChanged = vm::onPageChanged,
                    onTap = ::onZoneTap,
                    animatePageTurn = settings.animatePageTurn,
                    stepEvents = stepEvents,
                    onPastEdge = ::onPastEdge,
                    onForward = ::onForward,
                    onLongPress = { pageMenu = it },
                )
            }
        }

        if (!chromeVisible && settings.showPageNumber && state.pageCount > 0) {
            Text(
                "${state.currentPage + 1} / ${state.pageCount}",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .background(Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }

        // Last page: rate the archive and/or continue with the next one (P1-4). Not over the page by itself: with the menus,
        // or once the user tries to go on.
        val next = state.nextArchive
        val endCardVisible = atEnd && !endDismissed && (chromeVisible || endRequested)
        // The second "next" tap may land on the stars or ✕ of the card the first one brought up. Until then the card swallows it.
        var endCardReady by remember { mutableStateOf(false) }
        LaunchedEffect(endCardVisible) {
            endCardReady = false
            if (endCardVisible) {
                delay(END_CARD_GUARD_MS)
                endCardReady = true
            }
        }
        AnimatedVisibility(
            visible = endCardVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (chromeVisible) 132.dp else 40.dp)
                .padding(horizontal = 16.dp),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EndRatingCard(
                    rating = state.rating,
                    ready = endCardReady,
                    enabled = vm.canEdit && !state.busy,
                    onRate = vm::setRating,
                    onDismiss = { endDismissed = true },
                )
                if (next != null) NextArchiveCard(next, state.nextLabel, graph.api.thumbnailUrl(next.arcid)) { onOpenNext(next.arcid) }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            state.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = state.title.isNotEmpty(), onClickLabel = "상세 보기", onClick = onOpenDetail)
                                .padding(vertical = 4.dp),
                        )
                        if (state.pageCount > 0) {
                            Text(
                                "${state.currentPage + 1} / ${state.pageCount}" +
                                    (state.readingModeOverride?.let { " · ${it.label} (이 작품)" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
                },
                actions = {
                    IconButton(onClick = { orientationLocked = !orientationLocked }) {
                        Icon(
                            if (orientationLocked) Icons.Filled.ScreenLockRotation else Icons.Filled.ScreenRotation,
                            contentDescription = if (orientationLocked) "회전 잠금 해제" else "회전 잠금",
                        )
                    }
                    IconButton(onClick = { vm.load() }) { Icon(Icons.Filled.Refresh, contentDescription = "새로고침") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.65f),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
            )
        }

        AnimatedVisibility(
            visible = chromeVisible && state.pageCount > 0,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
        ) {
            ReaderBottomBar(
                currentPage = state.currentPage,
                pageCount = state.pageCount,
                mode = readingMode,
                hasToc = state.toc.isNotEmpty(),
                onJump = { p -> jumpEvents.tryEmit(p.coerceIn(0, state.pageCount - 1)) },
                onSettings = { showSettings = true },
                onToc = { showToc = true },
                onGrid = { showGrid = true; vm.preparePageThumbnails() },
                showAutoScroll = readingMode == ReadingMode.WEBTOON,
                onToggleContinuous = vm::toggleContinuous,
                autoScrolling = autoScrolling,
                onToggleAutoScroll = {
                    autoScrolling = !autoScrolling
                    if (autoScrolling) chromeVisible = false
                },
                // This archive only; the settings sheet changes the global default.
                modeOverride = state.readingModeOverride,
                defaultMode = settings.readingMode,
                onPickMode = vm::setReadingModeOverride,
            )
        }

        SnackbarHost(
            snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 72.dp),
        )
    }

    if (showSettings) {
        ReaderSettingsSheet(
            settings = settings,
            readingModeOverride = state.readingModeOverride,
            onChange = { transform -> scope.launch { graph.settings.edit(transform) } },
            onOverrideChange = vm::setReadingModeOverride,
            onDismiss = { showSettings = false },
        )
    }
    pageMenu?.let { index ->
        PageMenuSheet(
            page1 = index + 1,
            canSave = graph.pageExport.canSave,
            canEdit = vm.canEdit,
            onShare = {
                pageMenu = null
                scope.launch {
                    runCatching { graph.pageExport.shareIntent(state.pages[index], state.title, index + 1) }
                        .onSuccess { context.startActivity(it) }
                        .onFailure { vm.showMessage("공유 실패: ${it.userMessage()}") }
                }
            },
            onSave = {
                pageMenu = null
                scope.launch {
                    runCatching { graph.pageExport.save(state.pages[index], state.title, index + 1) }
                        .onSuccess { vm.showMessage(it) }
                        .onFailure { vm.showMessage("저장 실패: ${it.userMessage()}") }
                }
            },
            onSetThumbnail = { pageMenu = null; vm.setAsThumbnail(index) },
            onDismiss = { pageMenu = null },
        )
    }
    if (showGrid) {
        PageGridSheet(
            pageCount = state.pageCount,
            currentPage = state.currentPage,
            thumbs = state.thumbs,
            urlFor = vm::pageThumbnailUrl,
            onThumbError = vm::onThumbnailError,
            onJump = { p -> jumpEvents.tryEmit(p); showGrid = false },
            onDismiss = { showGrid = false },
        )
    }
    if (showToc) {
        TocSheet(
            toc = state.toc,
            currentPage = state.currentPage,
            onJump = { page1 ->
                jumpEvents.tryEmit((page1 - 1).coerceIn(0, (state.pageCount - 1).coerceAtLeast(0)))
                showToc = false
            },
            onDismiss = { showToc = false },
        )
    }
}

/** The next archive on the last page ([label] = "다음 권" / "다음 작품"); tapping it replaces this reader. */
@Composable
private fun NextArchiveCard(next: Archive, label: String, thumbnailUrl: String, onOpen: () -> Unit) {
    Card(onClick = onOpen) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AsyncImage(
                model = thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 44.dp, height = 62.dp).clip(MaterialTheme.shapes.small),
            )
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(next.displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (next.pagecount > 0) Text("${next.pagecount}p", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = onOpen) { Text("읽기") }
        }
    }
}

@Composable
private fun ReaderLoading(message: String) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(color = Color.White)
        Spacer(Modifier.height(12.dp))
        Text(message, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ReaderBottomBar(
    currentPage: Int,
    pageCount: Int,
    mode: ReadingMode,
    hasToc: Boolean,
    onJump: (Int) -> Unit,
    onSettings: () -> Unit,
    onToc: () -> Unit,
    onGrid: () -> Unit,
    modeOverride: ReadingMode?,
    defaultMode: ReadingMode,
    /** null = follow the default. */
    onPickMode: (ReadingMode?) -> Unit,
    showAutoScroll: Boolean = false,
    onToggleContinuous: () -> Unit = {},
    autoScrolling: Boolean = false,
    onToggleAutoScroll: () -> Unit = {},
) {
    Surface(color = Color.Black.copy(alpha = 0.65f), contentColor = Color.White, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${currentPage + 1}", modifier = Modifier.widthIn(min = 36.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                Box(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalLayoutDirection provides if (mode.isRightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        var sliderPos by remember(currentPage) { mutableFloatStateOf(currentPage.toFloat()) }
                        Slider(
                            value = sliderPos,
                            onValueChange = { sliderPos = it },
                            onValueChangeFinished = { onJump(sliderPos.roundToInt()) },
                            valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                            enabled = pageCount > 1,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Text("$pageCount", modifier = Modifier.widthIn(min = 36.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Box {
                    var modeMenu by remember { mutableStateOf(false) }
                    IconButton(onClick = { modeMenu = true }) { Icon(Icons.Filled.SwapHoriz, contentDescription = "이 작품의 읽기 방향 전환: ${mode.label}") }
                    DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                        val choices = listOf<ReadingMode?>(null) + ReadingMode.entries
                        choices.forEach { choice ->
                            val text = choice?.label ?: "기본값 따름 (${defaultMode.label})"
                            DropdownMenuItem(
                                text = { Text(if (choice == modeOverride) "✓ $text" else text) },
                                onClick = { modeMenu = false; onPickMode(choice) },
                            )
                        }
                    }
                }
                if (showAutoScroll) {
                    IconButton(onClick = onToggleAutoScroll) {
                        Icon(if (autoScrolling) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (autoScrolling) "자동 스크롤 끄기" else "자동 스크롤")
                    }
                }
                IconButton(onClick = onToggleContinuous) {
                    Icon(
                        if (mode.isContinuous) Icons.Filled.ViewCarousel else Icons.Filled.ViewDay,
                        contentDescription = if (mode.isContinuous) "한 장씩 넘겨 보기" else "연속으로 보기 (웹툰처럼 끌어서)",
                    )
                }
                IconButton(onClick = onGrid) { Icon(Icons.Filled.GridView, contentDescription = "전체 페이지") }
                IconButton(onClick = onToc, enabled = hasToc) { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "목차") }
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Tune, contentDescription = "뷰어 설정") }
            }
        }
    }
}

/**
 * Last-page rating card (stars write the server tag `rating:N`); ✕ closes the whole end card for this reader. While not
 * [ready] both ignore taps, and the card still keeps them from the page below.
 */
@Composable
private fun EndRatingCard(rating: Int?, ready: Boolean, enabled: Boolean, onRate: (Int?) -> Unit, onDismiss: () -> Unit) {
    Card {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("다 읽었어요 · 평점", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss, enabled = ready) { Icon(Icons.Filled.Close, contentDescription = "끝 카드 닫기") }
            }
            RatingStars(rating = rating, enabled = enabled && ready, onRate = onRate, size = 40.dp)
        }
    }
}

/** Long-press menu of a page: share, save to the gallery, use as the archive cover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageMenuSheet(
    page1: Int,
    canSave: Boolean,
    canEdit: Boolean,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onSetThumbnail: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 32.dp)) {
            Text("${page1}페이지", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            ListItem(
                headlineContent = { Text("공유") },
                leadingContent = { Icon(Icons.Filled.Share, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onShare),
            )
            ListItem(
                headlineContent = { Text("기기에 저장") },
                supportingContent = { Text(if (canSave) "사진 › Pictures/LRR Viewer" else "Android 10 이상에서 지원") },
                leadingContent = { Icon(Icons.Filled.Save, contentDescription = null) },
                modifier = Modifier.clickable(enabled = canSave, onClick = onSave),
            )
            ListItem(
                headlineContent = { Text("이 페이지를 썸네일로 지정") },
                supportingContent = { Text(if (canEdit) "서버의 표지 이미지를 바꿉니다" else "API 키가 필요합니다") },
                leadingContent = { Icon(Icons.Filled.Image, contentDescription = null) },
                modifier = Modifier.clickable(enabled = canEdit, onClick = onSetThumbnail),
            )
        }
    }
}

/** Grid of all pages (server page thumbnails, or the page images when the server has none); tap jumps. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageGridSheet(
    pageCount: Int,
    currentPage: Int,
    thumbs: ThumbState,
    urlFor: (Int) -> String,
    onThumbError: (String) -> Unit,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxHeight(0.85f)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("전체 페이지", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (thumbs == ThumbState.Generating) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("서버에서 썸네일 만드는 중…", style = MaterialTheme.typography.labelSmall)
                }
            }
            if (thumbs == ThumbState.Generating || thumbs == ThumbState.Idle) return@Column
            PageThumbnailGrid(
                pageCount = pageCount,
                currentPage = currentPage,
                urlFor = urlFor,
                onThumbError = onThumbError,
                onTap = onJump,
            )
        }
    }
}
