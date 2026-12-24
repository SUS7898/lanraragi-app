package com.sus7898.lrrviewer.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.TankoubonFull
import com.sus7898.lrrviewer.data.api.userMessage
import com.sus7898.lrrviewer.data.runCatchingCancellable
import com.sus7898.lrrviewer.ui.library.ArchiveQuickController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ArchiveDetailViewModel(
    private val api: LrrApi,
    private val progress: ReadingProgressRepository,
    private val favorites: FavoritesRepository,
    private val pageInfo: PageInfoRepository,
    settings: StateFlow<AppSettings>,
    val id: String,
    private val access: WriteAccess = WriteAccess(settings),
    /** The library card of this archive may be out of date (called when the screen is gone). */
    private val onClosed: (String) -> Unit = {},
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val error: String? = null,
        val archive: Archive? = null,
        val tank: TankoubonFull? = null,
        val tankArchives: List<Archive> = emptyList(),
        /** 0-based page from the local reading history, if any. */
        val localPage: Int? = null,
        val busy: Boolean = false,
        val message: String? = null,
        val favorite: Boolean = false,
        /** Server supports bookmarks (false on servers without `/api/categories/bookmark_link`). */
        val favoritesSupported: Boolean = true,
        /** The server takes changes from this app ([WriteAccess]). */
        val canEdit: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState(canEdit = access.allowed))
    val state = _state.asStateFlow()

    /** Long press on a book of a tankoubon, and "카테고리에 추가…" of an archive. */
    val quick = ArchiveQuickController(viewModelScope, api, favorites, progress, settings, access, onArchiveChanged = { fresh ->
        _state.update { s -> s.copy(tankArchives = s.tankArchives.map { if (it.arcid == fresh.arcid) fresh else it }) }
        onClosed(fresh.arcid) // the library may show this book too
    })

    /** Resumes of the screen so far. The screen forgets its own state while the reader is on top; this survives. */
    private var resumes = 0

    init {
        load()
        viewModelScope.launch {
            favorites.state.collect { f -> _state.update { it.copy(favorite = id in f.ids, favoritesSupported = f.supported) } }
        }
        viewModelScope.launch {
            access.changes.collect { can -> _state.update { it.copy(canEdit = can) } }
        }
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                if (id.startsWith("TANK_")) {
                    val (tank, archives) = api.tankoubon(id)
                    _state.update { it.copy(loading = false, tank = tank, tankArchives = archives) }
                } else {
                    val archive = api.metadata(id)
                    val local = progress.get(id)
                    _state.update { it.copy(loading = false, archive = archive, localPage = local?.page) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    /** Every resume after the first (back from the reader or from the background) re-reads the position; load() did the first. */
    fun onResumed() {
        if (resumes++ > 0) refreshProgress()
    }

    /** Re-reads the local position (cheap) after returning from the reader. */
    fun refreshProgress() {
        if (id.startsWith("TANK_")) return
        viewModelScope.launch {
            val local = runCatchingCancellable { progress.get(id) }.getOrNull()
            val server = runCatchingCancellable { api.metadata(id) }.getOrNull()
            _state.update { it.copy(localPage = local?.page, archive = server ?: it.archive) }
        }
    }

    /** 0-based page to resume from, or null when there is nothing to resume (unread or finished). */
    fun resumePage(): Int? {
        val s = _state.value
        val a = s.archive ?: return null
        val candidate = maxOf(s.localPage ?: -1, a.progress - 1)
        if (candidate <= 0) return null
        if (a.pagecount > 0 && candidate >= a.pagecount - 1) return null
        return candidate
    }

    /**
     * 🔑 Runs a change on the server. The screen keeps its scroll position: [block] puts the new value into the state itself
     * instead of loading everything again.
     */
    private fun edit(failure: String, block: suspend () -> Unit) {
        if (!access.allowed) {
            _state.update { it.copy(message = WriteAccess.NEEDS_KEY) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "$failure: ${e.userMessage()}") }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun toggleNew() = edit("신규 표시 변경 실패") {
        val new = !(_state.value.archive ?: return@edit).isnew
        if (new) api.setNew(id) else api.clearNew(id)
        _state.update { it.copy(archive = it.archive?.copy(isnew = new)) }
    }

    fun forceReextract() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            runCatchingCancellable { api.files(id, force = true) }
                .onSuccess {
                    // The page list (and therefore the cached page sizes) may change after a re-extraction.
                    runCatchingCancellable { pageInfo.clear(id) }
                    _state.update { it.copy(message = "서버에 재추출을 요청했습니다.") }
                }
                .onFailure { e -> _state.update { it.copy(message = e.userMessage()) } }
            _state.update { it.copy(busy = false) }
        }
    }

    /** 🔑 Adds/removes this archive in the server's bookmark category; [favorites] updates the heart. */
    fun toggleFavorite() = edit("즐겨찾기 변경 실패") { favorites.toggle(id) }

    /** 🔑 Stores [rating] (1..5, or null to clear) as a `rating:N` tag; title and summary are re-sent unchanged. */
    fun setRating(rating: Int?) = edit("평점 저장 실패") {
        api.setRating(id, rating)
        _state.update { s -> s.copy(archive = s.archive?.let { a -> a.copy(tags = Archive.tagsWithRating(a.tags, rating)) }) }
    }

    /** The line [shown] is gone from the screen; a newer one stays. */
    fun consumeMessage(shown: String) = _state.update { if (it.message == shown) it.copy(message = null) else it }

    override fun onCleared() = onClosed(id)
}
