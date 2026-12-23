package com.sus7898.lrrviewer.ui.settings

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.ServerScanController
import com.sus7898.lrrviewer.data.ServerScanController.Scan
import com.sus7898.lrrviewer.data.ServerScanController.ScanKind
import com.sus7898.lrrviewer.data.ServerScanController.ScanResult
import com.sus7898.lrrviewer.data.api.ServerInfo

// Wording of the server scan, shared by the scan screen and the library (chip dialog, banner, snackbar).

const val SCAN_QUICK_LABEL = "새 파일 찾기"
const val SCAN_FULL_LABEL = "전체 재스캔"

/** What the two actions do. The watcher restart is a differential scan (docs/design/2026-12-review-v0.1.11.md §4). */
const val SCAN_EXPLANATION =
    "새 파일 찾기는 아직 등록되지 않은 파일만 확인하고, 전체 재스캔은 파일 목록을 지우고 모든 파일을 다시 확인합니다(오래 걸림)."
const val SCAN_AFTER_COPY = "파일 복사가 끝난 뒤 누르세요."
const val SCAN_DELETED_FILES = "NAS에서 지운 파일은 스캔으로 목록에서 사라지지 않습니다."

/** Confirmation text of a scan; [recentlyEnded] = the previous one may still run on the server. */
fun scanConfirmText(recentlyEnded: Boolean): String =
    "$SCAN_EXPLANATION $SCAN_AFTER_COPY" + if (recentlyEnded) "\n\n앞선 확인이 아직 돌고 있으면 끊깁니다." else ""

/** Why the server cannot be asked to write anything, or null when it can. */
fun writeBlockedText(settings: AppSettings, info: ServerInfo?): String? = when {
    ServerScanController.canWrite(settings, info) -> null
    info != null -> "이 서버는 비밀번호로 보호되어 있어 스캔·정리를 요청하려면 API 키가 필요합니다. 설정 → 서버에서 API 키를 입력하세요."
    else -> "서버 정보를 읽지 못했습니다. 비밀번호가 있는 서버라면 API 키가 필요합니다. 설정 → 서버에서 API 키를 입력하세요."
}

/** One line for the library banner and the scan screen; null when there is nothing to show. */
fun scanStatusText(scan: Scan): String? = when (scan) {
    Scan.Idle -> null
    is Scan.Running -> {
        val what = if (scan.kind == ScanKind.Quick) "새 파일 확인 중" else "전체 재스캔 중"
        what + (scan.added?.let { " · +${it}권" } ?: "")
    }
    is Scan.Finished -> scanResultText(scan)
    is Scan.Failed -> "스캔 요청 실패: ${scan.message}"
    Scan.Unsupported -> "이 서버 버전은 앱에서 스캔을 요청할 수 없습니다(웹 UI를 이용하세요)."
}

fun scanResultText(scan: Scan.Finished): String = when (val r = scan.result) {
    is ScanResult.Added -> r.count?.let { "새 작품 +${it}권" } ?: "확인 끝 · 지금 ${scan.after ?: 0}권 (처음 권수를 몰라 늘어난 수는 알 수 없음)"
    ScanResult.NoneYet -> "아직 새 작품이 없습니다. 서버에서 계속 확인 중일 수 있습니다"
    ScanResult.StillRunningMaybe ->
        (scan.added?.takeIf { it > 0 }?.let { "지금까지 +${it}권. " } ?: "") + "서버에서 계속 확인 중일 수 있습니다"
}
