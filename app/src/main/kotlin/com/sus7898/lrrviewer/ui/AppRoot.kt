package com.sus7898.lrrviewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.sus7898.lrrviewer.AppGraph
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.NextArchiveResolver
import com.sus7898.lrrviewer.ui.common.rememberResumeTick
import com.sus7898.lrrviewer.ui.detail.ArchiveDetailScreen
import com.sus7898.lrrviewer.ui.detail.PageOverviewScreen
import com.sus7898.lrrviewer.ui.home.HomeScreen
import com.sus7898.lrrviewer.ui.library.LibraryRequest
import com.sus7898.lrrviewer.ui.reader.ReaderScreen
import com.sus7898.lrrviewer.ui.settings.CategoryOrderScreen
import com.sus7898.lrrviewer.ui.settings.METERED_UPDATE_TEXT
import com.sus7898.lrrviewer.ui.settings.ServerScanScreen
import com.sus7898.lrrviewer.ui.settings.ServerSetupScreen
import com.sus7898.lrrviewer.update.UpdateManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

// Type-safe routes (Navigation Compose 2.8+). Add new screens here, never as string routes.
@Serializable object SetupRoute
@Serializable object HomeRoute
@Serializable data class ArchiveRoute(val id: String)
/** [menus]: the bars are shown at first; not when the reader follows another one. */
@Serializable data class ReaderRoute(val id: String, val page: Int = -1, val menus: Boolean = true)
@Serializable object CategoryOrderRoute
@Serializable data class PagesRoute(val id: String)
@Serializable object ServerScanRoute

@Composable
fun AppRoot(graph: AppGraph, settings: AppSettings) {
    val navController = rememberNavController()
    val startDestination: Any = remember { if (settings.isServerConfigured) HomeRoute else SetupRoute }

    // Back actions use dropUnlessResumed: a double tap or Esc pressed twice during the transition would pop the screen
    // below as well, or leave an empty NavHost once the start destination is gone. Opening a reader has the same check
    // (ifResumed): a double tap would stack two readers, or close the one just opened and open it again (openReader).
    NavHost(navController = navController, startDestination = startDestination) {
        composable<SetupRoute> {
            ServerSetupScreen(
                graph = graph,
                onDone = { navController.navigate(HomeRoute) { popUpTo<SetupRoute> { inclusive = true } } },
            )
        }
        composable<HomeRoute> { entry ->
            HomeScreen(
                graph = graph,
                onOpenArchive = { id -> navController.navigate(ArchiveRoute(id)) },
                onOpenReader = { id, page -> entry.ifResumed { navController.navigate(ReaderRoute(id, page)) { launchSingleTop = true } } },
                onOpenCategoryOrder = { navController.navigate(CategoryOrderRoute) },
                onOpenServerScan = { navController.navigate(ServerScanRoute) { launchSingleTop = true } },
            )
        }
        composable<ArchiveRoute> { entry ->
            val route = entry.toRoute<ArchiveRoute>()
            ArchiveDetailScreen(
                graph = graph,
                id = route.id,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenReader = { page -> entry.ifResumed { navController.openReader(route.id, page) } },
                onOpenArchive = { other -> navController.navigate(ArchiveRoute(other)) },
                onReadArchive = { other, page -> entry.ifResumed { navController.openReader(other, page) } },
                onOpenPages = { navController.navigate(PagesRoute(route.id)) },
                onSearchTag = { tag ->
                    graph.pendingLibraryRequest.value = LibraryRequest.Search(tag, originArchiveId = route.id)
                    navController.popBackStack<HomeRoute>(inclusive = false)
                },
            )
        }
        composable<ReaderRoute> { entry ->
            val route = entry.toRoute<ReaderRoute>()
            ReaderScreen(
                graph = graph,
                arcId = route.id,
                startPage = route.page,
                startWithMenus = route.menus,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenNext = { nextId ->
                    // Not from a reader that is already fading out: popUpTo finds nothing then, and a book opens by itself.
                    if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        graph.readerQueue.update { NextArchiveResolver.queueWith(it, route.id, nextId) }
                        navController.navigate(ReaderRoute(nextId, menus = false)) { popUpTo<ReaderRoute> { inclusive = true } }
                    }
                },
                // On top of this reader: Back returns to it, on the same page.
                onOpenDetail = dropUnlessResumed { navController.navigate(ArchiveRoute(route.id)) },
            )
        }
        composable<PagesRoute> { entry ->
            val route = entry.toRoute<PagesRoute>()
            PageOverviewScreen(
                graph = graph,
                id = route.id,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenReader = { page -> entry.ifResumed { navController.openReader(route.id, page) } },
            )
        }
        composable<ServerScanRoute> {
            ServerScanScreen(
                graph = graph,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onShowNew = dropUnlessResumed {
                    graph.pendingLibraryRequest.value = LibraryRequest.NewOnly
                    navController.popBackStack<HomeRoute>(inclusive = false)
                },
            )
        }
        composable<CategoryOrderRoute> {
            CategoryOrderScreen(graph = graph, onBack = dropUnlessResumed { navController.popBackStack() })
        }
    }

    AutoUpdateCheck(graph)
    UpdateDialogs(graph)
}

