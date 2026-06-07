package dog.alu.hskrkkiosk

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Controls the display backlight via root. On this EPOS RK3399 tablet the backlight is exposed only
 * through sysfs (`/sys/class/backlight/backlight/brightness`, range 0..max), not the Android HAL,
 * so we write it through [RootShell]. "Screen off" means backlight 0; the panel/touch stay live.
 */
object ScreenController {

    private const val TAG = "ScreenController"
    private const val NODE = "/sys/class/backlight/backlight/brightness"
    private const val MAX_NODE = "/sys/class/backlight/backlight/max_brightness"

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "screen-ctl").apply { isDaemon = true } }

    @Volatile private var maxBrightness = 255
    // Last non-zero level, restored by screenOn(). Defaults to full.
    @Volatile private var lastOnLevel = 255
    @Volatile private var probed = false

    // True while the backlight is off via [screenOff]. Observed by the UI to show a tap-to-wake
    // overlay over the WebView (the panel/touch stay live even with the backlight at 0).
    private val _isOff = MutableStateFlow(false)
    val isOff: StateFlow<Boolean> = _isOff.asStateFlow()

    private fun probeMax() {
        if (probed) return
        probed = true
        RootShell.exec("cat $MAX_NODE").toIntOrNull()?.let {
            if (it > 0) {
                maxBrightness = it
                lastOnLevel = it
            }
        }
    }

    private fun write(level: Int) = io.execute {
        probeMax()
        val clamped = level.coerceIn(0, maxBrightness)
        RootShell.exec("echo $clamped > $NODE")
        Log.i(TAG, "backlight = $clamped / $maxBrightness")
    }

    fun screenOff() {
        _isOff.value = true
        write(0)
    }

    fun screenOn() {
        // Flip the flag synchronously (mirroring screenOff) so the UI uncovers the WebView/call
        // overlay immediately, without waiting on the blocking `su` backlight write below. Otherwise
        // an incoming call that wakes the screen leaves the opaque cover over the answer UI until the
        // root round-trip completes.
        _isOff.value = false
        io.execute {
            probeMax()
            val level = lastOnLevel.coerceIn(1, maxBrightness)
            RootShell.exec("echo $level > $NODE")
            Log.i(TAG, "screen on -> $level")
        }
    }

    /** [fraction] in 0.0..1.0, mapped to the 0..max backlight range. */
    fun setBrightness(fraction: Double) = io.execute {
        probeMax()
        val level = (fraction.coerceIn(0.0, 1.0) * maxBrightness).roundToInt()
        if (level > 0) {
            lastOnLevel = level
            _isOff.value = false
        }
        RootShell.exec("echo $level > $NODE")
        Log.i(TAG, "brightness ${fraction} -> $level / $maxBrightness")
    }
}
