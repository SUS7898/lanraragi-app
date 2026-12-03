package com.sus7898.lrrviewer

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the stack trace of the last uncaught exception in `files/crash/last-crash.txt` so it can be read
 * from Settings after a restart. Nothing is sent anywhere; the user shares it by hand if they want to.
 */
object CrashLog {
    private const val DIR = "crash"
    private const val FILE = "last-crash.txt"
    private const val SEEN_FILE = "exit-seen.txt"
    private const val MAX_BYTES = 64 * 1024

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * A native crash, an ANR or a kill while on screen never reaches the handler above, so the app would just vanish with
     * nothing to report. API 30+ remembers why earlier runs ended: copy such an exit into the same log on the next start.
     */
    fun recordAbnormalExit(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val app = context.applicationContext
        val exits = app.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(app.packageName, 0, 8).orEmpty()
        val seen = File(File(app.filesDir, DIR), SEEN_FILE)
        // Nothing to compare on the first run with this feature: older exits would be reported under the new version number.
        val seenAt = seen.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: Long.MAX_VALUE
        val exit = exits.filter { it.timestamp > seenAt && isAbnormalExit(it.reason, it.importance) }.maxByOrNull { it.timestamp }
        // An uncaught exception logged after that exit is the more recent story.
        if (exit != null && file(app).lastModified() < exit.timestamp) {
            store(app, exit.timestamp) {
                append("비정상 종료: ").append(exitLabel(exit.reason)).append(" (앱 예외가 아니라 시스템이 기록한 종료 사유)\n")
                append("reason=").append(exit.reason).append(" status=").append(exit.status).append(" importance=").append(exit.importance).append('\n')
                exit.description?.let { append(it).append('\n') }
                append("pss=").append(exit.pss / 1024).append("MB rss=").append(exit.rss / 1024).append("MB\n")
            }
        }
        seen.parentFile?.mkdirs()
        seen.writeText(System.currentTimeMillis().toString())
    }

    /** Java crashes are logged by the handler; low memory and signals are normal for a process that was not on screen. */
    @RequiresApi(Build.VERSION_CODES.R)
    internal fun isAbnormalExit(reason: Int, importance: Int): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        else -> false
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "네이티브 크래시"
        ApplicationExitInfo.REASON_ANR -> "응답 없음(ANR)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "시작 실패"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "메모리 부족으로 시스템이 종료"
        ApplicationExitInfo.REASON_SIGNALED -> "시그널로 종료"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "자원 과다 사용으로 시스템이 종료"
        else -> "기타"
    }

    private fun file(context: Context): File = File(File(context.filesDir, DIR), FILE)

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        store(context, System.currentTimeMillis()) {
            append("Thread: ").append(thread.name).append("\n\n")
            append(sw.toString().take(MAX_BYTES))
        }
    }

    private fun store(context: Context, at: Long, body: StringBuilder.() -> Unit) {
        val text = buildString {
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(at))).append('\n')
            append("LRR Viewer ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            body()
        }
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    fun read(context: Context): String? = file(context).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }

    fun clear(context: Context) { file(context).delete() }
}
