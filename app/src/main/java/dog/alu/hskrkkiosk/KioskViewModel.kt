package dog.alu.hskrkkiosk

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI state for the kiosk: either still polling for config, or ready to show the WebView. */
sealed interface KioskUiState {
    data class Loading(
        val queryUrl: String,
        val resolvedHost: String,
        val ownIp: String,
        val macStatus: String,
        val attempt: Int,
        val lastError: String?,
    ) : KioskUiState

    data class Ready(val config: KioskConfig) : KioskUiState
}

/**
 * Drives the loading screen: repeatedly resolves device info and fetches the config every
 * [POLL_INTERVAL_MS] until a valid config arrives, then transitions to [KioskUiState.Ready].
 */
class KioskViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val repository = ConfigRepository()

    private val _state = MutableStateFlow<KioskUiState>(
        KioskUiState.Loading(
            queryUrl = "resolving…",
            resolvedHost = "resolving…",
            ownIp = "resolving…",
            macStatus = "resolving…",
            attempt = 0,
            lastError = null,
        ),
    )
    val state: StateFlow<KioskUiState> = _state.asStateFlow()

    private var pollJob: Job? = null

    init {
        poll()
    }

    /**
     * Restarts the whole kiosk: tears down SIP, returns to the loading screen, and re-fetches the
     * config (which re-creates the WebView and re-registers SIP). Triggered by the page watchdog.
     */
    fun restart() {
        Watchdog.disable()
        SipService.stop()
        pollJob?.cancel()
        _state.value = KioskUiState.Loading(
            queryUrl = "restarting…",
            resolvedHost = "restarting…",
            ownIp = "restarting…",
            macStatus = "restarting…",
            attempt = 0,
            lastError = "watchdog restart",
        )
        poll()
    }

    private fun poll() {
        pollJob = viewModelScope.launch {
            var attempt = 0
            while (true) {
                attempt++
                val context = getApplication<Application>()
                val mac = DeviceInfo.getMacAddress(context)
                val ownIp = withContext(Dispatchers.IO) {
                    DeviceInfo.getLocalIpAddress() ?: "unknown"
                }
                val resolvedHost = withContext(Dispatchers.IO) {
                    DeviceInfo.resolveHost(ConfigRepository.HOST)
                }
                val queryUrl = mac.address?.let { repository.configUrl(it) }
                    ?: "waiting for MAC (${mac.detail})"

                if (mac.address == null) {
                    _state.value = KioskUiState.Loading(
                        queryUrl = queryUrl,
                        resolvedHost = resolvedHost,
                        ownIp = ownIp,
                        macStatus = mac.detail,
                        attempt = attempt,
                        lastError = "MAC address unavailable",
                    )
                    delay(POLL_INTERVAL_MS)
                    continue
                }

                when (val result = repository.fetch(mac.address)) {
                    is ConfigRepository.Result.Success -> {
                        _state.value = KioskUiState.Ready(result.config)
                        return@launch
                    }
                    is ConfigRepository.Result.Failure -> {
                        _state.value = KioskUiState.Loading(
                            queryUrl = queryUrl,
                            resolvedHost = resolvedHost,
                            ownIp = ownIp,
                            macStatus = mac.detail,
                            attempt = attempt,
                            lastError = result.message,
                        )
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 5_000L
    }
}
