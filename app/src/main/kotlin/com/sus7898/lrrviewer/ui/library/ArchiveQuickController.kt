package com.sus7898.lrrviewer.ui.library

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrException
import com.sus7898.lrrviewer.data.api.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State and actions of the quick sheet ([ArchiveQuickSheet]), shared by the library cards (long press), the
 * continue-reading row and the history tab (⋮) (docs/design/2026-12-continue-reading-long-press.md, 2026-12-bundle-a.md A1).
 * Plain class on the owner's scope (a ViewModel's `viewModelScope`) so it is testable without Android.
 */
class ArchiveQuickController(
    private val scope: CoroutineScope,
    private val api: LrrApi,
    private val favorites: FavoritesRepository,
    private val progress: ReadingProgressRepository,
    private val settings: StateFlow<AppSettings>,
    private val access: WriteAccess = WriteAccess(settings),
    /** A quick action changed [Archive] (stars, NEW): lets the owner update its list in place. */
    private val onArchiveChanged: (Archive) -> Unit = {},
) {
    data class QuickState(
        val arcid: String,
        /** From the archive when known, else from the history row. */
        val title: String,
        val archive: Archive? = null,
        /** Non-null when opened from the continue-reading row or the history tab (enables 완독 / 기록 삭제). */
        val progress: ReadingProgress? = null,
        val loading: Boolean = false,
        /** Metadata could not be read (deleted on the server, offline): the reduced sheet. */
        val error: String? = null,
        val busy: Boolean = false,
    )

    /** A snackbar line; [undoable] = offer "실행 취소" ([undo]). */
    data class Notice(val text: String, val undoable: Boolean = false, val id: Long = System.nanoTime())

    private val _state = MutableStateFlow<QuickState?>(null)
    val state: StateFlow<QuickState?> = _state.asStateFlow()

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    /** Metadata read for archives that were not in the caller's list; small LRU. */
    private val cache = object : LinkedHashMap<String, Archive>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Archive>?): Boolean = size > CACHE_SIZE
    }

    private var loadJob: Job? = null
    private var watchJob: Job? = null

    /**
     * The last "완독으로 표시" while its snackbar is up: [previous] for [undo], and the server progress to send once the
     * snackbar ends without undo ([consumeNotice]). Sending it earlier would make the reader reopen an undone book at the
     * last page (the start page is max(local, server)).
     */
    private data class PendingCompletion(val noticeId: Long, val arcid: String, val previous: ReadingProgress, val pageCount: Int)

    private var pending: PendingCompletion? = null

    private var serverTracksProgress: Boolean? = null

    val canEdit: Boolean get() = access.allowed

    /**
     * Opens the sheet for [arcid]. [known] = the archive from the caller's list (no request then); otherwise the metadata is
     * read once (cached). [row] = the history row when opened from the continue-reading row / history tab.
     */
    fun open(arcid: String, known: Archive? = null, row: ReadingProgress? = null) {
        loadJob?.cancel()
        watchJob?.cancel()
        val archive = known ?: synchronized(cache) { cache[arcid] }
        _state.value = QuickState(
            arcid = arcid,
            title = archive?.title?.ifBlank { archive.filename }?.ifBlank { null } ?: row?.title?.ifBlank { null } ?: arcid,
            archive = archive,
            progress = row,
            loading = archive == null,
        )
        if (archive == null) load(arcid)
        if (row != null) watch(arcid)
        if (!favorites.state.value.loaded) scope.launch { favorites.refresh() }
    }

    fun close() {
        loadJob?.cancel()
        watchJob?.cancel()
        _state.value = null
    }

    fun retry() {
        val s = _state.value ?: return
        _state.value = s.copy(loading = true, error = null)
        load(s.arcid)
    }

    private fun load(arcid: String) {
        loadJob = scope.launch {
            try {
                val a = api.metadata(arcid)
                synchronized(cache) { cache[arcid] = a }
                updateIfOpen(arcid) { it.copy(archive = a, title = a.title.ifBlank { a.filename }.ifBlank { it.title }, loading = false, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = if (e is LrrException.HttpError && (e.code == 404 || e.code == 400)) "서버에서 찾을 수 없음" else e.userMessage()
                updateIfOpen(arcid) { it.copy(loading = false, error = msg) }
            }
        }
    }

    /** Keeps the header in step with the history row (reader, sync); closes the sheet when the row is deleted. */
    private fun watch(arcid: String) {
        watchJob = scope.launch {
            progress.recent
                .map { rows -> rows.firstOrNull { it.arcid == arcid } }
                .distinctUntilChanged()
                .collect { row ->
                    if (row == null) {
                        if (_state.value?.arcid == arcid) close()
                    } else {
                        updateIfOpen(arcid) { it.copy(progress = row) }
                    }
                }
        }
    }

    private fun updateIfOpen(arcid: String, f: (QuickState) -> QuickState) =
        _state.update { s -> if (s != null && s.arcid == arcid) f(s) else s }

    // ------------------------------------------------------------------ server actions (🔑)

    private fun edit(failure: String, reload: Boolean, block: suspend (QuickState) -> Unit) {
        val s = _state.value ?: return
        if (!canEdit) {
            _notice.value = Notice(WriteAccess.NEEDS_KEY)
            return
        }
        scope.launch {
            updateIfOpen(s.arcid) { it.copy(busy = true) }
            try {
                block(s)
                if (reload) {
                    val fresh = attempt { api.metadata(s.arcid) }
                    if (fresh != null) {
                        synchronized(cache) { if (cache.containsKey(s.arcid)) cache[s.arcid] = fresh }
                        updateIfOpen(s.arcid) { it.copy(archive = fresh) }
                        onArchiveChanged(fresh)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = Notice("$failure: ${e.userMessage()}")
            } finally {
                updateIfOpen(s.arcid) { it.copy(busy = false) }
            }
        }
    }

    fun rate(rating: Int?) = edit("평점 저장 실패", reload = true) { api.setRating(it.arcid, rating) }

    fun toggleFavorite() = edit("즐겨찾기 변경 실패", reload = false) { favorites.toggle(it.arcid) }

    fun toggleNew() = edit("NEW 변경 실패", reload = true) { s ->
        val a = s.archive ?: return@edit
        if (a.isnew) api.clearNew(a.arcid) else api.setNew(a.arcid)
    }

    // ------------------------------------------------------------------ local history actions

    /**
     * Moves the history row to its last page so it leaves the continue-reading row. The snackbar offers "실행 취소"; when it
     * ends without undo and "서버에 읽기 진행률 저장" is on for a server that tracks progress, the server progress goes to the
     * last page too (never undone afterwards: server progress only moves forward).
     */
    fun markCompleted() {
        val s = _state.value ?: return
        val row = s.progress ?: return
        // An earlier completion whose snackbar is being replaced: it is final now.
        pending?.let { commitServerProgress(it) }
        pending = null
        scope.launch {
            try {
                val previous = progress.markCompleted(row.arcid, s.archive?.pagecount)
                if (previous == null) {
                    _notice.value = Notice("페이지 수를 몰라 완독으로 표시하지 못했습니다.")
                    return@launch
                }
                val count = previous.pageCount.takeIf { it > 0 } ?: s.archive?.pagecount ?: 0
                val notice = Notice("완독으로 표시함", undoable = true)
                pending = PendingCompletion(notice.id, row.arcid, previous, count)
                _notice.value = notice
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = Notice("완독 표시 실패: ${e.userMessage()}")
            }
        }
    }

    /** "실행 취소" from the snackbar of notice [noticeId]: restores the local row; the server was never told. */
    fun undo(noticeId: Long) {
        val p = pending?.takeIf { it.noticeId == noticeId } ?: return
        pending = null
        scope.launch {
            try {
                progress.restore(p.previous)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = Notice("되돌리지 못했습니다: ${e.userMessage()}")
            }
        }
    }

    private fun commitServerProgress(p: PendingCompletion) {
        if (p.pageCount <= 0 || !settings.value.syncProgress) return
        scope.launch {
            if (tracksProgress()) attempt { api.updateProgress(p.arcid, p.pageCount) }
        }
    }

    /** Removes the history row (with a sync tombstone) and closes the sheet; the snackbar confirms it. */
    fun removeProgress() {
        val s = _state.value ?: return
        close()
        scope.launch {
            try {
                progress.remove(s.arcid)
                _notice.value = Notice("기록에서 삭제함")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = Notice("기록 삭제 실패: ${e.userMessage()}")
            }
        }
    }

    /**
     * The snackbar of notice [noticeId] is gone — shown to the end, undone, or cancelled because the screen left. Called
     * from a `finally`, so the same line never comes back on return. Undo is no longer possible after this; a completion
     * that was not undone is now sent to the server.
     */
    fun consumeNotice(noticeId: Long) {
        _notice.update { if (it?.id == noticeId) null else it }
        val p = pending?.takeIf { it.noticeId == noticeId } ?: return
        pending = null
        commitServerProgress(p)
    }

    private suspend fun tracksProgress(): Boolean =
        serverTracksProgress ?: attempt { api.info().server_tracks_progress }?.also { serverTracksProgress = it } ?: false

    /** Like runCatching(...).getOrNull() but never swallows cancellation. */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val CACHE_SIZE = 50
    }
}
