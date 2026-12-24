package com.sus7898.lrrviewer

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sus7898.lrrviewer.ui.AppRoot
import com.sus7898.lrrviewer.ui.lock.LockScreen
import com.sus7898.lrrviewer.ui.theme.LrrTheme
import kotlinx.coroutines.launch

/** FragmentActivity (a ComponentActivity) because BiometricPrompt needs one for the app lock. */
class MainActivity : FragmentActivity() {

    private val graph: AppGraph get() = (application as App).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        dropIntentPayload()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val settings by graph.settingsState.collectAsStateWithLifecycle()
            val locked by graph.appLock.locked.collectAsStateWithLifecycle()
            val privacy = recentsPrivacy(settings, Build.VERSION.SDK_INT)
            LaunchedEffect(privacy) {
                if (privacy.secureWindow) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!privacy.hidePreview)
            }
            LrrTheme(themeMode = settings.themeMode) {
                Box(Modifier.fillMaxSize()) {
                    AppRoot(graph = graph, settings = settings)
                    if (locked && settings.appLock) LockScreen(onUnlocked = graph.appLock::unlock)
                }
            }
        }
    }

    /**
     * This activity takes no input: the launcher sends none, and coming back from the installer or a file picker creates no
     * new intent. But it is exported, and Navigation reads the starting intent: the extra
     * `android-support-nav:controller:deepLinkIds` (with `deepLinkArgs` / `deepLinkExtras`) opens any screen with any
     * arguments, so another app could open one (review finding L10). Everything goes, before Navigation or a saved state
     * handle looks at it. Replacing the extras does not unpack them, so a hostile Parcelable cannot crash the start.
     */
    private fun dropIntentPayload() {
        intent?.apply {
            replaceExtras(null as Bundle?)
            setDataAndType(null, null)
        }
    }

    // Sync with the linked file when the app comes to the foreground (pull the other device's changes) and
    // when it leaves it (push ours). Starts are throttled so rotating or a quick app switch does not re-sync.
    override fun onStart() {
        super.onStart()
        val now = System.currentTimeMillis()
        graph.appLock.onForeground()
        if (now - graph.settingsState.value.lastSyncAt > 30_000) {
            graph.scope.launch { graph.sync.syncIfLinked() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            graph.appLock.onBackground()
            graph.scope.launch { graph.sync.syncIfLinked() }
        }
    }

    private val keysBlocked: Boolean get() = graph.appLock.locked.value && graph.settingsState.value.appLock

    /**
     * Mouse wheel and two-finger touchpad scroll (Rii mini keyboard, DeX). ACTION_SCROLL never reaches the pointer input of
     * the reader's composables, although it does on other screens (docs/TROUBLESHOOTING.md I-6), so it is routed like the keys.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) && !keysBlocked) {
            val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val handled = if (vertical != 0f) ReaderKeyEvents.onWheel(-vertical, horizontal = false)
            else ReaderKeyEvents.onWheel(event.getAxisValue(MotionEvent.AXIS_HSCROLL), horizontal = true)
            if (handled) return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    /**
     * Intercept before the view hierarchy: Compose focus navigation would otherwise eat arrows/Enter from a
     * keyboard or remote (e.g. a Rii mini keyboard) and onKeyDown would never see them. Dialogs and bottom
     * sheets are separate windows, so their own keys are unaffected.
     *
     * RestrictedApi: lint false positive. androidx.core's ComponentActivity overrides the public
     * Activity.dispatchKeyEvent and marks its override @RestrictTo; overriding the platform method is supported.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if ((down || event.action == KeyEvent.ACTION_UP) && !keysBlocked &&
            ReaderKeyEvents.onKey(
                event.keyCode,
                isDown = down,
                shift = event.isShiftPressed,
                repeat = event.repeatCount,
                fromMouse = event.isFromSource(InputDevice.SOURCE_MOUSE),
            )
        ) return true
        return super.dispatchKeyEvent(event)
    }
}
