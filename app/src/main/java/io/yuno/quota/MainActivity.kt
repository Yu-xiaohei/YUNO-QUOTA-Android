package io.yuno.quota

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

// Only immutable app-created pending intents can pass commands to the private activity.
class Launcher : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

class MainActivity : ComponentActivity() {
    private var unlocked by mutableStateOf(false)
    private var pending by mutableStateOf<Intent?>(null)
    private var prompt: CancellationSignal? = null
    private var verifying = false
    private var onVerified: (() -> Unit)? = null
    private val credential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        verified(it.resultCode == RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = Store.snapshot(this)
        unlocked = !initial.lock
        if (initial.lock) secure(true)
        if (savedInstanceState == null) pending = intent
        Monitoring.schedule(this)
        setContent {
            val data by Store.state.collectAsState()
            val d = data ?: initial
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                LaunchedEffect(d.minutes, d.continuous, d.sources.any { it.active }) {
                    if (!d.continuous && d.sources.any { it.active }) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            while (isActive) {
                                delay(d.minutes * 60_000L)
                                Monitoring.refresh(applicationContext)
                            }
                        }
                    }
                }
                CompositionLocalProvider(LocalContentColor provides MiuixTheme.colorScheme.onSurface) {
                    val pages = rememberSaveableStateHolder()
                    if (d.lock && !unlocked) {
                        LockedScreen { authenticate { unlocked = true } }
                    } else {
                        pages.SaveableStateProvider("dashboard") {
                            QuotaApp(this, d, pending) {
                                pending = null
                                setIntent(Intent(this, MainActivity::class.java))
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pending = intent
    }

    override fun onStop() {
        if (Store.snapshot(this).lock && !isChangingConfigurations) unlocked = false
        super.onStop()
    }

    override fun onDestroy() {
        prompt?.cancel()
        onVerified = null
        super.onDestroy()
    }

    internal fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    internal val loginLocked get() = !unlocked && Store.snapshot(this).lock

    private var visibleForms = 0

    internal fun protectForm(visible: Boolean) {
        // Keep the old form protected until its exit transition has finished.
        visibleForms += if (visible) 1 else -1
        secure(Store.snapshot(this).lock)
    }

    internal fun secure(secure: Boolean) {
        if (secure || visibleForms > 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun verified(success: Boolean) {
        verifying = false
        prompt = null
        val action = onVerified
        onVerified = null
        if (success && !isDestroyed) {
            unlocked = true
            action?.invoke()
        }
    }

    @Suppress("DEPRECATION")
    internal fun authenticate(success: () -> Unit) {
        if (verifying) return
        val guard = getSystemService(KeyguardManager::class.java)
        if (guard?.isDeviceSecure != true) return message("请先设置系统锁屏密码")
        onVerified = success
        verifying = true
        if (Build.VERSION.SDK_INT >= 30) {
            val signal = CancellationSignal()
            prompt = signal
            BiometricPrompt.Builder(this).setTitle("验证身份")
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
                .build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = verified(true)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = verified(false)
                })
        } else {
            val request = guard.createConfirmDeviceCredentialIntent("解锁于额", null)
            if (request == null) verified(false) else credential.launch(request)
        }
    }

    internal fun changeMode(continuous: Boolean, enabled: Boolean): Boolean {
        val old = Store.snapshot(this)
        if (enabled && old.sources.none { it.active && Store.hasSecret(this, it) }) {
            message("请先添加并验证服务商")
            return false
        }
        if (enabled && getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != true) {
            message("请先允许于额发送通知")
            return false
        }
        Store.change(this) {
            if (continuous) it.copy(continuous = enabled, island = if (it.follow) enabled else it.island)
            else it.copy(island = enabled, follow = false)
        }
        Monitoring.schedule(this, userInitiated = continuous && enabled)
        if (continuous && enabled && !Store.snapshot(this).continuous) {
            message("设备限制了持续监控，已恢复标准模式")
            return false
        }
        return true
    }
}
