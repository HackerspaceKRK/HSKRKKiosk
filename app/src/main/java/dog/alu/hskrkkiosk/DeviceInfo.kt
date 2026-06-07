package dog.alu.hskrkkiosk

import android.app.admin.DevicePolicyManager
import android.content.Context
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Network/device facts shown on the loading screen and used to build the config URL.
 */
object DeviceInfo {

    /** The placeholder MAC Android returns to non-privileged apps since Android 6. */
    private const val DUMMY_MAC = "02:00:00:00:00:00"

    /**
     * Result of trying to determine the device WiFi MAC address.
     *
     * @param address normalized lowercase colon-separated MAC (e.g. `aa:bb:cc:dd:ee:ff`),
     *   or null if it could not be determined.
     * @param detail human-readable status for display on the loading screen.
     */
    data class MacResult(val address: String?, val detail: String)

    /**
     * Tries to read the device WiFi MAC.
     *
     * - As Device Owner: uses [DevicePolicyManager.getWifiMacAddress], which returns the real MAC.
     * - Otherwise: falls back to the `wlan0` hardware address, which on Android 10+ is usually
     *   hidden (null) or randomized; surfaced as "unavailable" so the operator knows why.
     */
    fun getMacAddress(context: Context): MacResult {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(context.packageName)) {
            val mac = runCatching {
                dpm.getWifiMacAddress(KioskAdminReceiver.componentName(context))
            }.getOrNull()
            val normalized = normalizeMac(mac)
            if (normalized != null) {
                return MacResult(normalized, "$normalized (device owner)")
            }
            return MacResult(null, "unavailable (device owner returned ${mac ?: "null"})")
        }

        val normalized = normalizeMac(readWlan0Mac())
        return when (normalized) {
            null -> MacResult(
                null,
                "unavailable (not device owner; Android hides the WiFi MAC)",
            )
            else -> MacResult(normalized, "$normalized (wlan0)")
        }
    }

    private fun readWlan0Mac(): String? = runCatching {
        val bytes = NetworkInterface.getByName("wlan0")?.hardwareAddress ?: return null
        bytes.joinToString(":") { "%02x".format(it) }
    }.getOrNull()

    /** Normalizes any MAC representation to lowercase colon-separated, or null if invalid/dummy. */
    private fun normalizeMac(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val hex = raw.filter { it.isLetterOrDigit() }.lowercase()
        if (hex.length != 12) return null
        val normalized = hex.chunked(2).joinToString(":")
        if (normalized == DUMMY_MAC) return null
        return normalized
    }

    /** First non-loopback IPv4 address of any active interface, or null. */
    fun getLocalIpAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList().asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    /**
     * DNS resolution of [host]. Must be called off the main thread. Returns a human-readable
     * string of resolved IPs, or the failure reason.
     */
    fun resolveHost(host: String): String = runCatching {
        InetAddress.getAllByName(host)
            .joinToString(", ") { it.hostAddress ?: it.toString() }
            .ifEmpty { "no addresses" }
    }.getOrElse { e -> "unresolved (${e.javaClass.simpleName})" }
}
