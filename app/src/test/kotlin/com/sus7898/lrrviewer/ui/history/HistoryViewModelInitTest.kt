package com.sus7898.lrrviewer.ui.history

import com.sus7898.lrrviewer.MainDispatcherRule
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.LrrApi
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Runs the constructor for real (CLAUDE.md rule, TROUBLESHOOTING §I-1). */
class HistoryViewModelInitTest {
    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `constructs and starts with no sheet`() = main.runTest {
        val settings = MutableStateFlow(AppSettings())
        val api = LrrApi(OkHttpClient(), settings)
        val vm = main.track(HistoryViewModel(api, ReadingProgressRepository(FakeReadingProgressDao()), FavoritesRepository(api, settings), settings))
        assertNull(vm.quick.state.value)
        assertNull(vm.quick.notice.value)
    }
}
