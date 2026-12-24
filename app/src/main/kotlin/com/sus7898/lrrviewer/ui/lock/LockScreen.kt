package com.sus7898.lrrviewer.ui.lock

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.sus7898.lrrviewer.UserAuthenticator
import com.sus7898.lrrviewer.confirmIdentity
import com.sus7898.lrrviewer.ui.common.findActivity

/** Weak biometrics (fingerprint/face) or the device PIN/pattern/password. Works on API 28+ with BiometricPrompt 1.1. */
private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** True when the device has a fingerprint/face or a screen lock that BiometricPrompt can use. */
fun canUseAppLock(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

/** [UserAuthenticator] on the system's authentication sheet. */
class BiometricAuthenticator(private val activity: FragmentActivity) : UserAuthenticator {
    override val available: Boolean get() = canUseAppLock(activity)
    override fun authenticate(title: String, onSuccess: () -> Unit, onError: (String) -> Unit) = showPrompt(activity, title, onSuccess, onError)
}

/** null outside a FragmentActivity, where no prompt can be shown. */
@Composable
fun rememberAuthenticator(): UserAuthenticator? {
    val context = LocalContext.current
    return remember(context) { (context.findActivity() as? FragmentActivity)?.let(::BiometricAuthenticator) }
}

/** Shows the system authentication sheet. [onError] receives a user-facing message (not called on cancel by the user). */
private fun showPrompt(activity: FragmentActivity, title: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED && errorCode != BiometricPrompt.ERROR_CANCELED) onError(errString.toString())
            }
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle("지문·얼굴 또는 화면 잠금으로 확인")
        .setAllowedAuthenticators(AUTHENTICATORS)
        .build()
    prompt.authenticate(info)
}

/**
 * Opaque cover shown while locked. It is a full-screen dialog window, so it also sits above bottom sheets and dialogs
 * that were open when the app was backgrounded (those are separate windows a plain composable cannot cover), and Back
 * is swallowed instead of reaching the screens underneath.
 */
@Composable
fun LockScreen(onUnlocked: () -> Unit) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) { LockContent(onUnlocked) }
}

@Composable
private fun LockContent(onUnlocked: () -> Unit) {
    val authenticator = rememberAuthenticator()
    var error by remember { mutableStateOf<String?>(null) }

    fun ask() = confirmIdentity(authenticator, "LRR Viewer 잠금 해제", onConfirmed = onUnlocked, onError = { error = it })
    // Ask once per lock (the device-credential screen can pause/resume the activity; asking on every resume would
    // re-open the prompt right after a cancel). The button asks again.
    LaunchedEffect(Unit) { ask() }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("잠겨 있습니다", style = MaterialTheme.typography.titleLarge)
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = { error = null; ask() }) { Text("잠금 해제") }
        }
    }
}
