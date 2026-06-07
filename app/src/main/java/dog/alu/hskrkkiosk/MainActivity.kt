package dog.alu.hskrkkiosk

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dog.alu.hskrkkiosk.ui.theme.HSKRKKioskTheme
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private var lockTaskStarted = false
    private var sipStarted = false

    private val requestMicPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* best-effort */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep the screen awake and hide the system bars for a true full-screen kiosk.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        AudioRouter.init(this)

        setContent {
            HSKRKKioskTheme {
                val viewModel: KioskViewModel = viewModel()
                val state by viewModel.state.collectAsStateWithLifecycle()

                when (val s = state) {
                    is KioskUiState.Loading -> LoadingScreen(s, modifier = Modifier.fillMaxSize())
                    is KioskUiState.Ready -> {
                        LaunchedEffect(s.config.screenPinning) {
                            if (s.config.screenPinning) {
                                enableScreenPinning()
                            }
                        }
                        val sip = s.config.sip
                        LaunchedEffect(sip) {
                            if (sip != null && sip.enabled) startSip(sip)
                        }

                        // Watchdog restart unloads this page and re-fetches the config.
                        LaunchedEffect(Unit) { KioskBridge.onRestart = { viewModel.restart() } }

                        // Bridge SIP state to the page as kiosk_ events; turn the screen on for
                        // incoming calls (requirement: an incoming call always wakes the display).
                        if (sip != null && sip.enabled) {
                            LaunchedEffect(Unit) {
                                launch {
                                    SipService.regState.collect { r ->
                                        KioskBridge.emit(
                                            "kiosk_sip_registration",
                                            JSONObject()
                                                .put("registered", r.registered)
                                                .put("code", r.code)
                                                .put("text", r.text),
                                        )
                                    }
                                }
                                var prev: CallUiState? = null
                                SipService.callState.collect { cur ->
                                    when {
                                        cur is CallUiState.Incoming && prev !is CallUiState.Incoming -> {
                                            ScreenController.screenOn()
                                            KioskBridge.emit(
                                                "kiosk_screen_woken",
                                                JSONObject().put("source", "incoming_call"),
                                            )
                                            KioskBridge.emit(
                                                "kiosk_incoming_call",
                                                JSONObject().put("remoteUri", cur.remoteUri),
                                            )
                                        }
                                        cur is CallUiState.Active && prev !is CallUiState.Active ->
                                            KioskBridge.emit(
                                                "kiosk_call_answered",
                                                JSONObject().put("remoteUri", cur.remoteUri),
                                            )
                                        cur == null && prev != null ->
                                            KioskBridge.emit(
                                                "kiosk_call_hangup",
                                                JSONObject().put("remoteUri", prev?.remoteUri ?: ""),
                                            )
                                    }
                                    prev = cur
                                }
                            }
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            KioskWebView(s.config.url, modifier = Modifier.fillMaxSize())

                            // When the page turns the screen off (backlight 0), cover everything
                            // with an opaque layer; any tap turns the screen back on. The content
                            // is irrelevant since the backlight is off. Drawn before the call
                            // overlay so an incoming call's answer UI is never hidden behind it.
                            val screenOff by ScreenController.isOff.collectAsStateWithLifecycle()
                            if (screenOff) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black)
                                        .pointerInput(Unit) {
                                            detectTapGestures {
                                                ScreenController.screenOn()
                                                KioskBridge.emit(
                                                    "kiosk_screen_woken",
                                                    JSONObject().put("source", "tap"),
                                                )
                                            }
                                        },
                                )
                            }

                            if (sip != null && sip.enabled) {
                                val call by SipService.callState.collectAsStateWithLifecycle()
                                call?.let { c ->
                                    // Route audio for the active/incoming call (USB headset if
                                    // present, else built-in speaker — see AudioRouter).
                                    DisposableEffect(Unit) {
                                        AudioRouter.setInCall(true)
                                        onDispose { AudioRouter.setInCall(false) }
                                    }
                                    // Per-number extras (camera / door), matched on the SIP user part.
                                    val option = remember(c.remoteUri, sip) {
                                        sipUserPart(c.remoteUri)?.let { sip.extraCallOptions[it] }
                                    }
                                    val doorStatus by DoorOpener.status.collectAsStateWithLifecycle()
                                    CallOverlay(
                                        state = c,
                                        option = option,
                                        doorStatus = doorStatus,
                                        onAnswer = { SipService.answer() },
                                        onReject = { SipService.reject() },
                                        onHangup = { SipService.hangup() },
                                        onDoorOpen = { option?.doorOpen?.let { DoorOpener.open(it) } },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Re-applies full-screen immersive mode whenever we regain focus. Returning from another app (or
     * a transient system dialog) otherwise leaves the status/navigation bars showing.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    /** Hides the system bars (status + navigation) and lets them be revealed only by a swipe. */
    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Enables screen pinning. As Device Owner this is silent (the package is whitelisted first);
     * otherwise [startLockTask] shows the system pinning confirmation dialog.
     */
    private fun enableScreenPinning() {
        if (lockTaskStarted) return
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(packageName)) {
            runCatching {
                dpm.setLockTaskPackages(
                    KioskAdminReceiver.componentName(this),
                    arrayOf(packageName),
                )
            }.onFailure { Log.w(TAG, "setLockTaskPackages failed", it) }
        }
        runCatching {
            startLockTask()
            lockTaskStarted = true
        }.onFailure { Log.w(TAG, "startLockTask failed", it) }
    }

    /** Starts SIP registration once, requesting the mic permission needed to answer calls. */
    private fun startSip(sip: SipConfig) {
        if (sipStarted) return
        sipStarted = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        SipService.start(sip)
    }

    companion object {
        private const val TAG = "KioskMainActivity"
    }
}
