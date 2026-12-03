package com.sus7898.lrrviewer

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashLogTest {

    @Test
    fun `native crashes and ANRs always count`() {
        assertTrue(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_CRASH_NATIVE, RunningAppProcessInfo.IMPORTANCE_CACHED))
        assertTrue(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_ANR, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
    }

    @Test
    fun `being killed counts only while the app was on screen`() {
        assertTrue(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
        assertTrue(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_SIGNALED, RunningAppProcessInfo.IMPORTANCE_VISIBLE))
        assertFalse(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_CACHED))
    }

    @Test
    fun `java crashes come from the handler and ordinary exits are not crashes`() {
        assertFalse(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_CRASH, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
        assertFalse(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_USER_REQUESTED, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
        assertFalse(CrashLog.isAbnormalExit(ApplicationExitInfo.REASON_EXIT_SELF, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
    }
}
