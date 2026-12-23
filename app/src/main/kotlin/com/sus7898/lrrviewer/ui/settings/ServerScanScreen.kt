package com.sus7898.lrrviewer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sus7898.lrrviewer.AppGraph
import com.sus7898.lrrviewer.data.ServerScanController.JobOp
import com.sus7898.lrrviewer.data.ServerScanController.Scan
import com.sus7898.lrrviewer.data.ServerScanController.ScanKind
import com.sus7898.lrrviewer.data.ServerScanController.ScanResult
import com.sus7898.lrrviewer.data.ServerScanController.Watcher

/** A write action waiting for confirmation in a dialog. */
private data class Confirm(val title: String, val text: String, val action: () -> Unit)

/**
 * "서버 스캔·정리" (docs/design/2026-12-server-scan.md, 2026-12-bundle-a.md A4): find new files, tag untagged archives with a metadata
 * plugin, regenerate thumbnails, clear the search cache. Status polling runs only while this screen is started.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScanScreen(graph: AppGraph, onBack: () -> Unit, onShowNew: () -> Unit) {
    val vm: ServerScanViewModel = viewModel { ServerScanViewModel(graph.serverScan) }
    val c = vm.controller
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by graph.settingsState.collectAsStateWithLifecycle()
    val blocked = writeBlockedText(settings, state.info)
    val canWrite = blocked == null
    val scanning = state.scan is Scan.Running
    val snackbar = remember { SnackbarHostState() }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var pluginNs by rememberSaveable { mutableStateOf<String?>(null) }
    var pluginMenu by remember { mutableStateOf(false) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { c.pollWhileVisible() }
    }
    // Consumed in finally: leaving the screen mid-snackbar must not show the same line again on return.
    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(m)
        } finally {
            c.consumeMessage(m)
        }
    }
    LaunchedEffect(state.scanNotice) {
        val n = state.scanNotice ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(scanResultText(n.scan))
        } finally {
            c.consumeScanNotice(n.id)
        }
    }
    // New thumbnails keep their URLs: drop the decoded covers in memory once per finished job (the state outlives the screen).
    LaunchedEffect(state.thumbs) {
        if (state.thumbs == JobOp.Done && c.takeThumbsDone()) graph.imageLoader.memoryCache?.clear()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("서버 스캔·정리") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                actions = { IconButton(onClick = c::refreshStatus) { Icon(Icons.Filled.Refresh, contentDescription = "상태 새로고침") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Not while the server info is on its way: a server without a password needs no key.
            if (blocked != null && (state.info != null || !state.loadingStatus)) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(blocked, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }

            // ---- scan
            Section("새 작품 등록") {
                Hint("$SCAN_EXPLANATION $SCAN_AFTER_COPY")
                val scan = state.scan
                val canScan = canWrite && !scanning && scan != Scan.Unsupported
                Button(
                    enabled = canScan,
                    onClick = {
                        confirm = Confirm(SCAN_QUICK_LABEL, scanConfirmText(c.scanEndedRecently())) { c.startScan(ScanKind.Quick) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(SCAN_QUICK_LABEL) }
                OutlinedButton(
                    enabled = canScan,
                    onClick = {
                        confirm = Confirm(
                            SCAN_FULL_LABEL,
                            scanConfirmText(c.scanEndedRecently()) + "\n\n작품이 많으면 오래 걸리고 그동안 서버가 느려질 수 있습니다.",
                        ) { c.startScan(ScanKind.Full) }
                    },
                ) { Text(SCAN_FULL_LABEL) }
                val added = ((scan as? Scan.Finished)?.result as? ScanResult.Added)?.count
                (if (added != null) "지금까지 +${added}권" else scanStatusText(scan))?.let { Status(it, error = scan is Scan.Failed || scan == Scan.Unsupported) }
                when (scan) {
                    is Scan.Running -> {
                        val latest = scan.latest
                        if (latest != null) Hint(if (scan.before != null) "${scan.before} → ${latest}권" else "지금 ${latest}권")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is Scan.Finished -> {
                        val detail = listOfNotNull(
                            if (scan.before != null && scan.after != null) "${scan.before} → ${scan.after}권" else null,
                            scan.newTotal?.let { "전체 NEW ${it}권" },
                        )
                        if (detail.isNotEmpty()) Hint(detail.joinToString(" · "))
                        if (scan.watcherAlive == false) Status("파일 감시자: 멈춤 — '$SCAN_QUICK_LABEL'가 다시 시작합니다", error = true)
                        if (scan.foundNew) OutlinedButton(onClick = onShowNew) { Text("신규 보기") }
                    }
                    else -> Unit
                }
                Hint(SCAN_DELETED_FILES)
            }

            // ---- server
            Section("서버") {
                val info = state.info
                Text(
                    when {
                        info != null -> "LANraragi ${info.version}${info.version_name.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""} · 아카이브 ${info.total_archives}권"
                        state.infoError != null -> "서버 정보를 읽지 못했습니다: ${state.infoError}"
                        else -> "불러오는 중…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "파일 감시자(Shinobu): " + when (val w = state.watcher) {
                        is Watcher.Status -> if (w.alive) "실행 중 (PID ${w.pid})" else "멈춤 — '$SCAN_QUICK_LABEL'가 다시 시작합니다"
                        Watcher.Unsupported -> "확인 불가 (구서버)"
                        is Watcher.Failed -> "오류 — ${w.message}"
                        Watcher.Unknown -> if (canWrite) "확인 중…" else "API 키 필요"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (state.loadingStatus) LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            // ---- tagging
            Section("미태그 작품 태깅") {
                Hint("태그가 없는 작품에 메타데이터 플러그인을 실행해 찾은 태그를 더합니다(웹 UI의 일괄 태깅과 같음). 플러그인은 인자 없이 실행됩니다.")
                Status(
                    when {
                        state.untagged != null -> "미태그 ${state.untagged!!.size}권"
                        state.untaggedError != null -> "미태그 수를 읽지 못했습니다: ${state.untaggedError}"
                        else -> "미태그 세는 중…"
                    },
                )
                val run = state.tagRun
                val running = run?.running == true
                if (!state.taggingSupported) {
                    Status("이 서버 버전은 앱에서 플러그인 실행을 지원하지 않습니다.", error = true)
                } else if (canWrite) {
                    val selected = state.plugins.firstOrNull { it.namespace == pluginNs } ?: state.plugins.firstOrNull()
                    Box {
                        OutlinedButton(enabled = !running && state.plugins.isNotEmpty(), onClick = { pluginMenu = true }) {
                            Text(selected?.name?.ifBlank { selected.namespace } ?: "플러그인 없음", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                        }
                        DropdownMenu(expanded = pluginMenu, onDismissRequest = { pluginMenu = false }) {
                            state.plugins.forEach { p ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(p.name.ifBlank { p.namespace })
                                            if (p.description.isNotBlank()) {
                                                Text(p.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    },
                                    onClick = { pluginNs = p.namespace; pluginMenu = false },
                                )
                            }
                        }
                    }
                    if (selected != null && selected.oneshot_arg.isNotBlank()) {
                        Hint("이 플러그인의 선택 인자(${selected.oneshot_arg})는 비워 둔 채 실행합니다.")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val count = state.untagged?.size ?: 0
                        Button(
                            enabled = !running && !scanning && selected != null && count > 0,
                            onClick = {
                                val plugin = selected ?: return@Button
                                val ns = plugin.namespace
                                confirm = Confirm(
                                    "미태그 ${count}권 태깅",
                                    "'${plugin.name.ifBlank { ns }}' 플러그인을 ${count}권에 차례로 실행하고 찾은 태그를 저장합니다. 외부 사이트 조회가 실패할 수 있습니다." +
                                        if (count > 300) "\n\n${count}권은 수십 분 걸릴 수 있습니다. 그동안 앱을 닫지 마세요(다른 화면은 괜찮음)." else "",
                                ) { c.startTagging(ns) }
                            },
                        ) { Text("실행") }
                        if (running) {
                            OutlinedButton(enabled = run?.stopRequested != true, onClick = c::stopTagging) { Text("중지") }
                        } else if (run != null) {
                            OutlinedButton(onClick = c::recountUntagged) { Text("미태그 다시 세기") }
                        }
                    }
                }
                if (scanning && !running) Hint("새 파일 확인이 끝난 뒤 실행하세요.")
                if (run != null) {
                    LinearProgressIndicator(
                        progress = { if (run.total > 0) run.finished.toFloat() / run.total else 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Status(
                        buildString {
                            append("${run.finished} / ${run.total} 완료 · 태그 추가 ${run.changed} · 실패 ${run.failed}")
                            if (run.running && run.stopRequested) append("\n중지 중: 이미 맡긴 작업만 마저 처리합니다.")
                            if (!run.running) append(if (run.stopRequested) " · 중지됨" else " · 끝")
                            if (run.aborted != null) append("\n중단됨: ${run.aborted}")
                            else run.lastError?.let { append("\n마지막 오류: $it") }
                        },
                    )
                }
            }

            // ---- thumbnails
            Section("썸네일 재생성") {
                Hint("표지가 비어 보일 때. '없는 것만'은 빠르고, '전부'는 모든 표지를 다시 만듭니다.")
                val t = state.thumbs
                val busy = t is JobOp.Requesting || t is JobOp.Running
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = canWrite && !busy,
                        onClick = { confirm = Confirm("없는 썸네일 만들기", "표지가 없는 작품의 썸네일만 서버에서 만듭니다.") { c.regenThumbnails(force = false) } },
                    ) { Text("없는 것만") }
                    OutlinedButton(
                        enabled = canWrite && !busy,
                        onClick = { confirm = Confirm("썸네일 전부 다시 만들기", "모든 작품의 표지를 다시 만듭니다. 작품이 많으면 오래 걸리고 서버 부하가 큽니다.") { c.regenThumbnails(force = true) } },
                    ) { Text("전부") }
                }
                when (t) {
                    JobOp.Idle -> Unit
                    JobOp.Requesting -> Status("요청 중…")
                    is JobOp.Running -> {
                        Status("서버 작업 #${t.jobId}: ${jobStateLabel(t.state)}")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    JobOp.Done -> Status("완료. 표지가 안 바뀌면 설정 → 캐시 비우기를 누르세요.")
                    is JobOp.Failed -> Status("실패: ${t.message}", error = true)
                }
            }

            // ---- search cache
            Section("검색 캐시 비우기") {
                Hint("검색 결과가 최근 변경을 반영하지 않을 때.")
                Button(
                    enabled = canWrite && state.cache != JobOp.Requesting,
                    onClick = { confirm = Confirm("검색 캐시 비우기", "서버에 저장된 이전 검색 결과를 지웁니다. 다음 검색이 조금 느릴 수 있습니다.", c::clearSearchCache) },
                ) { Text("비우기") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    confirm?.let { d ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(d.title) },
            text = { Text(d.text) },
            confirmButton = { TextButton(onClick = { confirm = null; d.action() }) { Text("실행") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("취소") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Status(text: String, error: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)

private fun jobStateLabel(state: String): String = when (state) {
    "inactive" -> "대기 중"
    "active" -> "진행 중"
    else -> state
}
