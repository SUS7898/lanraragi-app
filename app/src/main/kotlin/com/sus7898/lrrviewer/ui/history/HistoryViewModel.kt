package com.sus7898.lrrviewer.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.ui.library.ArchiveQuickController
import kotlinx.coroutines.flow.StateFlow

/** History tab: owns the long-press quick sheet (the list itself comes straight from [ReadingProgressRepository.recent]). */
class HistoryViewModel(
    api: LrrApi,
    progress: ReadingProgressRepository,
    favorites: FavoritesRepository,
    settings: StateFlow<AppSettings>,
    access: WriteAccess = WriteAccess(settings),
) : ViewModel() {
    val quick = ArchiveQuickController(viewModelScope, api, favorites, progress, settings, access)
}
