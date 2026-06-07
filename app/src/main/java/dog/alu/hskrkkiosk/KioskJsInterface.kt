package dog.alu.hskrkkiosk

import android.util.Log
import android.webkit.JavascriptInterface
import org.json.JSONArray

/**
 * Java methods exposed to the embedded page as `window.kioskNative.*` (wrapped by the friendlier
 * `kiosk_*` globals in [KioskBridge.INIT_SCRIPT]). Every method is invoked on a WebView binder
 * thread, so each delegates to a component that handles its own threading.
 */
object KioskJsInterface {

    // --- SIP -----------------------------------------------------------------

    /**
     * JSON array of the real Android audio devices: `[{id,type,productName,isSource,isSink}]`
     * (e.g. the built-in mic/speaker and a connected USB headset). See [AudioRouter].
     */
    @JavascriptInterface
    fun listAudioDevices(): String = AudioRouter.listDevices()

    /**
     * Sets the call audio route. [route] is `"auto"` (USB/wired headset if present, else speaker),
     * `"headset"` (force USB/wired), or `"speaker"` (force built-in). Applies to the current call
     * immediately and persists for subsequent calls.
     */
    @JavascriptInterface
    fun setAudioRoute(route: String) = AudioRouter.setRoute(route)

    /** Places an outgoing call to a SIP URI (`sip:1001@host`) or bare extension (`1001`). */
    @JavascriptInterface
    fun makeCall(dest: String) = SipService.makeCall(dest)

    @JavascriptInterface
    fun answerCall() = SipService.answer()

    @JavascriptInterface
    fun rejectCall() = SipService.reject()

    @JavascriptInterface
    fun hangupCall() = SipService.hangup()

    // --- Screen --------------------------------------------------------------

    @JavascriptInterface
    fun screenOn() = ScreenController.screenOn()

    @JavascriptInterface
    fun screenOff() = ScreenController.screenOff()

    /** [fraction] in 0.0..1.0. */
    @JavascriptInterface
    fun setBrightness(fraction: Double) = ScreenController.setBrightness(fraction)

    // --- LEDs ----------------------------------------------------------------

    /**
     * Sets individual side-RGB LED PWM channels. [json] is an array of
     * `{ chip: 1|2, channel: 0..143, value: 0..255 }` objects, e.g.
     * `[{"chip":1,"channel":0,"value":255},{"chip":2,"channel":5,"value":128}]`.
     * Multiple channels and both chips can be written in a single call.
     */
    @JavascriptInterface
    fun setLeds(json: String) {
        val writes = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                LedController.Write(
                    chip = o.getInt("chip"),
                    channel = o.getInt("channel"),
                    value = o.getInt("value"),
                )
            }
        }.getOrElse {
            Log.w("KioskJsInterface", "setLeds: bad payload", it)
            return
        }
        LedController.setChannels(writes)
    }

    // --- Watchdog ------------------------------------------------------------

    @JavascriptInterface
    fun watchdogEnable() = Watchdog.enable()

    @JavascriptInterface
    fun watchdogFeed() = Watchdog.feed()
}
