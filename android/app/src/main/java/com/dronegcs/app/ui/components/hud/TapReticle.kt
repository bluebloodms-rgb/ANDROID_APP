package com.dronegcs.app.ui.components.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.dronegcs.app.ui.theme.scaled

/**
 * Reticle drawn at the last video-tap position (mirrors the Windows app's cornerRect overlay).
 * positionFraction is normalized (0..1) relative to the parent bounds.
 */
@Composable
fun TapReticle(
    positionFraction: Offset?,
    modifier: Modifier = Modifier.fillMaxSize(),
    color: Color = Color(0xFF00FF78)
) {
    if (positionFraction == null) return
    // Scale in the composable scope: the Canvas body is DrawScope, where the
    // @Composable Dp.scaled() is not callable.
    val density = LocalDensity.current
    val halfPx = with(density) { 26.dp.scaled().toPx() }
    val armPx = with(density) { 11.dp.scaled().toPx() }
    val strokePx = with(density) { 4.dp.scaled().toPx() }
    val dotRadiusPx = with(density) { 6.dp.scaled().toPx() }
    val dotStrokePx = with(density) { 2.dp.scaled().toPx() }

    Canvas(modifier = modifier) {
        val cx = size.width * positionFraction.x
        val cy = size.height * positionFraction.y
        val half = halfPx
        val arm = armPx
        val stroke = strokePx

        // Four corner brackets around the tapped point.
        val corners = listOf(
            listOf(Offset(cx - half, cy - half), Offset(cx - half + arm, cy - half), Offset(cx - half, cy - half + arm)),
            listOf(Offset(cx + half, cy - half), Offset(cx + half - arm, cy - half), Offset(cx + half, cy - half + arm)),
            listOf(Offset(cx - half, cy + half), Offset(cx - half + arm, cy + half), Offset(cx - half, cy + half - arm)),
            listOf(Offset(cx + half, cy + half), Offset(cx + half - arm, cy + half), Offset(cx + half, cy + half - arm))
        )
        corners.forEach { (a, b, c) ->
            drawLine(color, a, b, strokeWidth = stroke)
            drawLine(color, a, c, strokeWidth = stroke)
        }
        drawCircle(
            color = color.copy(alpha = 0.6f),
            radius = dotRadiusPx,
            center = Offset(cx, cy),
            style = Stroke(width = dotStrokePx)
        )
    }
}