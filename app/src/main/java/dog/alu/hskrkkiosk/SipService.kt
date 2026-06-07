package dog.alu.hskrkkiosk

import android.util.Log
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.pjsip.pjsua2.Account
import org.pjsip.pjsua2.AccountConfig
import org.pjsip.pjsua2.AuthCredInfo
import org.pjsip.pjsua2.Call
import org.pjsip.pjsua2.CallInfo
import org.pjsip.pjsua2.CallOpParam
import org.pjsip.pjsua2.Endpoint
import org.pjsip.pjsua2.EpConfig
import org.pjsip.pjsua2.LogEntry
import org.pjsip.pjsua2.LogWriter
import org.pjsip.pjsua2.OnCallMediaStateParam
import org.pjsip.pjsua2.OnCallStateParam
import org.pjsip.pjsua2.OnIncomingCallParam
import org.pjsip.pjsua2.OnRegStateParam
import org.pjsip.pjsua2.TransportConfig
import org.pjsip.pjsua2.VideoWindow
import org.pjsip.pjsua2.VideoWindowHandle
import org.pjsip.pjsua2.pjmedia_type
import org.pjsip.pjsua2.pjsip_inv_state
import org.pjsip.pjsua2.pjsip_transport_type_e
import org.pjsip.pjsua2.pjsua_call_media_status
import org.pjsip.pjsua2.pjsua_sip_timer_use
import org.pjsip.pjsua2.pjsua2Constants
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Registration status surfaced to the UI. */
data class SipRegState(
    val registered: Boolean = false,
    val code: Int = 0,
    val text: String = "not registered",
)

/** Current call surfaced to the UI (null = no call). */
sealed interface CallUiState {
    val remoteUri: String

    data class Incoming(override val remoteUri: String) : CallUiState
    data class Outgoing(override val remoteUri: String) : CallUiState
    data class Active(override val remoteUri: String, val hasVideo: Boolean) : CallUiState
}

/**
 * PJSIP/pjsua2 engine. Singleton held for the process lifetime so it survives Compose recomposition
 * and the WebView swap.
 *
 * All pjsua2 API calls are funneled onto a single dedicated worker thread, which is registered with
 * pjsua2 via [Endpoint.libRegisterThread]. Library callbacks arrive on pjsip's own (already
 * registered) worker threads; they only push immutable state into the [StateFlow]s, which the UI
 * observes. The UI issues commands (answer/hangup/attach video surface) back through [post].
 */
object SipService {

    private const val TAG = "SipService"

    // Single dedicated thread for ALL pjsua2 calls. Because this thread is the one that calls
    // libCreate(), pjlib auto-registers it, so no libRegisterThread() is needed (and calling that
    // for an already-registered thread crashes pjlib).
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pjsua2-worker") }
    @Volatile private var started = false

    // Strong references so the GC never collects live pjsua2 objects.
    private var endpoint: MyEndpoint? = null
    private var account: MyAccount? = null
    private var currentCall: MyCall? = null
    private var incomingVideoWindow: VideoWindow? = null
    // Keep a reference so the GC doesn't collect the log writer while pjsip still uses it.
    private var logWriter: PjLogWriter? = null
    // Account domain, used to expand bare extensions ("1001") into full SIP URIs for outgoing calls.
    @Volatile private var domain: String? = null

    private val _regState = MutableStateFlow(SipRegState())
    val regState: StateFlow<SipRegState> = _regState.asStateFlow()

    private val _callState = MutableStateFlow<CallUiState?>(null)
    val callState: StateFlow<CallUiState?> = _callState.asStateFlow()

    /** Runs [block] on the (already pjsua2-registered) worker thread. */
    private fun post(block: () -> Unit) = worker.execute {
        runCatching(block).onFailure { Log.e(TAG, "pjsua2 op failed", it) }
    }

