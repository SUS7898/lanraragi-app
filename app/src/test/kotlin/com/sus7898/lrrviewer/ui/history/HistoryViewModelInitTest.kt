package com.sus7898.lrrviewer.ui.history

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.FakeReadingProgressDao
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.api.LrrApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Runs the constructor for real (CLAUDE.md rule, TROUBLESHOOTING §I-1). */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelInitTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `constructs and starts with no sheet`() {
        val settings = MutableStateFlow(AppSettings())
        val api = LrrApi(OkHttpClient(), settings)
        val vm = HistoryViewModel(api, ReadingProgressRepository(FakeReadingProgressDao()), FavoritesRepository(api, settings), settings)
        assertNull(vm.quick.state.value)
        assertNull(vm.quick.notice.value)
    }
}
