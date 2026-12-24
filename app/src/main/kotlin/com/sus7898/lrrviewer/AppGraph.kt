package com.sus7898.lrrviewer

import android.app.Application
import android.content.Context
import android.os.SystemClock
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ConnectivityChecker
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.sus7898.lrrviewer.data.AndroidNetworkMeter
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.CategoryOrderRepository
import com.sus7898.lrrviewer.data.ChangedArchives
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.NetworkMeter
import com.sus7898.lrrviewer.data.NetworkStatus
import com.sus7898.lrrviewer.data.NetworkStatusTracker
import com.sus7898.lrrviewer.data.PageExport
import com.sus7898.lrrviewer.data.PageImageStore
import com.sus7898.lrrviewer.data.PageInfoRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.ReadingProgressRepository
import com.sus7898.lrrviewer.data.RetryInterceptor
import com.sus7898.lrrviewer.data.SecureStore
import com.sus7898.lrrviewer.data.ServerScanController
import com.sus7898.lrrviewer.data.SettingsRepository
import com.sus7898.lrrviewer.data.SingleFlightInterceptor
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrAuthInterceptor
import com.sus7898.lrrviewer.data.api.ServerGuardInterceptor
import com.sus7898.lrrviewer.data.db.AppDatabase
import com.sus7898.lrrviewer.data.holdsUpdateDownload
import com.sus7898.lrrviewer.data.sync.SyncManager
import com.sus7898.lrrviewer.ui.library.LibraryRequest
import com.sus7898.lrrviewer.ui.reader.ReaderViewModel
import com.sus7898.lrrviewer.update.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit

/**
 * Hand-rolled dependency graph (small app, no DI framework). Screens obtain their ViewModels
 * through `viewModel { ... }` and pass only the dependencies each ViewModel needs.
 */
class AppGraph(private val app: Application) {

    val appContext: Context get() = app

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val secure = SecureStore()
    val settings = SettingsRepository(app, secure)

    /** Always-current settings snapshot for synchronous consumers (interceptor, URL builders). */
    val settingsState: StateFlow<AppSettings> =
        settings.flow.stateIn(scope, SharingStarted.Eagerly, runBlocking { settings.current() })

    private val networkTracker = NetworkStatusTracker()

    /** Requests to the server are being repeated: loading screens say so ([NetworkStatus.loadingText]). */
    val networkStatus: StateFlow<NetworkStatus> = networkTracker.status

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor(LrrAuthInterceptor(settingsState))
        .addInterceptor(RetryInterceptor(settingsState, networkTracker))
        .addNetworkInterceptor(ServerGuardInterceptor(settingsState))
        .build()

    val api = LrrApi(httpClient, settingsState)

    val database: AppDatabase = AppDatabase.create(app)
    val progress = ReadingProgressRepository(database.readingProgressDao())
    val categoryOrder = CategoryOrderRepository(database.categoryOrderDao())

    /**
     * Reading history kept hot for the whole app run, so the library's continue-reading header exists on the first frame
     * after a tab switch or a return (its scroll positions count that header). null until Room's first emission.
     */
    val recentHistory: StateFlow<List<ReadingProgress>?> = progress.recent.stateIn(scope, SharingStarted.Eagerly, null)

    /** May the app change something on the server? The same answer for every screen. */
    val writeAccess = WriteAccess(settingsState)

    /** Server-side bookmarks ("좋아요"); shared by the library and the detail screen so hearts stay in sync. */
    val favorites = FavoritesRepository(api, settingsState, writeAccess)

    /** Books just closed, whose cards the library reads again one by one. */
    val changedArchives = ChangedArchives()

    @OptIn(ExperimentalCoilApi::class) // ConnectivityChecker
    val imageLoader: ImageLoader = ImageLoader.Builder(app)
        // Same OkHttp client as the API, so the auth interceptor and cleartext policy apply to images too.
        // Coil 3 ignores HTTP cache headers by default, which is what we want: LANraragi sends none.
        .components {
            add(SingleFlightInterceptor())
            // Always try: with Coil's own check a moment without network fails at once with a made-up 504 that no retry can help.
            add(OkHttpNetworkFetcherFactory(callFactory = { httpClient }, connectivityChecker = { ConnectivityChecker.ONLINE }))
        }
        .diskCache {
            DiskCache.Builder()
                .directory(app.cacheDir.resolve("image_cache").toOkioPath())
                .maxSizeBytes(settingsState.value.cacheSizeMb.toLong() * 1024L * 1024L)
                .build()
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(app, 0.25).build() }
        .crossfade(false)
        .build()

    /** Page files in the Coil disk cache: prefetch, dimensions, region (tile) decoding. */
    val pageStore = PageImageStore(app, imageLoader)
    val pageInfo = PageInfoRepository(database.pageInfoDao(), pageStore)
    val pageExport = PageExport(app, pageStore)

    /** Settings / history / category order / searches through a user-picked sync file (see data/sync). */
    val sync = SyncManager(app, settings, progress, categoryOrder)

    private val networkMeter: NetworkMeter = AndroidNetworkMeter(app)

    val updater = UpdateManager(app, httpClient, scope, holdDownload = { settingsState.value.holdsUpdateDownload(networkMeter.isMetered()) })

    val readerDeps = ReaderViewModel.Deps(
        api = api,
        progress = progress,
        pageInfo = pageInfo,
        store = pageStore,
        settings = settingsState,
        appScope = scope,
        network = networkMeter,
        access = writeAccess,
        onClosed = changedArchives::add,
    )

    /** Archive ids of the list the reader was opened from (library results, tankoubon, history): "next archive" source. */
    val readerQueue = MutableStateFlow<List<String>>(emptyList())

    /** App lock (biometric / screen lock) state; see AppLock and ui/lock/LockScreen. */
    val appLock = AppLock(settingsState, SystemClock::elapsedRealtime)

    /** Server rescan / tagging / thumbnails; kept here so progress survives leaving the screen. */
    val serverScan = ServerScanController(api, settingsState, scope, access = writeAccess)

    /** A library change (tag search, ...) requested from another screen; the library consumes and clears it. */
    val pendingLibraryRequest = MutableStateFlow<LibraryRequest?>(null)
}
