package dog.alu.hskrkkiosk

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * Central hub between native kiosk capabilities and the embedded website. Owns the JS event channel
 * (native → page) and routes the [KioskJsInterface] commands (page → native). All `kiosk_*` JS
 * globals are installed by [INIT_SCRIPT] at document start.
 */
object KioskBridge {

    private const val TAG = "KioskBridge"

    private val main = Handler(Looper.getMainLooper())
    private var webViewRef = WeakReference<WebView?>(null)

    /** Invoked (main thread) when the watchdog expires; wired to the ViewModel restart. */
    @Volatile var onRestart: (() -> Unit)? = null

    init {
        ProximityController.onSample = { value, near ->
            emit("kiosk_proximity", JSONObject().put("value", value).put("near", near))
        }
        Watchdog.onTimeout = { main.post { onRestart?.invoke() } }
    }

    /** Registers the live WebView and installs the JS interface + document-start shim. */
    fun attachWebView(webView: WebView) {
        webViewRef = WeakReference(webView)
        // Proximity streams for the whole app lifetime; start it once a page is present to receive
        // the events (idempotent).
        ProximityController.start()
        webView.addJavascriptInterface(KioskJsInterface, "kioskNative")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, INIT_SCRIPT, setOf("*"))
            }.onFailure { Log.w(TAG, "addDocumentStartJavaScript failed", it) }
        }
    }

    fun detach(webView: WebView) {
        if (webViewRef.get() === webView) webViewRef = WeakReference(null)
    }

    /** Injects the shim directly (fallback when document-start scripts aren't supported). */
    fun injectShimNow() {
        val wv = webViewRef.get() ?: return
        main.post { wv.evaluateJavascript(INIT_SCRIPT, null) }
    }

    /** Dispatches `window` CustomEvent [event] with [detail] into the page. */
    fun emit(event: String, detail: JSONObject) {
        val wv = webViewRef.get() ?: return
        val js = "window.dispatchEvent(new CustomEvent('$event', { detail: $detail }));"
        main.post { runCatching { wv.evaluateJavascript(js, null) } }
    }

    /**
     * The `kiosk_*` JS shim. Installed at document start so the page can use the API before its own
     * scripts run. Thin wrappers over the injected `kioskNative` Java interface.
     */
    private val INIT_SCRIPT = """
        (function () {
          if (window.__kioskInstalled) return;
          window.__kioskInstalled = true;
          window.kiosk_list_audio_devices = function () {
            try { return JSON.parse(kioskNative.listAudioDevices()); } catch (e) { return []; }
          };
          window.kiosk_set_audio_route = function (route) { kioskNative.setAudioRoute(route); };
          window.kiosk_make_call    = function (dest) { kioskNative.makeCall(dest); };
          window.kiosk_answer_call  = function () { kioskNative.answerCall(); };
          window.kiosk_reject_call  = function () { kioskNative.rejectCall(); };
          window.kiosk_hangup_call  = function () { kioskNative.hangupCall(); };
          window.kiosk_screen_on    = function () { kioskNative.screenOn(); };
          window.kiosk_screen_off   = function () { kioskNative.screenOff(); };
          window.kiosk_set_brightness = function (v) { kioskNative.setBrightness(v); };
          window.kiosk_set_leds = function (writes) {
            kioskNative.setLeds(JSON.stringify(writes || []));
          };
          window.kiosk_watchdog_enable = function () { kioskNative.watchdogEnable(); };
          window.kiosk_watchdog_feed   = function () { kioskNative.watchdogFeed(); };
        })();
    """.trimIndent()
}
