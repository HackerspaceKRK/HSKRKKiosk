package dog.alu.hskrkkiosk

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Full-screen overlay drawn above the WebView when there is an incoming or active call.
 *
 * The background layer is, in order of preference: the per-number RTSP camera (from
 * [ExtraCallOption.cameraRtspUrl], shown while ringing and in-call), the SIP remote video for a
 * video call, or an opaque navy fill. When a video layer is shown, the controls sit over a scrim so
 * the caller text and buttons stay legible. A "Door open" button is shown when the matched number
 * carries a [DoorOpenAction].
 */
@Composable
fun CallOverlay(
    state: CallUiState,
    option: ExtraCallOption?,
    doorStatus: DoorOpener.Status,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    onHangup: () -> Unit,
    onDoorOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cameraUrl = option?.cameraRtspUrl
    val hasVideoLayer = cameraUrl != null || (state is CallUiState.Active && state.hasVideo)

    Box(modifier = modifier.fillMaxSize()) {
        when {
            cameraUrl != null -> RtspVideo(cameraUrl, modifier = Modifier.fillMaxSize())
            state is CallUiState.Active && state.hasVideo -> RemoteVideo(modifier = Modifier.fillMaxSize())
        }

        // Backdrop: a dark vertical scrim over video (darker where text/buttons sit), or a near-opaque
        // navy fill when there is no video behind the controls.
        val backdrop = if (hasVideoLayer) {
            Modifier.background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xCC0D1B2A),
                        Color(0x330D1B2A),
                        Color(0x330D1B2A),
                        Color(0xDD0D1B2A),
                    ),
                ),
            )
        } else {
            Modifier.background(Color(0xF20D1B2A))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(backdrop)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(48.dp))
                // Status line — small, above the prominent caller name.
                Text(
                    text = when (state) {
                        is CallUiState.Incoming -> "Incoming call"
                        is CallUiState.Outgoing -> "Calling…"
                        is CallUiState.Active -> "In call"
                    },
                    color = Color(0xFF9FB3D1),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(12.dp))
                // Caller name — the dominant element on the call screen.
                Text(
                    text = callerDisplayName(state.remoteUri),
                    color = Color.White,
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                // Full SIP URI — small and muted, for reference.
                Text(
                    text = state.remoteUri,
                    color = Color(0x99CCD6F6),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Door-open button — available before and during the call when configured.
                if (option?.doorOpen != null) {
                    DoorButton(doorStatus, onDoorOpen)
                    Spacer(Modifier.height(20.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    when (state) {
                        is CallUiState.Incoming -> {
                            CallButton("Reject", Color(0xFFD32F2F), onReject)
                            CallButton("Answer", Color(0xFF2E7D32), onAnswer)
                        }
                        is CallUiState.Outgoing -> {
                            CallButton("Cancel", Color(0xFFD32F2F), onHangup)
                        }
                        is CallUiState.Active -> {
                            CallButton("Hang up", Color(0xFFD32F2F), onHangup)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Extracts the SIP user part (whatever precedes `@`) from a remote URI, used to key
 * [SipConfig.extraCallOptions]. Handles `"Alice" <sip:1001@host>`, `sip:1001@host;params`, and a
 * bare `sip:1001` without a host. Returns null if no SIP user can be found.
 */
fun sipUserPart(remoteUri: String): String? =
    (Regex("sip:([^@>;\\s]+)@").find(remoteUri)
        ?: Regex("sip:([^@>;\\s]+)").find(remoteUri))
        ?.groupValues?.get(1)
        ?.takeIf { it.isNotBlank() }

/**
 * Extracts a human-friendly caller name from a SIP remote URI. Handles
 * `"Alice" <sip:1001@host>`, `<sip:1001@host>`, `sip:1001@host;params`, and bare values.
 */
private fun callerDisplayName(remoteUri: String): String {
    Regex("\"([^\"]+)\"").find(remoteUri)?.groupValues?.get(1)
        ?.takeIf { it.isNotBlank() }?.let { return it }
    Regex("sip:([^@>;]+)").find(remoteUri)?.groupValues?.get(1)
        ?.takeIf { it.isNotBlank() }?.let { return it }
    return remoteUri
}

@Composable
private fun CallButton(label: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = color),
        modifier = Modifier.height(72.dp).width(140.dp),
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

/** Door-open button whose label reflects the latest [DoorOpener.Status]. */
@Composable
private fun DoorButton(status: DoorOpener.Status, onClick: () -> Unit) {
    val (label, color) = when (status) {
        DoorOpener.Status.Idle -> "Open door" to Color(0xFF1565C0)
        DoorOpener.Status.Opening -> "Opening…" to Color(0xFF1565C0)
        DoorOpener.Status.Ok -> "Opened ✓" to Color(0xFF2E7D32)
        DoorOpener.Status.Failed -> "Failed ✗" to Color(0xFFD32F2F)
    }
    Button(
        onClick = onClick,
        enabled = status != DoorOpener.Status.Opening,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color),
        modifier = Modifier.height(64.dp).width(220.dp),
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * Plays an RTSP camera stream full-screen. The player is keyed on [url] so it survives the
 * ringing → active recomposition without restarting, and is muted so it never contends with the
 * SIP call's audio routing.
 */
@OptIn(UnstableApi::class)
@Composable
private fun RtspVideo(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val player = remember(url) {
        // Minimise live latency: ExoPlayer's defaults buffer for VOD. Keep the buffer tiny and start
        // playback as soon as a frame is available, prioritising recency over smoothness.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 100,
                /* maxBufferMs = */ 500,
                /* bufferForPlaybackMs = */ 50,
                /* bufferForPlaybackAfterRebufferMs = */ 100,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
            .apply {
                val source = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .createMediaSource(MediaItem.fromUri(url))
                setMediaSource(source)
                volume = 0f
                // Skip past any accumulated buffer toward the live edge after a stall.
                setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                playWhenReady = true
                prepare()
            }
    }
    DisposableEffect(url) {
        onDispose { player.release() }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                this.player = player
            }
        },
    )
}

/**
 * Renders the incoming SIP video. The [SurfaceView]'s [android.view.Surface] is pushed to pjsua2's
 * video window while valid, and detached when destroyed.
 */
@Composable
private fun RemoteVideo(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        SipService.setIncomingVideoSurface(holder.surface)
                    }

                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {
                        SipService.setIncomingVideoSurface(h.surface)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        SipService.setIncomingVideoSurface(null)
                    }
                })
            }
        },
    )
}
