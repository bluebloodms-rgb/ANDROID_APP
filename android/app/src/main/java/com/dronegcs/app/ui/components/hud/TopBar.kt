package com.dronegcs.app.ui.components.hud

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dronegcs.app.R
import com.dronegcs.app.domain.model.ConnectionState
import com.dronegcs.app.domain.model.FlightState
import com.dronegcs.app.domain.model.SelectionState
import com.dronegcs.app.domain.model.VideoSource
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.PanelHairline
import com.dronegcs.app.ui.theme.PanelTranslucent
import com.dronegcs.app.ui.theme.PhosphorGreen
import com.dronegcs.app.ui.theme.PhosphorGreenDim
import com.dronegcs.app.ui.components.hud.ChamferShape
import com.dronegcs.app.ui.theme.BackgroundDark
import com.dronegcs.app.ui.theme.scaled

/**
 * Compact top telemetry bar: telemetry chips plus the two stateful controls —
 * the Bluetooth status/connect chip and the RTSP video chip (icon with the
 * action word underneath, so both read as buttons).
 * Handles status-bar insets so it never draws under system UI on any Android version.
 */
@Composable
fun TopBar(
    modifier: Modifier = Modifier,
    flightState: FlightState,
    selection: SelectionState,
    modeDisplay: String = "---",
    videoSource: VideoSource = VideoSource.None,
    rtspPlaying: Boolean = false,
    rtspBuffering: Boolean = false,
    rtspError: String? = null,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onRtspClick: () -> Unit = {}
) {
    val connection = flightState.connectionState
    val isConnected = connection is ConnectionState.Connected
    val isConnecting = connection is ConnectionState.Connecting

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = BackgroundDark.copy(alpha = 0.85f)
    ) {
        // Small screens (Android 9 test phone, ~360 dp wide in landscape):
        // the old badge + 4 chips + CONNECT + videocam did not fit, forcing a
        // swipe. HDOP was dropped in favor of the AGL (rangefinder) chip, and
        // the badge + CONNECT text collapsed into one status chip (Bluetooth
        // icon with the action word under it, see below); compact spacing on
        // narrow widths keeps everything fitting without scrolling.
        BoxWithConstraints {
            // Compact below 560dp: covers small phones in landscape (e.g. a
            // 720p device at ~550-780dp) where the full-size row overflows.
            // 720p landscape phones report ~640dp width — well above the old
            // 560dp threshold, so they got the overflowing full-size row.
            // 700dp covers them (and everything smaller) with the compact row.
            val narrow = maxWidth < 700.dp
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = if (narrow) 4.dp else 8.dp),
            // NO horizontalScroll: a scrollable top bar hides the RTSP icon
            // off-screen (users had to swipe right to find it). The row must
            // always FIT; compact mode guarantees that on 720p landscape phones.
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 3.dp else 6.dp)
        ) {
            // Flight mode chip (Guided / AltHold / ... from HEARTBEAT custom_mode)
            // Always visible; shrinks on narrow screens instead of being removed.
            flightState.fcModeName?.let { mode ->
                Surface(
                    shape = ChamferShape(6.dp.scaled()),
                    color = if (flightState.isArmed) PhosphorGreenDim else PanelHairline
                ) {
                    Text(
                        text = mode,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (narrow) 9.sp else 11.sp,
                        color = Color(0xFFFFD54F),
                        modifier = Modifier.padding(
                            horizontal = if (narrow) 6.dp else 10.dp,
                            vertical = if (narrow) 3.dp else 4.dp
                        )
                    )
                }
            }

            // Manual/Auto chip — moved here from the bottom dock. Label comes
            // EXCLUSIVELY from the drone's periodic Md: echo ("---" until the
            // first status message arrives; never changed locally).
            Surface(
                shape = ChamferShape(6.dp.scaled()),
                border = BorderStroke(1.dp, AvionicsAmber),
                color = Color.Transparent
            ) {
                Text(
                    text = modeDisplay,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (narrow) 9.sp else 11.sp,
                    color = AvionicsAmber,
                    modifier = Modifier.padding(
                        horizontal = if (narrow) 6.dp else 10.dp,
                        vertical = if (narrow) 3.dp else 4.dp
                    )
                )
            }

            TelemetryWidget(
                iconRes = R.drawable.ic_battery,
                label = "BAT",
                value = flightState.battery?.let { "%.1f".format(it) } ?: "--",
                unit = "V",
                compact = narrow
            )
            TelemetryWidget(
                iconRes = R.drawable.ic_satellite,
                label = "SAT",
                value = flightState.satellites?.toString() ?: "--",
                compact = narrow
            )
            TelemetryWidget(
                iconRes = R.drawable.ic_altitude,
                label = "ALT",
                value = flightState.altitude?.let { "%.1f".format(it) } ?: "--",
                unit = "m",
                compact = narrow
            )
            // AGL: height Above Ground Level from the RANGEFINDER sensor.
            // Kept separate from barometric ALT — never overwritten by it.
            TelemetryWidget(
                iconRes = R.drawable.ic_location,
                label = "AGL",
                value = flightState.altitudeAgl?.let { "%.1f".format(it) } ?: "--",
                unit = "m",
                compact = narrow
            )
            // Compass heading (angle relative to north): AHRS2.yaw primary,
            // GLOBAL_POSITION_INT.hdg only as a stale-source fallback.
            TelemetryWidget(
                iconRes = R.drawable.ic_compass,
                label = "HDG",
                value = flightState.heading?.let { "${Math.round(it) % 360}°" } ?: "--",
                unit = flightState.headingCardinal ?: "",
                compact = narrow
            )

            // Selected AI target icon with the flight speed stacked beneath it, in
            // one narrow slot so the row keeps fitting without horizontal scroll.
            TargetSpeedChip(selection = selection, compact = narrow)

            Spacer(modifier = Modifier.width(4.dp))

            // Bluetooth status + connect control, in the slot where the old
            // CONNECT text button lived (the left-hand status badge was removed
            // to make room). Deliberately drawn as a BORDERED CHIP — status icon
            // with the action word underneath — so it reads as a button, while
            // the colour still reports state: red = no link, amber = connecting,
            // green = linked. Tap behaviour is unchanged: open the connect
            // dialog when not connected, disconnect when connected.
            val btShape = ChamferShape(6.dp.scaled())
            val btColor = when {
                isConnected -> PhosphorGreen
                isConnecting -> AvionicsAmber
                else -> AlertRed
            }
            Surface(
                modifier = Modifier
                    .clip(btShape)
                    .clickable(onClick = if (isConnected) onDisconnectClick else onConnectClick),
                shape = btShape,
                color = PanelTranslucent,
                border = BorderStroke(1.dp.scaled(), btColor)
            ) {
                val spinDeg = if (isConnecting) {
                    rememberInfiniteTransition(label = "btSpin").animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 1200, easing = LinearEasing)
                        ),
                        label = "btSpinDeg"
                    ).value
                } else {
                    0f
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(
                        horizontal = if (narrow) 6.dp.scaled() else 8.dp.scaled(),
                        vertical = if (narrow) 2.dp.scaled() else 3.dp.scaled()
                    )
                ) {
                    Icon(
                        imageVector = when {
                            isConnected -> Icons.Default.BluetoothConnected
                            isConnecting -> Icons.Default.BluetoothSearching
                            else -> Icons.Default.BluetoothDisabled
                        },
                        contentDescription = null, // the action word below is the label
                        tint = btColor,
                        modifier = Modifier
                            .size(if (narrow) 16.dp.scaled() else 18.dp.scaled())
                            .rotate(spinDeg)
                    )
                    Text(
                        text = when {
                            isConnected -> "DISCONNECT"
                            isConnecting -> "CONNECTING…"
                            else -> "CONNECT"
                        },
                        color = btColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (narrow) 8.sp else 9.sp
                    )
                }
            }

            // RTSP video chip — same construction as the Bluetooth chip above
            // (bordered chamfered surface, icon over the action word) so both
            // read as buttons. The colour reports the video pipeline state,
            // mirroring the status text inside the RTSP dialog:
            //   red = stream error, amber = buffering (spins) / starting,
            //   green = streaming, white = phone camera or no source.
            val videoShape = ChamferShape(6.dp.scaled())
            val videoTint = when {
                videoSource !is VideoSource.RtspStream -> Color.White
                rtspError != null -> AlertRed
                rtspBuffering || !rtspPlaying -> AvionicsAmber
                else -> PhosphorGreen
            }
            Surface(
                modifier = Modifier
                    .clip(videoShape)
                    .clickable(onClick = onRtspClick),
                shape = videoShape,
                color = PanelTranslucent,
                border = BorderStroke(1.dp.scaled(), videoTint)
            ) {
                val videoSpinDeg = if (videoSource is VideoSource.RtspStream &&
                    rtspBuffering && rtspError == null
                ) {
                    rememberInfiniteTransition(label = "rtspSpin").animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 1200, easing = LinearEasing)
                        ),
                        label = "rtspSpinDeg"
                    ).value
                } else {
                    0f
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(
                        horizontal = if (narrow) 6.dp.scaled() else 8.dp.scaled(),
                        vertical = if (narrow) 2.dp.scaled() else 3.dp.scaled()
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = null, // the action word below is the label
                        tint = videoTint,
                        modifier = Modifier
                            .size(if (narrow) 16.dp.scaled() else 18.dp.scaled())
                            .rotate(videoSpinDeg)
                    )
                    Text(
                        text = "RTSP",
                        color = videoTint,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (narrow) 8.sp else 9.sp
                    )
                }
            }
        }
    }
}
}