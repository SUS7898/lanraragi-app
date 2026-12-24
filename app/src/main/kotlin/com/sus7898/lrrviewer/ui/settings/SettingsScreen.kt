package com.sus7898.lrrviewer.ui.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sus7898.lrrviewer.AppGraph
import com.sus7898.lrrviewer.BuildConfig
import com.sus7898.lrrviewer.CrashLog
import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.CategorySort
import com.sus7898.lrrviewer.data.ColorFilterMode
import com.sus7898.lrrviewer.data.FitMode
import com.sus7898.lrrviewer.data.ReaderBackground
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.ThemeMode
import com.sus7898.lrrviewer.ui.common.ChoiceRow
import com.sus7898.lrrviewer.ui.common.SectionTitle
import com.sus7898.lrrviewer.ui.common.StepperRow
import com.sus7898.lrrviewer.ui.common.SwitchRow
import com.sus7898.lrrviewer.ui.common.formatBytes
import com.sus7898.lrrviewer.ui.common.openUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CACHE_SIZE_OPTIONS = listOf(256, 512, 1024, 2048, 4096)

@Composable
fun SettingsScreen(graph: AppGraph, onOpenCategoryOrder: () -> Unit, onOpenServerScan: () -> Unit = {}) {
    val settings by graph.settingsState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun update(transform: (AppSettings) -> AppSettings) {
        scope.launch { graph.settings.edit(transform) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Text("설정", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
        }

        item {
            SectionTitle("서버")
            ServerForm(graph = graph, settings = settings)
            SwitchRow(
                title = "평문 HTTP 허용",
                subtitle = "끄면 http:// 로 시작하는 모든 연결을 차단합니다 (HTTPS 서버 전용)",
                checked = settings.allowCleartext,
            ) { v -> update { it.copy(allowCleartext = v) } }
            ListItem(
                headlineContent = { Text("서버 스캔·정리") },
                supportingContent = { Text("콘텐츠 폴더 재스캔 · 미태그 태깅 · 썸네일") },
                modifier = Modifier.clickable(onClick = onOpenServerScan),
            )
        }

        item {
            SectionTitle("뷰어 기본값")
            ChoiceRow("읽기 방향", ReadingMode.entries, settings.readingMode, { it.label }) { v -> update { it.copy(readingMode = v) } }
            ChoiceRow("이미지 맞춤", FitMode.entries, settings.fitMode, { it.label }) { v -> update { it.copy(fitMode = v) } }
            ChoiceRow("배경색", ReaderBackground.entries, settings.background, { it.label }) { v -> update { it.copy(background = v) } }
            ChoiceRow("색 필터", ColorFilterMode.entries, settings.colorFilter, { it.label }, subtitle = "밝기는 리더 안의 설정 시트에서 조절") { v -> update { it.copy(colorFilter = v) } }
            SwitchRow("가로 모드에서 양면 보기", settings.spreadInLandscape, "좌우 넘김 모드에서 세로 페이지 두 장을 나란히 (가로로 긴 페이지는 한 장으로)") { v -> update { it.copy(spreadInLandscape = v) } }
            SwitchRow("표지는 한 장으로", settings.spreadCoverAlone, "첫 페이지를 혼자 두어 책처럼 짝이 맞게 함", enabled = settings.spreadInLandscape) { v -> update { it.copy(spreadCoverAlone = v) } }
            SwitchRow("화면 탭으로 페이지 넘기기", settings.tapNavigation, "이미지 양쪽 30% 탭: 이전/다음 · 가운데 탭: 메뉴") { v -> update { it.copy(tapNavigation = v) } }
            SwitchRow("볼륨 키로 페이지 넘기기", settings.volumeKeyNavigation, "키보드(DeX)의 방향키·Page Up/Down·Space는 항상 동작") { v -> update { it.copy(volumeKeyNavigation = v) } }
            SwitchRow("읽는 동안 화면 항상 켜기", settings.keepScreenOn) { v -> update { it.copy(keepScreenOn = v) } }
            SwitchRow("페이지 번호 표시", settings.showPageNumber, "메뉴가 숨겨져 있을 때 하단에 표시") { v -> update { it.copy(showPageNumber = v) } }
            StepperRow("미리 불러올 페이지 수", settings.prefetchPages, 0..10, subtitle = "다음 페이지를 백그라운드에서 스트리밍해 디스크 캐시에 저장") { v -> update { it.copy(prefetchPages = v) } }
            StepperRow("모바일 데이터에서 미리 불러올 페이지 수", settings.prefetchPagesMetered, 0..10, subtitle = "데이터 요금이 부과될 수 있는 연결(모바일 데이터·테더링·일부 VPN)에서 위 값 대신 사용. 바로 앞뒤 페이지는 이 값과 관계없이 불러옵니다(아주 큰 그림 제외)") { v -> update { it.copy(prefetchPagesMetered = v) } }
            SwitchRow("서버에 읽기 진행률 저장", settings.syncProgress, "서버의 '서버 측 진행률 추적'이 켜져 있을 때만 동작") { v -> update { it.copy(syncProgress = v) } }
            SwitchRow("읽기 시작 시 신규 표시 해제", settings.clearNewOnRead) { v -> update { it.copy(clearNewOnRead = v) } }
            KeyboardHelpItem()
            SwitchRow("페이지 넘김 애니메이션", settings.animatePageTurn, "탭·키로 넘길 때 미끄러지듯 (슬라이더·목차 이동은 즉시)") { v -> update { it.copy(animatePageTurn = v) } }
        }

        item {
            SectionTitle("서재")
            SwitchRow("묶음으로 모아 보기", settings.groupByTankoubon, "묶음에 속한 아카이브를 한 항목으로 표시") { v -> update { it.copy(groupByTankoubon = v) } }
            SwitchRow("목록으로 보기", settings.libraryListView, "표지 격자 대신 제목·태그가 보이는 목록 (서재의 보기 칩으로도 전환)") { v -> update { it.copy(libraryListView = v) } }
            SwitchRow("'이어 읽기' 줄 표시", settings.showContinueReading, "필터 없는 서재 맨 위에 다 읽지 않은 작품") { v -> update { it.copy(showContinueReading = v) } }
            StepperRow("썸네일 최소 너비 (dp)", settings.gridMinColumnDp, 80..240, step = 20, subtitle = "작을수록 한 줄에 더 많이 표시") { v -> update { it.copy(gridMinColumnDp = v) } }
            ChoiceRow(
                "카테고리 정렬",
                CategorySort.entries,
                settings.categorySort,
                { it.label },
                subtitle = "이름순·서버 순서는 고정(📌) 카테고리를 먼저 보여줍니다",
            ) { v -> update { it.copy(categorySort = v) } }
            ListItem(
                headlineContent = { Text("카테고리 순서 직접 정하기") },
                supportingContent = { Text("드래그로 순서를 바꾸면 '수동 순서'로 전환됩니다. 이 기기에만 저장됩니다.") },
                modifier = Modifier.clickable(onClick = onOpenCategoryOrder),
            )
        }

        item {
            SectionTitle("화면")
            ChoiceRow("테마", ThemeMode.entries, settings.themeMode, { it.label }) { v -> update { it.copy(themeMode = v) } }
        }

        item {
            SectionTitle("캐시")
            CacheSection(graph = graph, settings = settings, onCacheSize = { v -> update { it.copy(cacheSizeMb = v) } })
        }

        item {
            SectionTitle("보안")
            SecuritySection(graph = graph, settings = settings)
        }

        item {
            SectionTitle("동기화 · 백업")
            SyncSection(graph = graph, settings = settings)
        }

        item {
            SectionTitle("업데이트")
            UpdateSection(graph = graph, settings = settings)
        }

        item {
            SectionTitle("정보")
            ListItem(headlineContent = { Text("버전") }, supportingContent = { Text(BuildConfig.VERSION_NAME) })
            CrashLogItem()
            ListItem(
                headlineContent = { Text("소스 코드 / 릴리스") },
                supportingContent = { Text(graph.updater.repoUrl) },
                modifier = Modifier.clickable { context.openUrl(graph.updater.repoUrl) },
            )
            ListItem(
                headlineContent = { Text("LANraragi") },
                supportingContent = { Text("https://github.com/Difegue/LANraragi") },
                modifier = Modifier.clickable { context.openUrl("https://github.com/Difegue/LANraragi") },
            )
        }
    }
}

/** Shows the last uncaught exception (kept on the device only) with share/delete actions. */
@Composable
private fun CrashLogItem() {
    val context = LocalContext.current
    var log by remember { mutableStateOf(CrashLog.read(context)) }
    var open by remember { mutableStateOf(false) }
    val text = log ?: return

    ListItem(
        headlineContent = { Text("최근 크래시 로그") },
        supportingContent = { Text(text.lineSequence().firstOrNull().orEmpty()) },
        modifier = Modifier.clickable { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("최근 크래시 로그") },
            text = {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        runCatching { context.startActivity(Intent.createChooser(send, "크래시 로그 공유")) }
                    },
                ) { Text("공유") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { CrashLog.clear(context); log = null; open = false }) { Text("삭제") }
                    TextButton(onClick = { open = false }) { Text("닫기") }
                }
            },
        )
    }
}

