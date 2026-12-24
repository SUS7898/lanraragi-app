package com.sus7898.lrrviewer

import com.sus7898.lrrviewer.data.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    /** Stands for SystemClock.elapsedRealtime. */
    private var clock = 50_000L

    private fun lock(settings: AppSettings) = MutableStateFlow(settings).let { it to AppLock(it) { clock } }

    private fun AppLock.away(ms: Long) {
        onBackground()
        clock += ms
        onForeground()
    }

    @Test
    fun `grace period decides whether returning locks`() {
        assertTrue(AppLock.shouldLock(enabled = true, backgroundedAt = 1_000, now = 1_000, graceSec = 0))
        assertFalse(AppLock.shouldLock(enabled = true, backgroundedAt = 1_000, now = 30_000, graceSec = 60))
        assertTrue(AppLock.shouldLock(enabled = true, backgroundedAt = 1_000, now = 61_000, graceSec = 60))
        assertTrue(AppLock.shouldLock(enabled = true, backgroundedAt = 0, now = 60_000, graceSec = 60)) // right after booting
        assertFalse(AppLock.shouldLock(enabled = false, backgroundedAt = 1_000, now = 999_000, graceSec = 0))
        assertFalse(AppLock.shouldLock(enabled = true, backgroundedAt = null, now = 999_000, graceSec = 0))
    }

    @Test
    fun `cold start is locked when enabled, unlock and background cycle relocks`() {
        val (_, lock) = lock(AppSettings(appLock = true, appLockGraceSec = 0))
        assertTrue(lock.locked.value)
        lock.unlock()
        assertFalse(lock.locked.value)
        lock.away(500)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `the time away counts, not the time since the last absence`() {
        val (_, lock) = lock(AppSettings(appLock = true, appLockGraceSec = 60))
        lock.unlock()
        lock.away(10_000)
        assertFalse(lock.locked.value)
        clock += 600_000 // reading; then the activity is recreated (new theme): a start without a background before it
        lock.onForeground()
        assertFalse(lock.locked.value)
        lock.away(59_999)
        assertFalse(lock.locked.value)
        lock.away(60_000)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `leaving and coming back while locked stays locked`() {
        val (_, lock) = lock(AppSettings(appLock = true, appLockGraceSec = 60))
        lock.away(1)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `turning the lock off unlocks on the next foreground`() {
        val (settings, lock) = lock(AppSettings(appLock = true))
        settings.value = settings.value.copy(appLock = false)
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    // ------------------------------------------------------------------ confirmation before turning protection off

    private class FakeAuthenticator(override val available: Boolean, private val error: String? = null, private val answers: Boolean = true) : UserAuthenticator {
        var asked = 0
        override fun authenticate(title: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
            asked++
            if (!answers) return // cancelled
            if (error == null) onSuccess() else onError(error)
        }
    }

    private fun confirm(authenticator: UserAuthenticator?): Pair<Boolean, String?> {
        var confirmed = false
        var message: String? = null
        confirmIdentity(authenticator, "t", { confirmed = true }, { message = it })
        return confirmed to message
    }

    @Test
    fun `turning protection off needs the owner`() {
        val owner = FakeAuthenticator(available = true)
        assertEquals(true to null, confirm(owner))
        assertEquals(1, owner.asked)
        assertEquals(false to "틀림", confirm(FakeAuthenticator(available = true, error = "틀림")))
        assertEquals(false to null, confirm(FakeAuthenticator(available = true, answers = false)))
    }

    @Test
    fun `nobody is locked in when the device cannot authenticate`() {
        val none = FakeAuthenticator(available = false)
        assertEquals(true to null, confirm(none))
        assertEquals(0, none.asked)
        assertEquals(true to null, confirm(null))
    }

    // ------------------------------------------------------------------ recent apps

    @Test
    fun `the lock hides the recents preview, with FLAG_SECURE only where there is no other way`() {
        fun privacy(lock: Boolean, hide: Boolean, sdk: Int) = recentsPrivacy(AppSettings(appLock = lock, hideInRecents = hide), sdk)
        assertEquals(RecentsPrivacy(secureWindow = false, hidePreview = false), privacy(lock = false, hide = false, sdk = 34))
        assertEquals(RecentsPrivacy(secureWindow = false, hidePreview = true), privacy(lock = true, hide = false, sdk = 33))
        assertEquals(RecentsPrivacy(secureWindow = true, hidePreview = false), privacy(lock = true, hide = false, sdk = 32))
        for (sdk in listOf(28, 34)) assertTrue(privacy(lock = false, hide = true, sdk = sdk).secureWindow)
        assertTrue(privacy(lock = true, hide = true, sdk = 34).secureWindow)
    }
}
