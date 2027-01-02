package com.tw.downloader

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.*
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.tw.downloader.data.nas.parsePairLink
import com.tw.downloader.ui.navigation.Routes
import com.tw.downloader.ui.navigation.TwNavGraph
import com.tw.downloader.ui.navigation.usesVideoCanvas
import com.tw.downloader.ui.theme.Background
import com.tw.downloader.ui.theme.TextPrimary
import com.tw.downloader.ui.theme.TwTheme

class MainActivity : ComponentActivity() {
    private val settings get() = (application as TwApp).personal
    private var openDownloads by mutableStateOf(false)
    internal var inPip by mutableStateOf(false)
        private set

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        inPip = inPictureInPictureMode
    }

    private var gated by mutableStateOf(true)
    private var awaySince: Long? = null
    private var signal: CancellationSignal? = null
    private var pending: (() -> Unit)? = null
    private val confirm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishAuthentication(it.resultCode == RESULT_OK)
    }

    private fun finishAuthentication(ok: Boolean) {
        val action = pending
        pending = null
        signal = null
        if (ok) action?.invoke()
    }

    @Suppress("DEPRECATION")
    private fun credentials() {
        val intent = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent("验证设备身份", null)
        if (intent == null) finishAuthentication(false) else confirm.launch(intent)
    }

    private fun authenticate(verified: () -> Unit) {
        if (pending != null) return
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            Toast.makeText(this, "请先在系统设置中设置锁屏密码", Toast.LENGTH_LONG).show()
            return
        }
        pending = verified
        if (Build.VERSION.SDK_INT < 28) return credentials()
        val cancel = CancellationSignal()
        signal = cancel
        val prompt = BiometricPrompt.Builder(this).setTitle("验证身份")
        when {
            Build.VERSION.SDK_INT >= 30 -> prompt.setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            Build.VERSION.SDK_INT == 29 -> {
                @Suppress("DEPRECATION")
                prompt.setDeviceCredentialAllowed(true)
            }
            else -> prompt.setNegativeButton("使用锁屏密码", mainExecutor) { _, _ ->
                if (signal === cancel) { signal = null; credentials() }
            }
        }
        prompt.build().authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (signal === cancel) finishAuthentication(true)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (signal !== cancel) return
                    if (Build.VERSION.SDK_INT == 28 && errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                        signal = null; credentials()
                    } else finishAuthentication(false)
                }
            })
    }

    internal fun changeLock() {
        val enable = !settings.locked
        authenticate { settings.protect(enable); gated = false }
    }

    override fun onStart() {
        super.onStart()
        if (settings.locked && awaySince?.let { SystemClock.elapsedRealtime() - it >= 30_000L } == true) gated = true
        awaySince = null
        (application as TwApp).downloadCenter.queue.restore()
    }

    override fun onStop() {
        awaySince = SystemClock.elapsedRealtime()
        super.onStop()
    }

    override fun onDestroy() {
        signal?.cancel()
        pending = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == DownloadService.OPEN) openDownloads = true
        openPairLink(intent)
    }

    /** Only hands the link over. The address is shown and has to be confirmed before anything is sent to it. */
    private fun openPairLink(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val link = parsePairLink(intent.dataString)
        if (link != null) (application as TwApp).pairLink = link
        else Toast.makeText(this, "这个配对链接无效，请在网页后台重新生成二维码", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gated = false
        openDownloads = savedInstanceState == null && intent.action == DownloadService.OPEN
        if (savedInstanceState == null) openPairLink(intent)
        enableEdgeToEdge()
        setContent {
            TwTheme(settings.theme) {
                val navController = if (gated) null else rememberNavController()
                val route = navController?.currentBackStackEntryAsState()?.value?.destination?.route ?: Routes.HOME
                val light = Background.luminance() > .5f
                // The feed stays black even before a player exists (loading, error or an empty library).
                val lightBars = light && (navController == null || !usesVideoCanvas(route))
                DisposableEffect(lightBars) {
                    val style = if (lightBars) SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT) else SystemBarStyle.dark(Color.TRANSPARENT)
                    enableEdgeToEdge(style, style)
                    onDispose { }
                }
                DisposableEffect(light) {
                    if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(true)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    onDispose { }
                }
                if (navController == null) {
                    Box(Modifier.fillMaxSize().background(Background), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("应用已锁定", color = TextPrimary, style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(16.dp))
                            Button({ authenticate { gated = false } }, shape = MaterialTheme.shapes.small) { Text("验证身份并解锁") }
                        }
                    }
                } else {
                    LaunchedEffect(Unit) { (application as TwApp).archive.retry() }
                    CompositionLocalProvider(LocalContentColor provides TextPrimary) {
                        TwNavGraph(navController, route)
                    }
                    LaunchedEffect(openDownloads) {
                        if (openDownloads) {
                            navController.navigate(Routes.DOWNLOADS) { launchSingleTop = true }
                            openDownloads = false
                        }
                    }
                }
            }
        }
    }
}
