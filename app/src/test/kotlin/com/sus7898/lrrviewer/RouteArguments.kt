package com.sus7898.lrrviewer

import androidx.lifecycle.SavedStateHandle
import com.sus7898.lrrviewer.ui.ArchiveRoute
import com.sus7898.lrrviewer.ui.PagesRoute
import com.sus7898.lrrviewer.ui.ReaderRoute
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames

/**
 * Argument names of every route in ui/AppRoot.kt that has any; add new ones here. Navigation puts them into the
 * SavedStateHandle of each ViewModel on that screen, so no ViewModel may use one as its own key (TROUBLESHOOTING K-12).
 */
@OptIn(ExperimentalSerializationApi::class)
val routeArgumentNames: Set<String> =
    listOf(ArchiveRoute.serializer(), ReaderRoute.serializer(), PagesRoute.serializer()).flatMap { it.descriptor.elementNames }.toSet()

/** What is left of a handle after process death: every key, route arguments included. */
fun SavedStateHandle.copyForRestore(): SavedStateHandle = SavedStateHandle(keys().associateWith { get<Any?>(it) })
