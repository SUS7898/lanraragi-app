package com.sus7898.lrrviewer.ui.settings

import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.ServerScanController
import com.sus7898.lrrviewer.data.api.LrrApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

/** Runs the constructor (and its init status load) for real (CLAUDE.md rule, TROUBLESHOOTING §I-1). */
class ServerScanViewModelInitTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `constructs and loads the status even without a server`() = main.runTest {
        val settings = MutableStateFlow(AppSettings())
        val controller = ServerScanController(LrrApi(OkHttpClient(), settings), settings, scope)
        val vm = main.track(ServerScanViewModel(controller))
        assertSame(controller.state, vm.state)
        // No server configured: every part fails on its own, the screen still gets a state.
        val s = withTimeout(5_000) { vm.state.first { !it.loadingStatus && it.infoError != null } }
        assertNotNull(s.untaggedError)
    }
}
