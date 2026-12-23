package com.sus7898.lrrviewer.ui.settings

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.ServerScanController.Scan
import com.sus7898.lrrviewer.data.ServerScanController.ScanKind
import com.sus7898.lrrviewer.data.ServerScanController.ScanResult
import com.sus7898.lrrviewer.data.api.ServerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanTextsTest {

    @Test
    fun `banner text follows the scan and never invents an increase`() {
        assertNull(scanStatusText(Scan.Idle))
        assertEquals("새 파일 확인 중", scanStatusText(Scan.Running(ScanKind.Quick)))
        assertEquals("새 파일 확인 중 · +3권", scanStatusText(Scan.Running(ScanKind.Quick, before = 10, latest = 13)))
        assertEquals("새 파일 확인 중", scanStatusText(Scan.Running(ScanKind.Quick, before = null, latest = 13)))
        assertEquals("새 작품 +3권", scanStatusText(Scan.Finished(ScanKind.Quick, 10, 13, ScanResult.Added(3))))
        assertFalse(scanStatusText(Scan.Finished(ScanKind.Quick, null, 13, ScanResult.Added(null)))!!.contains("+"))
        assertEquals("지금까지 +5권. 서버에서 계속 확인 중일 수 있습니다", scanStatusText(Scan.Finished(ScanKind.Full, 10, 15, ScanResult.StillRunningMaybe)))
    }

    @Test
    fun `writing is blocked only without a key on a protected or unknown server`() {
        val key = AppSettings(apiKey = "k")
        val noKey = AppSettings()
        assertNull(writeBlockedText(key, null))
        assertNull(writeBlockedText(noKey, ServerInfo(has_password = false)))
        assertTrue(writeBlockedText(noKey, ServerInfo(has_password = true))!!.contains("API 키가 필요합니다"))
        assertTrue(writeBlockedText(noKey, null)!!.contains("서버 정보를 읽지 못했습니다"))
    }

    @Test
    fun `the confirmation warns only when a scan ended recently`() {
        assertFalse(scanConfirmText(recentlyEnded = false).contains("끊깁니다"))
        assertTrue(scanConfirmText(recentlyEnded = true).contains("끊깁니다"))
    }
}