    /** Initializes the endpoint (once) and registers the account from [config]. */
    fun start(config: SipConfig) {
        if (started) return
        started = true
        domain = config.domain
        worker.execute {
            try {
                val ep = MyEndpoint()
                endpoint = ep
                ep.libCreate()

                val writer = PjLogWriter()
                logWriter = writer
                val epConfig = EpConfig().apply {
                    uaConfig.userAgent = "HSKRKKiosk pjsua2"
                    logConfig.level = 4L
                    logConfig.consoleLevel = 4L
                    logConfig.writer = writer
                }
                ep.libInit(epConfig)

                // UDP + TCP transports (no TLS in this build).
                val tp = TransportConfig()
                ep.transportCreate(pjsip_transport_type_e.PJSIP_TRANSPORT_UDP, tp)
                ep.transportCreate(pjsip_transport_type_e.PJSIP_TRANSPORT_TCP, tp)
                ep.libStart()

                val transport = config.transport.lowercase().takeIf { it == "tcp" }
                val transportSuffix = if (transport == "tcp") ";transport=tcp" else ""
                val acfg = AccountConfig().apply {
                    idUri = "sip:${config.username}@${config.domain}"
                    regConfig.registrarUri = "sip:${config.domain}:${config.port}$transportSuffix"
                    sipConfig.authCreds.add(
                        AuthCredInfo("digest", "*", config.username, 0, config.password),
                    )
                    // Receive-only video: don't auto-transmit, don't open a capture device.
                    videoConfig.autoTransmitOutgoing = false
                    videoConfig.autoShowIncoming = true
                    // Always negotiate SIP session timers (RFC 4028) with a short expiry so a
                    // crashed/killed kiosk that can't send BYE is reaped server-side: if no refresh
                    // arrives by the expiry, Asterisk tears the call down (~2 min here).
                    callConfig.timerUse = pjsua_sip_timer_use.PJSUA_SIP_TIMER_ALWAYS
                    callConfig.timerSessExpiresSec = 120
                }
                val acc = MyAccount()
                acc.create(acfg)
                account = acc

                applyAudioInputBlacklist(ep, config.audioInputDeviceBlacklist)
            } catch (e: Exception) {
                Log.e(TAG, "SIP start failed", e)
                _regState.value = SipRegState(false, 0, "init error: ${e.message}")
            }
        }
    }

    /**
     * Places an outgoing call. [dest] may be a full SIP URI (`sip:1001@host`) or a bare extension
     * (`1001`), which is expanded against the account domain. No-op if a call is already in progress.
     */
    fun makeCall(dest: String) = post {
        val acc = account ?: return@post
        if (currentCall != null) {
            Log.w(TAG, "makeCall ignored: a call is already in progress")
            return@post
        }
        val uri = if (dest.startsWith("sip:")) dest else "sip:$dest@${domain ?: return@post}"
        val call = MyCall(acc)
        currentCall = call
        Log.i(TAG, "makeCall to $uri")
        runCatching { call.makeCall(uri, CallOpParam(true)) }
            .onSuccess { _callState.value = CallUiState.Outgoing(uri) }
            .onFailure { e ->
                Log.e(TAG, "makeCall failed", e)
                runCatching { call.delete() }
                currentCall = null
            }
    }

    fun answer() = post {
        currentCall?.answer(CallOpParam(true).apply { statusCode = pjStatus(200) })
    }

    /** Reject a ringing call (603 Decline) or hang up an active one (BYE). */
    fun reject() = post {
        currentCall?.hangup(CallOpParam(true).apply { statusCode = pjStatus(603) })
    }

    fun hangup() = post {
        currentCall?.hangup(CallOpParam(true).apply { statusCode = pjStatus(200) })
    }

    /** Attaches (or detaches with null) the overlay's render Surface to the incoming video window. */
    fun setIncomingVideoSurface(surface: Surface?) = post {
        val win = incomingVideoWindow ?: return@post
        val handle = VideoWindowHandle().apply { handle.setWindow(surface) }
        runCatching { win.setWindow(handle) }
    }

    /** JSON array `[{index,name,inputCount,outputCount}]` of pjsua2 audio devices. */
    fun listAudioDevices(): String {
        val ep = endpoint ?: return "[]"
        return runCatching {
            worker.submit(Callable {
                val arr = JSONArray()
                val devs = ep.audDevManager().enumDev2()
                for (i in 0 until devs.size) {
                    val d = devs[i]
                    arr.put(
                        JSONObject()
                            .put("index", d.id)
                            .put("name", d.name)
                            .put("inputCount", d.inputCount)
                            .put("outputCount", d.outputCount),
                    )
                }
                arr.toString()
            }).get(3, TimeUnit.SECONDS)
        }.getOrElse { e ->
            Log.e(TAG, "listAudioDevices failed", e)
            "[]"
        }
    }

    /** Tears the endpoint down so SIP can be fully re-initialized (used by the watchdog restart). */
    fun stop() {
        if (!started) return
        worker.execute {
            runCatching { account?.delete() }
            account = null
            currentCall = null
            incomingVideoWindow = null
            runCatching { endpoint?.libDestroy() }
            runCatching { endpoint?.delete() }
            endpoint = null
            logWriter = null
            domain = null
            started = false
            _regState.value = SipRegState()
            _callState.value = null
            Log.i(TAG, "SIP stopped")
        }
    }

