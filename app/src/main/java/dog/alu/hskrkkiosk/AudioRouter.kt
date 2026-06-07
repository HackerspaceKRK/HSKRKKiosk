package dog.alu.hskrkkiosk

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Call audio routing for the kiosk.
 *
 * PJSIP's Android backend exposes a single virtual "Android JNI" device that just follows whatever
 * Android's [AudioManager] has routed, so the capture/playback hardware cannot be picked through
 * pjsua2. Routing therefore goes through [AudioManager] here.
 *
 * This device is Android 10 (API 29), so the modern `setCommunicationDevice(AudioDeviceInfo)` API
 * (API 31+) is unavailable. The only public levers are the legacy force-use toggles, so we expose
 * route *categories* rather than arbitrary per-device selection:
 *  - [Route.Auto]    — use a USB/wired headset if one is connected, else the built-in speaker.
 *  - [Route.Headset] — force off speakerphone so comm audio routes to the USB/wired headset.
 *  - [Route.Speaker] — force the built-in speaker/mic (hands-free kiosk default with no headset).
 */
object AudioRouter {

    private const val TAG = "AudioRouter"

    enum class Route { Auto, Headset, Speaker }

    @Volatile private var appContext: Context? = null
    @Volatile private var inCall = false
    @Volatile var route: Route = Route.Auto
        private set

    /** Headset-style outputs that should win over the built-in speaker when present. */
    private val headsetOutputTypes = setOf(
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    )

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun audioManager(): AudioManager? =
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** Enters/leaves communication mode for a call and applies the current [route]. */
    fun setInCall(active: Boolean) {
        val am = audioManager() ?: return
        inCall = active
        runCatching {
            am.mode = if (active) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = if (active) wantSpeaker(am) else false
            Log.i(TAG, "inCall=$active route=$route speakerphone=${am.isSpeakerphoneOn}")
        }.onFailure { Log.e(TAG, "setInCall failed", it) }
    }

    /** Changes the desired [route]; re-applies immediately if a call is in progress. */
    fun setRoute(value: String) {
        route = when (value.lowercase()) {
            "headset", "usb", "wired" -> Route.Headset
            "speaker", "speakerphone" -> Route.Speaker
            else -> Route.Auto
        }
        if (inCall) setInCall(true)
    }

    /** Whether the built-in speaker should be forced for the current [route] and connected hardware. */
    private fun wantSpeaker(am: AudioManager): Boolean = when (route) {
        Route.Speaker -> true
        Route.Headset -> false
        Route.Auto -> !hasHeadset(am)
    }

    private fun hasHeadset(am: AudioManager): Boolean =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headsetOutputTypes }

    /**
     * Real audio devices Android sees, as a JSON array
     * `[{id,type,productName,isSource,isSink}]`. Unlike pjsua2's single "Android JNI" entry, this
     * lists the actual hardware (built-in mic/speaker, USB headset, etc.).
     */
    fun listDevices(): String {
        val am = audioManager() ?: return "[]"
        val arr = JSONArray()
        runCatching {
            for (d in am.getDevices(AudioManager.GET_DEVICES_ALL)) {
                arr.put(
                    JSONObject()
                        .put("id", d.id)
                        .put("type", typeName(d.type))
                        .put("productName", d.productName?.toString() ?: "")
                        .put("isSource", d.isSource)
                        .put("isSink", d.isSink),
                )
            }
        }.onFailure { Log.e(TAG, "listDevices failed", it) }
        return arr.toString()
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "builtin_speaker"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin_mic"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "builtin_earpiece"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb_device"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb_accessory"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired_headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired_headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth_sco"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth_a2dp"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        AudioDeviceInfo.TYPE_FM_TUNER -> "fm_tuner"
        else -> "type_$type"
    }
}
