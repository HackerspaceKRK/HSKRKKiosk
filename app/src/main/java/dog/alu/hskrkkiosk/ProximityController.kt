package dog.alu.hskrkkiosk

import android.util.Log

/**
 * Streams the EPL2219 proximity sensor through the vendor root CLI (it is not in the Android sensor
 * HAL on this device). Parses `PS_DATA Output is: 0x012d (dec: 301)` lines: baseline ~300, a near
 * object jumps to tens of thousands.
 *
 * The stream runs for the whole app lifetime ([start] is called once at startup); a `kiosk_proximity`
 * event is emitted to the page whenever the raw value changes.
 */
object ProximityController {

    private const val TAG = "ProximityController"
    private const val NEAR_THRESHOLD = 1500
    private const val STREAM_CMD =
        "/system/bin/proximity_sensor -s; /system/bin/proximity_sensor -r 86400"

    private val decRegex = Regex("""dec:\s*(\d+)""")

    private var process: Process? = null
    @Volatile var lastValue: Int = -1
        private set

    /** Called with (value, near) whenever the value changes. Set by [KioskBridge]. */
    @Volatile var onSample: ((Int, Boolean) -> Unit)? = null

    @Synchronized
    fun start() {
        if (process != null) return
        process = RootShell.stream(STREAM_CMD) { line ->
            val value = decRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@stream
            // Only emit when the value actually changes.
            if (value == lastValue) return@stream
            lastValue = value
            onSample?.invoke(value, value > NEAR_THRESHOLD)
        }
        Log.i(TAG, "proximity stream started=${process != null}")
    }
}
