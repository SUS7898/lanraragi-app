package com.sus7898.lrrviewer

import com.sus7898.lrrviewer.data.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App lock state. Locked on a cold start when the lock is on, and again when the app comes back after
 * staying in the background longer than the grace period. Unlocking is done by the lock screen after a
 * successful BiometricPrompt (fingerprint / face / screen-lock PIN).
 *
 * [clock]: milliseconds that only move forward and also count while the device sleeps (`SystemClock.elapsedRealtime`). With
 * the wall clock, setting the date back would have kept the app open.
 */
class AppLock(private val settings: StateFlow<AppSettings>, private val clock: () -> Long) {
    private val _locked = MutableStateFlow(settings.value.appLock)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** Set while the app is in the background and was open when it went there. */
    private var backgroundedAt: Long? = null

    fun onBackground() {
        if (!_locked.value) backgroundedAt = clock()
    }

    fun onForeground() {
        val s = settings.value
        if (!s.appLock) _locked.value = false
        else if (shouldLock(s.appLock, backgroundedAt, clock(), s.appLockGraceSec)) _locked.value = true
        // Used up: a start without a stop before it (the activity recreated for a new theme or language) must not lock.
        backgroundedAt = null
    }

    fun unlock() {
        _locked.value = false
        backgroundedAt = null
    }

    companion object {
        /** True when the app was backgrounded at [backgroundedAt] (null = it was not) and [graceSec] has passed. */
        fun shouldLock(enabled: Boolean, backgroundedAt: Long?, now: Long, graceSec: Int): Boolean =
            enabled && backgroundedAt != null && now - backgroundedAt >= graceSec * 1000L
    }
}

/** Asks the person at the device to prove who they are; the Android side is `BiometricAuthenticator` in ui/lock. */
interface UserAuthenticator {
    /** A fingerprint, a face or a screen lock is set up on this device. */
    val available: Boolean

    /** [onError] gets a message for the user; it is not called when they cancel. */
    fun authenticate(title: String, onSuccess: () -> Unit, onError: (String) -> Unit)
}

/**
 * Runs [onConfirmed] after the user has confirmed who they are. Where that is impossible (no authenticator, or the screen lock
 * was removed from the device) it runs at once: nobody may be locked out of their library or out of turning the lock off.
 */
fun confirmIdentity(authenticator: UserAuthenticator?, title: String, onConfirmed: () -> Unit, onError: (String) -> Unit) {
    if (authenticator == null || !authenticator.available) onConfirmed()
    else authenticator.authenticate(title, onConfirmed, onError)
}

/** How the app content is kept out of the recent-apps screen. */
data class RecentsPrivacy(
    /** `FLAG_SECURE`: no preview and no screenshots at all. */
    val secureWindow: Boolean,
    /** `setRecentsScreenshotEnabled(false)` (API 33+): no preview, screenshots stay possible. */
    val hidePreview: Boolean,
)

/** "최근 앱 화면에서 숨기기" blocks both on every version. The app lock hides the preview, before API 33 only possible with both. */
fun recentsPrivacy(settings: AppSettings, sdk: Int): RecentsPrivacy = RecentsPrivacy(
    secureWindow = settings.hideInRecents || (settings.appLock && sdk < 33),
    hidePreview = settings.appLock && sdk >= 33,
)