/** [dropUnlessResumed] for callbacks with arguments: nothing once this screen is on its way out. */
private fun NavBackStackEntry.ifResumed(block: () -> Unit) {
    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) block()
}

/**
 * Opens a reader from the details or the page overview. Those may lie on top of a reader (its title was tapped), which goes
 * away then: two readers of one book would each keep their own page.
 */
private fun NavController.openReader(id: String, page: Int) = navigate(ReaderRoute(id, page)) {
    launchSingleTop = true
    popUpTo<ReaderRoute> { inclusive = true }
}

/** Once a day (if enabled) look for a newer GitHub release shortly after start-up. */
@Composable
private fun AutoUpdateCheck(graph: AppGraph) {
    LaunchedEffect(Unit) {
        val s = graph.settingsState.value
        if (!s.autoCheckUpdates) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - s.lastUpdateCheck < 24L * 60 * 60 * 1000) return@LaunchedEffect
        delay(2_000)
        graph.updater.check(auto = true)
        // A failed check (offline, GitHub down) must not count as "checked today".
        if (graph.updater.state.value !is UpdateManager.State.Error) {
            graph.settings.edit { it.copy(lastUpdateCheck = now) }
        }
    }
}

/** Dialogs for the automatic update prompt. Manual checks from Settings render inline instead. */
@Composable
private fun UpdateDialogs(graph: AppGraph) {
    val updater = graph.updater
    val state by updater.state.collectAsStateWithLifecycle()
    val locked by graph.appLock.locked.collectAsStateWithLifecycle()
    val appSettings by graph.settingsState.collectAsStateWithLifecycle()
    // Never pop the update dialog over (or before) the app lock.
    if (!updater.autoPrompt || (locked && appSettings.appLock)) return
    val context = LocalContext.current
    val resumeTick = rememberResumeTick()
    val canInstall = remember(resumeTick, state) { updater.canRequestInstalls() }

    when (val s = state) {
        is UpdateManager.State.Available -> AlertDialog(
            onDismissRequest = { updater.dismiss() },
            title = { Text("새 버전 ${s.release.version}") },
            text = {
                Column {
                    Text("현재 ${updater.currentVersionName} → ${s.release.version}")
                    if (s.release.notes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(s.release.notes.take(600), style = MaterialTheme.typography.bodySmall, maxLines = 12, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            confirmButton = { Button(onClick = { updater.download(s.release) }) { Text("다운로드") } },
            dismissButton = { TextButton(onClick = { updater.dismiss() }) { Text("나중에") } },
        )
        is UpdateManager.State.WaitingForWifi -> AlertDialog(
            onDismissRequest = { updater.dismiss() },
            title = { Text("새 버전 ${s.release.version}") },
            text = { Text("$METERED_UPDATE_TEXT Wi-Fi 등 다른 연결에서 설정 → 업데이트의 \"업데이트 확인\", \"다운로드\"를 누르면 받습니다.") },
            confirmButton = { TextButton(onClick = { updater.download(s.release, force = true) }) { Text("그래도 받기") } },
            dismissButton = { TextButton(onClick = { updater.dismiss() }) { Text("나중에") } },
        )
        is UpdateManager.State.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("업데이트 다운로드 중") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("${(s.progress * 100).toInt()}%")
                }
            },
            confirmButton = {},
        )
        is UpdateManager.State.Verifying -> AlertDialog(
            onDismissRequest = {},
            title = { Text("검증 중") },
            text = { Text("SHA-256 체크섬과 서명 인증서를 확인하고 있습니다…") },
            confirmButton = {},
        )
        is UpdateManager.State.ReadyToInstall -> AlertDialog(
            onDismissRequest = { updater.dismiss() },
            title = { Text("설치 준비 완료") },
            text = {
                Text(
                    if (canInstall) "버전 ${s.release.version} 검증이 끝났습니다. 설치를 누르면 시스템 설치 화면이 표시됩니다."
                    else "이 앱이 업데이트를 설치할 수 있도록 '알 수 없는 앱 설치' 권한을 한 번만 허용해주세요.",
                )
            },
            confirmButton = {
                if (canInstall) Button(onClick = { updater.install(s.release, s.file) }) { Text("설치") }
                else Button(onClick = { context.startActivity(updater.unknownSourcesSettingsIntent()) }) { Text("권한 설정 열기") }
            },
            dismissButton = { TextButton(onClick = { updater.dismiss() }) { Text("닫기") } },
        )
        is UpdateManager.State.Error -> AlertDialog(
            onDismissRequest = { updater.dismiss() },
            title = { Text("업데이트 오류") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = { updater.dismiss() }) { Text("확인") } },
        )
        else -> Unit
    }
}
