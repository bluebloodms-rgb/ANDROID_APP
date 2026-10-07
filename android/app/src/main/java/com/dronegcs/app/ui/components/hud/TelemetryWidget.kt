package com.dronegcs.app.ui.components.hud

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dronegcs.app.ui.theme.scaled
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.ElectricBlue
import com.dronegcs.app.ui.theme.PanelHairline
import com.dronegcs.app.ui.theme.PanelTranslucent
import com.dronegcs.app.ui.theme.PhosphorGreen

/**
 * Individual telemetry widget for the top bar
 */
@Composable
fun TelemetryWidget(
    modifier: Modifier = Modifier,
    iconRes: Int,
    label: String,
    value: String,
    unit: String = "",
    color: androidx.compose.ui.graphics.Color = ElectricBlue,
    compact: Boolean = false
) {
    Surface(
        modifier = modifier
            .padding(horizontal = if (compact) 1.dp.scaled() else 4.dp.scaled(), vertical = 4.dp.scaled()),
        shape = ChamferShape(if (compact) 5.dp.scaled() else 8.dp.scaled()),
        color = PanelTranslucent,
        border = BorderStroke(1.dp.scaled(), PanelHairline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 4.dp.scaled() else 8.dp.scaled(), vertical = 4.dp.scaled()),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp.scaled() else 6.dp.scaled()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(if (compact) 14.dp.scaled() else 20.dp.scaled())
            )
            Column {
                Text(
                    text = label,
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = if (compact) 8.sp else 10.sp
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(2.dp.scaled())
                ) {
                    Text(
                        text = value,
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = color,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 11.sp else 14.sp
                    )
                    if (unit.isNotBlank()) {
                        Text(
                            text = unit,
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = if (compact) 8.sp else 10.sp
                        )
                    }
                }
            }
        }
    }
}

/**
 * Connection status badge for top bar
 */
@Composable
fun ConnectionStatusBadge(
    isConnected: Boolean,
    isConnecting: Boolean,
    deviceName: String? = null,
    compact: Boolean = false
) {
    val (color, text) = when {
        isConnected -> PhosphorGreen to (if (compact) "LINK" else (deviceName ?: "LINK"))
        isConnecting -> AvionicsAmber to "SYNC…"
        else -> AlertRed to "NO LINK"
    }

    // "Alive" pulse: the single dot gently grows/shrinks while connected.
    val infiniteTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "connPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.15f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(durationMillis = 900, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "connPulseScale"
    )
    val dotScale = if (isConnected) pulseScale else 1f

    Surface(
        modifier = Modifier
            .padding(horizontal = if (compact) 2.dp.scaled() else 8.dp.scaled())
            .height(28.dp.scaled()),
        shape = ChamferShape(8.dp.scaled()),
        color = PanelTranslucent,
        border = BorderStroke(1.dp.scaled(), PanelHairline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 6.dp.scaled() else 10.dp.scaled()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(10.dp.scaled())
                    .scale(dotScale)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(color)
            )
            androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(6.dp.scaled()))
            Text(
                text = text,
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp
            )
        }
    }
}

/**
 * Mode badge showing flight mode
 */
@Composable
fun ModeBadge(mode: String) {
    val (color, bgColor) = when (mode.uppercase()) {
        "MANUAL" -> PhosphorGreen to PhosphorGreen.copy(alpha = 0.8f)
        "AUTO", "AUTOMATIC" -> AvionicsAmber to AvionicsAmber.copy(alpha = 0.8f)
        else -> androidx.compose.ui.graphics.Color(0xFF888888) to androidx.compose.ui.graphics.Color(0xCC888888)
    }

    Surface(
        modifier = Modifier
            .padding(horizontal = 8.dp.scaled())
            .height(28.dp.scaled()),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp.scaled()),
        color = bgColor
    ) {
        Text(
            text = mode,
            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 10.dp.scaled()).fillMaxHeight().wrapContentWidth()
        )
    }
}