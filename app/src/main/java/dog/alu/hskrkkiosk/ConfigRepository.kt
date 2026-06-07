package dog.alu.hskrkkiosk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fetches the per-device [KioskConfig] from the internal server.
 */
class ConfigRepository(
    private val client: OkHttpClient = defaultClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** The exact URL queried for a given [mac] (lowercase colon-separated). */
    fun configUrl(mac: String): String = "$BASE_URL/cfg_$mac.json"

    sealed interface Result {
        data class Success(val config: KioskConfig) : Result
        data class Failure(val message: String) : Result
    }

    /**
     * Performs one GET of the config. Runs on [Dispatchers.IO]. Never throws — failures are
     * returned as [Result.Failure] with a human-readable message for the loading screen.
     */
    suspend fun fetch(mac: String): Result = withContext(Dispatchers.IO) {
        val url = configUrl(mac)
        runCatching {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.Failure("HTTP ${response.code}")
                }
                val body = response.body?.string()
                    ?: return@use Result.Failure("empty response body")
                Result.Success(json.decodeFromString<KioskConfig>(body))
            }
        }.getOrElse { e ->
            Result.Failure("${e.javaClass.simpleName}: ${e.message ?: "error"}")
        }
    }

    companion object {
        const val HOST = "hskrk-kiosk.internal"
        private const val PORT = 5068
        private const val BASE_URL = "http://$HOST:$PORT"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }
}
