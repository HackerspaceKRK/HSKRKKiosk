package dog.alu.hskrkkiosk

import android.util.Log
import java.io.BufferedReader

/**
 * Minimal helper for running commands as root via Magisk's `su`. The device is rooted and several
 * features here (backlight, proximity sensor) are only reachable as root — they are not exposed
 * through the Android HALs on this hardware.
 */
object RootShell {

    private const val TAG = "RootShell"

    /** Runs [cmd] via `su -c` and returns its stdout (trimmed). Blocking; call off the main thread. */
    fun exec(cmd: String): String = runCatching {
        val process = ProcessBuilder("su", "-c", cmd)
            .redirectErrorStream(true)
            .start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor()
        out.trim()
    }.getOrElse { e ->
        Log.e(TAG, "exec failed: $cmd", e)
        ""
    }

    /**
     * Spawns a long-lived `su -c "cmd"` process and invokes [onLine] for each stdout line on a
     * daemon reader thread. Returns the [Process] so the caller can [Process.destroy] it.
     */
    fun stream(cmd: String, onLine: (String) -> Unit): Process? = runCatching {
        val process = ProcessBuilder("su", "-c", cmd)
            .redirectErrorStream(true)
            .start()
        Thread {
            runCatching {
                process.inputStream.bufferedReader().use { reader: BufferedReader ->
                    var line = reader.readLine()
                    while (line != null) {
                        onLine(line)
                        line = reader.readLine()
                    }
                }
            }.onFailure { Log.w(TAG, "stream reader ended: $cmd", it) }
        }.apply {
            isDaemon = true
            name = "root-stream"
            start()
        }
        process
    }.getOrElse { e ->
        Log.e(TAG, "stream failed: $cmd", e)
        null
    }
}