@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
private fun CacheSection(graph: AppGraph, settings: AppSettings, onCacheSize: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var used by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }

    suspend fun measure() {
        used = withContext(Dispatchers.IO) { runCatching { graph.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L) }
    }
    LaunchedEffect(Unit) { measure() }

    ChoiceRow(
        title = "디스크 캐시 최대 크기",
        options = CACHE_SIZE_OPTIONS,
        selected = CACHE_SIZE_OPTIONS.minByOrNull { kotlin.math.abs(it - settings.cacheSizeMb) } ?: 512,
        label = { "${it} MB" },
        subtitle = "변경 사항은 앱을 완전히 종료 후 다시 실행하면 적용됩니다",
        onSelect = onCacheSize,
    )
    ListItem(
        headlineContent = { Text("현재 사용량") },
        supportingContent = { Text(used?.let { formatBytes(it) } ?: "측정 중…") },
        trailingContent = {
            OutlinedButton(
                onClick = {
                    clearing = true
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { graph.imageLoader.diskCache?.clear() }
                        }
                        graph.imageLoader.memoryCache?.clear()
                        measure()
                        clearing = false
                    }
                },
                enabled = !clearing,
            ) { Text(if (clearing) "비우는 중…" else "비우기") }
        },
    )
}

/** Key map for hardware keyboards / remotes (Rii mini keyboard, Bluetooth keyboard, DeX) and mouse/touchpad. */
@Composable
private fun KeyboardHelpItem() {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("키보드·리모컨 단축키") },
        supportingContent = { Text("Rii 미니 키보드, 블루투스 키보드, DeX, 터치패드") },
        modifier = Modifier.clickable { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("키보드·리모컨 단축키") },
            text = {
                Text(
                    listOf(
                        "→ ↓ PgDn Space Enter · 다음 미디어 키 : 다음",
                        "← ↑ PgUp Shift+Space Backspace · 이전 미디어 키 : 이전",
                        "Home / End : 첫 페이지 / 마지막 페이지",
                        "M · 메뉴 키 · 마우스 오른쪽 클릭 : 메뉴 보이기/숨기기",
                        "G : 전체 페이지   W : 연속 보기 전환",
                        "A · 재생/일시정지 키 : 웹툰 자동 스크롤",
                        "Esc : 리더 나가기",
                        "휠 · 터치패드 두 손가락 스크롤 : 페이지 넘김 (웹툰은 그대로 스크롤)",
                        "마우스 클릭 : 화면 탭과 같음 (가장자리 이전/다음, 가운데 메뉴)",
                        "볼륨 키는 '볼륨 키로 페이지 넘기기'를 켰을 때만",
                    ).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("닫기") } },
        )
    }
}
