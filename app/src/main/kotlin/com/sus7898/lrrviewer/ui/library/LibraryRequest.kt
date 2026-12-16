package com.sus7898.lrrviewer.ui.library

/** A library change requested from another screen (detail tag tap, server scan); the library applies and clears it. */
sealed interface LibraryRequest {
    /** Search for [text] (a tag such as `artist:foo`, or any search string). */
    data class Search(val text: String) : LibraryRequest

    /** Show only the archives flagged NEW, e.g. after a server rescan; other filters and the search are reset. */
    data object NewOnly : LibraryRequest
}
