package dog.alu.hskrkkiosk

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Page watchdog. After [enable], the embedded page must call [feed] at least every [TIMEOUT_MS];
 * otherwise [onTimeout] fires (the app unloads the page and refetches the config). Runs on the main
 * looper so [onTimeout] can safely touch UI/ViewModel.
 */
object Watchdog {

    private const val TAG = "Watchdog"
    private const val TIMEOUT_MS = 20_000L

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var enabled = false

    /** Invoked on the main thread when the watchdog is not fed in time. */
    @Volatile var onTimeout: (() -> Unit)? = null

    private val timeoutRunnable = Runnable {
        Log.w(TAG, "watchdog expired — restarting")
        enabled = false
        onTimeout?.invoke()
    }

    fun enable() {
        enabled = true
        reschedule()
        Log.i(TAG, "watchdog enabled")
    }

    fun feed() {
        if (enabled) reschedule()
    }

    /** Stops the watchdog (e.g. during a restart) so it doesn't fire again mid-teardown. */
    fun disable() {
        enabled = false
        handler.removeCallbacks(timeoutRunnable)
    }

    private fun reschedule() {
        handler.removeCallbacks(timeoutRunnable)
        handler.postDelayed(timeoutRunnable, TIMEOUT_MS)
    }
}
