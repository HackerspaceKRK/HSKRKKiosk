package dog.alu.hskrkkiosk

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Configuration fetched from `http://hskrk-kiosk.internal:5068/cfg_<mac>.json`.
 *
 * For now it carries the URL to display and whether to enable screen pinning. Unknown fields
 * are ignored by the lenient Json parser in [ConfigRepository], so the schema can grow.
 */
@Serializable
data class KioskConfig(
    val url: String,
    @SerialName("screen_pinning") val screenPinning: Boolean = false,
    val sip: SipConfig? = null,
)

/**
 * Optional SIP account. When present and [enabled], the kiosk registers to the SIP server and
 * shows an answer/reject overlay for incoming calls.
 *
 * `idUri` is derived as `sip:username@domain`; the registrar as `sip:domain[:port][;transport=…]`.
 */
@Serializable
data class SipConfig(
    val username: String,
    val password: String,
    val domain: String,
    val port: Int = 5060,
    /** "udp" or "tcp" (TLS is not built into this kiosk). */
    val transport: String = "udp",
    val enabled: Boolean = true,
    /**
     * Capture (microphone) device names to avoid — used to disable non-functional mics. Matched
     * case-insensitively as substrings against the pjsua2 audio device name.
     */
    @SerialName("audio_input_device_blacklist")
    val audioInputDeviceBlacklist: List<String> = emptyList(),
    /**
     * Per-number extras keyed by the SIP user part (whatever precedes `@`, e.g. `1001` from
     * `sip:1001@pbx`). When a call is placed to or received from a matching number, the kiosk shows
     * that number's camera feed and/or a door-open button on the call overlay.
     */
    @SerialName("extra_call_options")
    val extraCallOptions: Map<String, ExtraCallOption> = emptyMap(),
)

/**
 * Extra behaviour for a specific call peer. Both fields are optional: a number may have a camera,
 * a door, both, or (pointlessly) neither.
 */
@Serializable
data class ExtraCallOption(
    /** RTSP URL of the camera shown full-screen behind the call UI while ringing and in-call. */
    @SerialName("camera_rtsp_url") val cameraRtspUrl: String? = null,
    /** When present, a "Door open" button is shown that fires [DoorOpenAction]. */
    @SerialName("door_open") val doorOpen: DoorOpenAction? = null,
)

/** A single HTTP request fired when the door-open button is pressed. */
@Serializable
data class DoorOpenAction(
    val url: String,
    /** HTTP method, e.g. "POST" or "GET". */
    val method: String = "POST",
)