    /**
     * Selects the first capture (input) device whose name doesn't match any blacklist entry, so
     * non-functional microphones can be disabled via config. Runs on the worker thread.
     */
    private fun applyAudioInputBlacklist(ep: MyEndpoint, blacklist: List<String>) {
        if (blacklist.isEmpty()) return
        runCatching {
            val adm = ep.audDevManager()
            val devs = adm.enumDev2()
            for (i in 0 until devs.size) {
                val d = devs[i]
                if (d.inputCount > 0 && blacklist.none { d.name.contains(it, ignoreCase = true) }) {
                    adm.setCaptureDev(d.id)
                    Log.i(TAG, "capture device -> ${d.name} (id=${d.id})")
                    return
                }
            }
            Log.w(TAG, "all input devices blacklisted; keeping default capture device")
        }.onFailure { Log.e(TAG, "applyAudioInputBlacklist failed", it) }
    }

    private fun onCallEnded() {
        currentCall?.delete()
        currentCall = null
        incomingVideoWindow = null
        _callState.value = null
    }

    // --- pjsua2 subclasses ---------------------------------------------------

    private class MyEndpoint : Endpoint()

    /** Routes pjsip's internal log (SIP traces etc.) to logcat under the "pjsip" tag. */
    private class PjLogWriter : LogWriter() {
        override fun write(entry: LogEntry) {
            Log.i("pjsip", entry.msg)
        }
    }

    private class MyAccount : Account() {
        override fun onRegState(prm: OnRegStateParam) {
            val code = prm.code
            Log.i(TAG, "onRegState: code=$code reason=${prm.reason} expiration=${prm.expiration}")
            _regState.value = SipRegState(
                registered = code / 100 == 2,
                code = code,
                text = prm.reason.ifBlank { "code $code" },
            )
        }

        override fun onIncomingCall(prm: OnIncomingCallParam) {
            // Only one call at a time: busy-decline a second incoming call.
            if (currentCall != null) {
                runCatching {
                    MyCall(this, prm.callId).apply {
                        hangup(CallOpParam(true).apply { statusCode = pjStatus(486) })
                        delete()
                    }
                }
                return
            }
            val call = MyCall(this, prm.callId)
            currentCall = call
            val uri = runCatching { call.info.remoteUri }.getOrDefault("unknown")
            Log.i(TAG, "onIncomingCall from $uri")
            _callState.value = CallUiState.Incoming(uri)
        }
    }

    private class MyCall(
        acc: MyAccount,
        callId: Int = pjsua2Constants.INVALID_ID,
    ) : Call(acc, callId) {
        override fun onCallState(prm: OnCallStateParam) {
            val info: CallInfo = runCatching { info }.getOrNull() ?: return
            when (info.state) {
                pjsip_inv_state.PJSIP_INV_STATE_DISCONNECTED -> {
                    // Defer deletion out of this callback context.
                    worker.execute { onCallEnded() }
                }
                else -> Unit
            }
        }

        override fun onCallMediaState(prm: OnCallMediaStateParam) {
            val info = runCatching { info }.getOrNull() ?: return
            val uri = info.remoteUri
            var hasVideo = false
            val media = info.media
            for (i in 0 until media.size) {
                val cmi = media[i]
                val active = cmi.status == pjsua_call_media_status.PJSUA_CALL_MEDIA_ACTIVE ||
                    cmi.status == pjsua_call_media_status.PJSUA_CALL_MEDIA_REMOTE_HOLD
                when (cmi.type) {
                    pjmedia_type.PJMEDIA_TYPE_AUDIO -> if (active) {
                        runCatching {
                            val am = getAudioMedia(i)
                            val adm = endpoint!!.audDevManager()
                            adm.captureDevMedia.startTransmit(am)
                            am.startTransmit(adm.playbackDevMedia)
                        }.onFailure { Log.e(TAG, "audio connect failed", it) }
                    }
                    pjmedia_type.PJMEDIA_TYPE_VIDEO -> if (active &&
                        cmi.videoIncomingWindowId != pjsua2Constants.INVALID_ID
                    ) {
                        hasVideo = true
                        incomingVideoWindow = VideoWindow(cmi.videoIncomingWindowId)
                    }
                }
            }
            _callState.value = CallUiState.Active(uri, hasVideo)
        }
    }

    /** pjsip status codes are plain ints on CallOpParam. */
    private fun pjStatus(code: Int) = code
}
