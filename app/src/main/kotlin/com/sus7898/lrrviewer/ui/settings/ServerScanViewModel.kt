package com.sus7898.lrrviewer.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sus7898.lrrviewer.data.ServerScanController
import kotlinx.coroutines.launch

/** Thin screen model over the app-wide [ServerScanController]: reloads the status each time the screen opens. */
class ServerScanViewModel(val controller: ServerScanController) : ViewModel() {
    val state = controller.state

    init {
        viewModelScope.launch { controller.loadStatus() }
    }
}
