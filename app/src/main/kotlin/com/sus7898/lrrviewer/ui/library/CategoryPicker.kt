package com.sus7898.lrrviewer.ui.library

import com.sus7898.lrrviewer.data.CategorySort
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Category
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.userMessage
import com.sus7898.lrrviewer.data.sortCategories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * "카테고리에 추가…": the static categories of the server with a check mark where the archive is in (🔑 to change). Not
 * listed: dynamic categories (a saved search decides who is in) and the bookmark category, which the heart stands for.
 */
class CategoryPicker(
    private val scope: CoroutineScope,
    private val api: LrrApi,
    private val favorites: FavoritesRepository,
    private val access: WriteAccess,
    /** One line for the snackbar: a change that failed after the dialog was closed. */
    private val notify: (String) -> Unit,
    /** The complete category list, read or changed here. */
    private val onCategoriesChanged: (List<Category>) -> Unit = {},
) {
    data class PickerState(
        val arcid: String,
        val title: String,
        val loading: Boolean = true,
        val error: String? = null,
        val categories: List<Category> = emptyList(),
        /** Ids of the categories being changed. */
        val busy: Set<String> = emptySet(),
        val creating: Boolean = false,
        /** Why the last change was not made; shown in the dialog, which covers the snackbar. */
        val failure: String? = null,
    )

    private val _state = MutableStateFlow<PickerState?>(null)
    val state: StateFlow<PickerState?> = _state.asStateFlow()

    /** Every category in server order, dynamic ones and bookmarks too. */
    private var all: List<Category> = emptyList()
    private var loadJob: Job? = null

    /** Always read again: the membership may have changed on the other device. */
    fun open(arcid: String, title: String) {
        loadJob?.cancel()
        _state.value = PickerState(arcid, title)
        loadJob = scope.launch {
            try {
                val list = api.categories()
                favorites.refresh(list) // tells which one is the bookmark category
                publish(list)
                updateIfOpen(arcid) { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateIfOpen(arcid) { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    fun retry() {
        _state.value?.let { open(it.arcid, it.title) }
    }

    fun close() {
        loadJob?.cancel()
        _state.value = null
    }

    fun toggle(categoryId: String) {
        val s = _state.value ?: return
        val category = s.categories.firstOrNull { it.id == categoryId } ?: return
        if (categoryId in s.busy || blocked()) return
        scope.launch { setMember(s.arcid, categoryId, member = s.arcid !in category.archives) }
    }

    /**
     * Creates a static category with the open archive in it; a name that exists already is used as it is. [onDone] only when
     * that worked: until then the dialog keeps the typed name.
     */
    fun create(name: String, onDone: () -> Unit = {}) {
        val s = _state.value ?: return
        val wanted = name.trim()
        if (wanted.isEmpty() || s.creating || s.loading || blocked()) return
        scope.launch {
            updateIfOpen(s.arcid) { it.copy(creating = true, failure = null) }
            try {
                val existing = s.categories.firstOrNull { it.name == wanted }
                val id = existing?.id ?: api.createCategory(wanted).also { publish(all + Category(id = it, name = wanted)) }
                if (existing?.archives.orEmpty().contains(s.arcid) || setMember(s.arcid, id, member = true)) onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(s.arcid, "카테고리 만들기 실패: ${e.userMessage()}")
            } finally {
                updateIfOpen(s.arcid) { it.copy(creating = false) }
            }
        }
    }

    /** False when it failed. */
    private suspend fun setMember(arcid: String, categoryId: String, member: Boolean): Boolean {
        updateIfOpen(arcid) { it.copy(busy = it.busy + categoryId, failure = null) }
        try {
            if (member) api.addToCategory(categoryId, arcid) else api.removeFromCategory(categoryId, arcid)
            publish(all.map { c -> if (c.id != categoryId) c else c.copy(archives = if (member) (c.archives + arcid).distinct() else c.archives - arcid) })
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(arcid, "카테고리 변경 실패: ${e.userMessage()}")
            return false
        } finally {
            updateIfOpen(arcid) { it.copy(busy = it.busy - categoryId) }
        }
    }

    private fun publish(list: List<Category>) {
        all = list
        val bookmarks = favorites.state.value.categoryId
        val shown = sortCategories(list.filter { !it.isDynamic && it.id != bookmarks }, CategorySort.NAME)
        _state.update { it?.copy(categories = shown) }
        onCategoriesChanged(list)
    }

    private fun blocked(): Boolean {
        if (access.allowed) return false
        _state.update { it?.copy(failure = WriteAccess.NEEDS_KEY) }
        return true
    }

    private fun fail(arcid: String, line: String) {
        if (_state.value?.arcid == arcid) updateIfOpen(arcid) { it.copy(failure = line) } else notify(line)
    }

    private fun updateIfOpen(arcid: String, f: (PickerState) -> PickerState) =
        _state.update { s -> if (s != null && s.arcid == arcid) f(s) else s }
}
