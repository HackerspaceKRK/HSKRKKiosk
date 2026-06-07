package dog.alu.hskrkkiosk

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Fires the per-number [DoorOpenAction] HTTP request when the call overlay's door-open button is
 * pressed. Fire-and-forget: the request runs on a dedicated thread and the outcome is surfaced via
 * [status] so the button can show brief feedback.
 */
object DoorOpener {

    private const val TAG = "DoorOpener"

    /** State of the most recent door-open request, observed by the UI. */
    enum class Status { Idle, Opening, Ok, Failed }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "door-opener").apply { isDaemon = true }
    }

    private val _status = MutableStateFlow(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Methods that require a (possibly empty) request body in OkHttp. */
    private val bodyMethods = setOf("POST", "PUT", "PATCH", "DELETE")

    fun open(action: DoorOpenAction) = io.execute {
        _status.value = Status.Opening
        val method = action.method.uppercase()
        val body = if (method in bodyMethods) ByteArray(0).toRequestBody() else null
        val result = runCatching {
            val request = Request.Builder().url(action.url).method(method, body).build()
            client.newCall(request).execute().use { it.isSuccessful to it.code }
        }
        result.onSuccess { (ok, code) ->
            Log.i(TAG, "door-open $method ${action.url} -> $code")
            _status.value = if (ok) Status.Ok else Status.Failed
        }.onFailure { e ->
            Log.e(TAG, "door-open $method ${action.url} failed", e)
            _status.value = Status.Failed
        }
        // Let the result linger briefly for the user to see, then reset.
        runCatching { Thread.sleep(2500) }
        _status.value = Status.Idle
    }
}
