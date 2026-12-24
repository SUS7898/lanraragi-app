package com.sus7898.lrrviewer.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.NetworkMeter
import com.sus7898.lrrviewer.data.NextArchiveResolver
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.PageSize
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.continuousToggle
import com.sus7898.lrrviewer.data.isContinuous
import com.sus7898.lrrviewer.data.prefetchCount
import com.sus7898.lrrviewer.data.resumePage
import com.sus7898.lrrviewer.data.runCatchingCancellable
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.FilesResponse
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrException
import com.sus7898.lrrviewer.data.api.TocEntry
import com.sus7898.lrrviewer.data.api.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Streams an archive page by page: `/api/archives/:id/files` gives the page URL list, each
 * page is fetched on demand (and a few ahead) via Coil, so nothing is downloaded as a whole.
 */
class ReaderViewModel(
    private val deps: Deps,
    val arcId: String,
    /** Start page (0-based) for the first load, or -1 = where reading stopped (the later of local and server). */
    private val requestedPage: Int,
    /** Ids of the list this archive was opened from; continues there when no next volume is found ([NextArchiveResolver]). */
    private val queue: List<String> = emptyList(),
    /** Holds the current page, so a reader recreated after process death does not go back to [requestedPage]. */
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    /** Everything the reader needs from the app graph; keeps the ViewModel testable without the whole graph. */
    class Deps(
        val api: LrrApi,
        val progress: ReadingProgressRepository,
        val pageInfo: PageInfoRepository,
        val store: PageImageStore,
        val settings: StateFlow<AppSettings>,
        /** Outlives the ViewModel; used to flush progress from onCleared(). */
        val appScope: CoroutineScope,
        val network: NetworkMeter = NetworkMeter { false },
        val nextArchive: NextArchiveResolver = NextArchiveResolver(api),
        val access: WriteAccess = WriteAccess(settings),
        /** The reader of this archive is gone and its last page has been saved. */
        val onClosed: (String) -> Unit = {},
    )

    data class UiState(
        val loading: Boolean = true,
        val extracting: Boolean = false,
        val error: String? = null,
        val title: String = "",
        val pages: List<String> = emptyList(),
        val currentPage: Int = 0,
        val toc: List<TocEntry> = emptyList(),
        /** Per-archive reading mode; null means "use the global default". */
        val readingModeOverride: ReadingMode? = null,
        /** Pixel sizes of the pages read so far (webtoon layout/tiling, mode suggestion). */
        val pageSizes: Map<Int, PageSize> = emptyMap(),
        /** Pages whose file could not be read for its size; a webtoon row waits for the size and offers a retry. */
        val sizeFailures: Set<Int> = emptySet(),
        /** The archive to read after this one, looked up when the last pages come into view. */
        val nextArchive: Archive? = null,
        /** [nextArchive] is the next volume of this series, not just the next entry of the list. */
        val nextIsVolume: Boolean = false,
        /** The next archive is being looked up. */
        val nextPending: Boolean = false,
        /** Rating of this archive (`rating:N` tag); shown on the last page. */
        val rating: Int? = null,
        val thumbs: ThumbState = ThumbState.Idle,
        /** One-shot message for the snackbar (rating saved, thumbnail set, …). */
        val message: String? = null,
        val busy: Boolean = false,
    ) {
        val pageCount: Int get() = pages.size
        val nextLabel: String get() = if (nextIsVolume) "다음 권" else "다음 작품"
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    // Every property stays above init: members initialize in text order, and viewModelScope runs on Main.immediate,
    // so a launch in init starts on the spot and would read anything declared below it as null.
    private var archive: Archive? = null
    private var serverTracksProgress: Boolean? = null
    private var clearedNew = false
    private var progressJob: Job? = null
    private val prefetched = HashSet<Int>()
    private val sizeRequests = HashSet<Int>()
    private var nextLoaded = false

    /**
     * The page whose saving is complete (this device, and the server when it takes progress), null as soon as anything was
     * written or the page was turned after that ([progressChanged]). Only then may closing the reader skip the save.
     */
    private var savedPage: Int? = null

    /** Counts what outdates a running save: a save that was overtaken must not set [savedPage]. */
    private var progressChanges = 0
    private var localWriteFailed = false

    /** The page list has been shown once: later loads (refresh, retry) stay on the current page. */
    private var loadedOnce = false
    private val thumbnails = PageThumbnailSource(deps.api, deps.store, arcId)

    /** Override in use before switching to a continuous mode, so the toggle can go back to it. */
    private var overrideBeforeContinuous: ReadingMode? = null

    init {
        load()
        viewModelScope.launch { thumbnails.state.collect { t -> _state.update { it.copy(thumbs = t) } } }
    }

    fun load(force: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, extracting = false, error = null) }
            try {
                val metaDeferred = async { runCatching { deps.api.metadata(arcId) }.getOrNull() }
                val localDeferred = async { runCatching { deps.progress.get(arcId) }.getOrNull() }
                val sizesDeferred = async { runCatching { deps.pageInfo.cached(arcId) }.getOrDefault(emptyMap()) }
                var files = deps.api.files(arcId, force)
                archive = metaDeferred.await()
                val local = localDeferred.await()
                if (files.pages.isEmpty() && files.job >= 0) {
                    _state.update { it.copy(extracting = true) }
                    files = waitForExtraction(files.job)
                }
                val pages = deps.api.resolvePages(files.pages)
                if (pages.isEmpty()) {
                    throw LrrException.HttpError(200, "이 아카이브에서 이미지를 찾지 못했습니다. 서버에서 파일을 확인하거나 '서버 재추출'을 시도하세요.")
                }
                val start = resolveStartPage(pages.size, local?.page)
                if (pages.size != _state.value.pageCount) progressChanged() // the saved row has the old page count
                prefetched.clear()
                sizeRequests.clear()
                _state.update {
                    it.copy(
                        loading = false,
                        extracting = false,
                        title = archive?.title?.ifBlank { null } ?: archive?.filename.orEmpty(),
                        pages = pages,
                        currentPage = start,
                        toc = archive?.tocEntries.orEmpty(),
                        readingModeOverride = local?.readingModeOverride,
                        rating = archive?.rating,
                        pageSizes = sizesDeferred.await().filterKeys { k -> k in pages.indices },
                        sizeFailures = emptySet(),
                    )
                }
                loadedOnce = true
                saved[KEY_PAGE] = start
                prefetchAround(start)
                ensureSize(start)
                maybeLoadNext(start)
                // Last: on a bad network this request may be repeated for a while.
                tracksProgress()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, extracting = false, error = e.userMessage()) }
            }
        }
    }

    /** Older servers return `{job, pages: []}` while a background extraction runs; poll until done. */
    private suspend fun waitForExtraction(jobId: Int): FilesResponse {
        repeat(90) { attempt ->
            delay(1_000)
            val job = runCatching { deps.api.minionJob(jobId) }.getOrNull()
            if (job != null && (job.state == "finished" || job.state == "failed")) return deps.api.files(arcId)
            if (attempt % 3 == 2) {
                val f = deps.api.files(arcId)
                if (f.pages.isNotEmpty()) return f
            }
        }
        return deps.api.files(arcId)
    }

    private fun resolveStartPage(count: Int, localPage: Int?): Int {
        if (count <= 0) return 0
        // The requested page is where this reader was opened, not where it is now: using it again would show an old page
        // and save it over the newer progress 0.7 s later.
        val current = if (loadedOnce) _state.value.currentPage else saved.get<Int>(KEY_PAGE)
        if (current != null) return current.coerceIn(0, count - 1)
        if (requestedPage >= 0) return requestedPage.coerceIn(0, count - 1)
        return resumePage(count, localPage, archive?.progress ?: 0)
    }

    fun effectiveReadingMode(settings: AppSettings): ReadingMode = _state.value.readingModeOverride ?: settings.readingMode

    /** Sets (or clears with null) the reading mode for this archive only. */
    fun setReadingModeOverride(mode: ReadingMode?) {
        _state.update { it.copy(readingModeOverride = mode) }
        viewModelScope.launch {
            persistProgress(_state.value.currentPage) // make sure the row exists
            writeLocally { deps.progress.setReadingModeOverride(arcId, mode) }
        }
    }

    fun onPageChanged(index: Int) {
        if (index !in _state.value.pages.indices) return
        if (index == _state.value.currentPage && progressJob != null) return
        if (index != _state.value.currentPage) progressChanged()
        _state.update { it.copy(currentPage = index) }
        saved[KEY_PAGE] = index
        prefetchAround(index)
        maybeLoadNext(index)
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            delay(700)
            persistProgress(index)
        }
    }

    private fun progressChanged(): Int {
        savedPage = null
        return ++progressChanges
    }

    private suspend fun persistProgress(index: Int) {
        val s = _state.value
        if (s.pages.isEmpty()) return
        val change = progressChanged() // before the write: it counts even when the rest fails or is cancelled
        val savedHere = writeLocally { deps.progress.record(arcId, s.title, index, s.pageCount) }
        val settings = deps.settings.value
        if (settings.clearNewOnRead && archive?.isnew == true && !clearedNew) {
            clearedNew = true
            runCatchingCancellable { deps.api.clearNew(arcId) }
        }
        val done = when {
            !settings.syncProgress -> true
            tracksProgress() -> runCatchingCancellable { deps.api.updateProgress(arcId, index + 1) }.isSuccess
            else -> serverTracksProgress != null // null: the server did not say, so this page may still have to be sent
        }
        if (savedHere && done && change == progressChanges) savedPage = index
    }

    /** Whether the server stores progress. Asked again while unknown: one failed request must not end the saving for this book. */
    private suspend fun tracksProgress(): Boolean {
        serverTracksProgress?.let { return it }
        val server = deps.settings.value.serverUrl
        val info = runCatchingCancellable { deps.api.info() }.getOrNull() ?: return false
        deps.access.onServerInfo(server, info)
        serverTracksProgress = info.server_tracks_progress
        return info.server_tracks_progress
    }

    /**
     * False when [write] failed. A full disk or a damaged database must not close the book: an uncaught SQLiteException here
     * would end the process.
     */
    private suspend fun writeLocally(write: suspend () -> Unit): Boolean {
        try {
            write()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!localWriteFailed) {
                localWriteFailed = true
                _state.update { it.copy(message = "기기에 읽은 위치를 저장하지 못했습니다. 저장 공간을 확인하세요.") }
            }
            return false
        }
    }

    /** Warm the disk cache for the next few pages (and the previous one) without decoding bitmaps. */
    fun prefetchAround(index: Int) {
        val pages = _state.value.pages
        if (pages.isEmpty()) return
        val count = deps.settings.value.prefetchCount(deps.network.isMetered())
        val targets = (index + 1..index + count) + (index - 1)
        for (i in targets) {
            if (i !in pages.indices || !prefetched.add(i)) continue
            deps.store.enqueuePrefetch(pages[i])
        }
    }

    /** Reads the pixel size of page [index] once (downloading the page into the disk cache if needed). */
    fun ensureSize(index: Int) {
        val pages = _state.value.pages
        if (index !in pages.indices || index in _state.value.pageSizes || !sizeRequests.add(index)) return
        viewModelScope.launch {
            val size = runCatching { deps.pageInfo.size(arcId, index, pages[index]) }.getOrNull()
            if (size != null) {
                _state.update { it.copy(pageSizes = it.pageSizes + (index to size), sizeFailures = it.sizeFailures - index) }
            } else {
                sizeRequests.remove(index) // allow a retry later (network error)
                _state.update { it.copy(sizeFailures = it.sizeFailures + index) }
            }
        }
    }

    /** The disk cache keeps a broken download (an error page answered with 200), so reading the size again needs a new one. */
    fun retrySize(index: Int) {
        val url = _state.value.pages.getOrNull(index) ?: return
        deps.store.evict(url)
        _state.update { it.copy(sizeFailures = it.sizeFailures - index) }
        ensureSize(index)
    }

    /** Within the last three pages: look the next archive up once so the end card is ready. */
    private fun maybeLoadNext(index: Int) {
        val s = _state.value
        if (nextLoaded || s.pages.isEmpty() || index < s.pageCount - 3) return
        nextLoaded = true
        viewModelScope.launch {
            _state.update { it.copy(nextPending = true) }
            val next = deps.nextArchive.resolve(arcId, archive?.displayTitle, queue)
            _state.update { it.copy(nextArchive = next?.archive, nextIsVolume = next?.isVolume == true, nextPending = false) }
        }
    }

    override fun onCleared() {
        progressJob?.cancel()
        val index = _state.value.currentPage
        if (_state.value.pages.isEmpty()) return
        // Nothing left to save when the page was saved and nothing happened since. This reader may have been covered for a while (its
        // details, and from there the same book again), and its page is then the older one.
        if (savedPage == index) {
            deps.onClosed(arcId)
            return
        }
        deps.appScope.launch {
            try {
                persistProgress(index)
            } finally {
                deps.onClosed(arcId)
            }
        }
    }

    // ------------------------------------------------------------------ rating / page actions (🔑 where noted)

    val canEdit: Boolean get() = deps.access.allowed

    /** 🔑 Rates this archive from the reader (stored as the server tag `rating:N`). */
    fun setRating(rating: Int?) {
        if (!canEdit) { _state.update { it.copy(message = WriteAccess.NEEDS_KEY) }; return }
        val before = _state.value.rating
        _state.update { it.copy(rating = rating, busy = true) }
        viewModelScope.launch {
            runCatching { deps.api.setRating(arcId, rating) }
                .onSuccess { _state.update { it.copy(busy = false, message = rating?.let { r -> "평점 ${r}점을 저장했습니다." } ?: "평점을 지웠습니다.") } }
                .onFailure { e -> _state.update { it.copy(busy = false, rating = before, message = "평점 저장 실패: ${e.userMessage()}") } }
        }
    }

    /** 🔑 Makes page [index] (0-based) the archive cover and drops the stale cached thumbnail. */
    fun setAsThumbnail(index: Int) {
        if (!canEdit) { _state.update { it.copy(message = WriteAccess.NEEDS_KEY) }; return }
        viewModelScope.launch {
            runCatching { deps.api.setThumbnail(arcId, index + 1) }
                .onSuccess {
                    deps.store.evict(deps.api.thumbnailUrl(arcId))
                    _state.update { it.copy(message = "${index + 1}페이지를 썸네일로 지정했습니다.") }
                }
                .onFailure { e -> _state.update { it.copy(message = "썸네일 변경 실패: ${e.userMessage()}") } }
        }
    }

    fun showMessage(text: String) = _state.update { it.copy(message = text) }

    /** The line [shown] is gone from the screen; a newer one stays. */
    fun consumeMessage(shown: String) = _state.update { if (it.message == shown) it.copy(message = null) else it }

    // ------------------------------------------------------------------ page grid (shared with the overview screen)

    fun preparePageThumbnails() = thumbnails.prepare(viewModelScope)
    fun pageThumbnailUrl(index: Int): String = thumbnails.url(index, _state.value.pages)
    fun onThumbnailError(url: String) = thumbnails.onError(url)

    // ------------------------------------------------------------------ "연속 보기" toggle

    fun toggleContinuous() {
        val current = _state.value.readingModeOverride
        val default = deps.settings.value.readingMode
        val effective = current ?: default
        if (!effective.isContinuous) overrideBeforeContinuous = current
        setReadingModeOverride(continuousToggle(current, default, overrideBeforeContinuous))
    }

    companion object {
        /**
         * Not "page": navigation seeds the handle with the arguments of `ReaderRoute(id, page)`, so a new reader would find its
         * own route argument there and take it for a restored page (TROUBLESHOOTING K-12).
         */
        private const val KEY_PAGE = "reader_current_page"
    }
}
