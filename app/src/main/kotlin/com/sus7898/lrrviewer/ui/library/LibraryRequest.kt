package com.sus7898.lrrviewer.ui.library

/** A library change requested from another screen (detail tag tap, server scan); the library applies and clears it. */
sealed interface LibraryRequest {
    /**
     * Search the whole library for [text] (a tag such as `artist:foo`, or any search string): filters are reset, the sort
     * stays. [originArchiveId] = the detail screen it came from; Back from the results opens it again.
     */
    data class Search(val text: String, val originArchiveId: String? = null) : LibraryRequest

    /** Show only the archives flagged NEW, e.g. after a server rescan; other filters and the search are reset. */
    data object NewOnly : LibraryRequest
}
