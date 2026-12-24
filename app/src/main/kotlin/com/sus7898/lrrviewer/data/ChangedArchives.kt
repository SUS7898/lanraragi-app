package com.sus7898.lrrviewer.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * Archives whose details or reader were closed since the library last looked: their cards may show an old progress, NEW mark
 * or rating. The reader reports only after its last page was sent, so the library does not read the old one back.
 */
class ChangedArchives {
    private val _ids = MutableStateFlow<Set<String>>(emptySet())
    val ids: StateFlow<Set<String>> = _ids.asStateFlow()

    fun add(arcid: String) {
        if (!arcid.startsWith("TANK_")) _ids.update { it + arcid }
    }

    /** The ids so far; the next call returns only newer ones. */
    fun take(): Set<String> = _ids.getAndUpdate { emptySet() }
}
