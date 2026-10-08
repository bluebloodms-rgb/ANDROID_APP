package com.dronegcs.app.ui.components.controls

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dronegcs.app.ui.components.hud.ChamferShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import com.dronegcs.app.domain.model.Command
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.PanelHairline
import com.dronegcs.app.ui.theme.PanelTranslucent
import com.dronegcs.app.ui.theme.PhosphorGreen
import com.dronegcs.app.ui.theme.PhosphorGreenDim
import com.dronegcs.app.ui.theme.scaled

/**
 * Mobile-first slim bottom dock (replaces the always-visible Windows-style panel).
 *
 * [expand] | START | CANCEL | MODE
 *
 * The full PID / speed / target panel slides up above this dock (slider-style),
 * toggled by [onExpandClick]; [expanded] flips the chevron.
 *
 * [modeDisplay] renders as a SEGMENTED state inside the SWITCH button: both
 * "MANUAL" and "AUTO" are always shown side by side, the drone-echoed one gets
 * the border + bold text + its status colour (green / amber) and the other is
 * faded ("---" until the first Md: echo leaves both faded, no border). The
 * active segment NEVER changes locally — only the drone's periodic Md: echo
 * moves it. Tapping the button sends the opposite mode.
 */
@Composable
fun ControlDock(
    modifier: Modifier = Modifier,
    isConnected: Boolean,
    expanded: Boolean = false,
    startEnabled: Boolean = true,
    startSending: Boolean = false,
    modeDisplay: String = "---",
    onStartClick: () -> Unit,
    onCancelClick: () -> Unit,
    onSwitchModeClick: () -> Unit,
    onExpandClick: () -> Unit
) {

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = PanelTranslucent
    ) {
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .fillMaxWidth()
                .height(64.dp.scaled())
                .padding(horizontal = 8.dp.scaled()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp.scaled())
        ) {
            IconButton(
                onClick = onExpandClick,
                modifier = Modifier.size(44.dp.scaled())
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                    contentDescription = "More controls",
                    tint = AvionicsAmber,
                    modifier = Modifier.size(28.dp.scaled())
                )
            }

            DockButton(
                // Fully drone-driven: RUNNING only while the drone reports Op:2.
                // "SENDING…" is a brief hint between tap and the drone's echo.
                label = {
                    Text(
                        text = when {
                            !startEnabled -> "RUNNING"
                            startSending -> "SENDING…"
                            else -> "START"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1
                    )
                },
                container = PhosphorGreenDim,
                enabled = isConnected && startEnabled,
                onClick = onStartClick,
                modifier = Modifier.weight(1f)
            )
            DockButton(
                label = {
                    Text(
                        text = "CANCEL",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1
                    )
                },
                container = AlertRed,
                enabled = isConnected,
                onClick = onCancelClick,
                modifier = Modifier.weight(1f)
            )
            // MODE SWITCHER: sends the mode-change command (MAN<->AUTO). The
            // button shows BOTH states side by side; the drone-echoed one gets
            // the border + bold text + status colour (green = MANUAL, amber =
            // AUTO) and the other is faded — so the ACTIVE state is what the
            // eye reads. "---" (no echo yet) leaves both faded with no border.
            // The active segment flips only when the drone's periodic Md: echo
            // confirms the change — never locally.
            DockButton(
                label = {
                    ModeSegment(
                        name = "MANUAL",
                        active = modeDisplay == "MANUAL",
                        activeTint = PhosphorGreen,
                        modifier = Modifier.weight(1f)
                    )
                    ModeSegment(
                        name = "AUTO",
                        active = modeDisplay == "AUTO",
                        activeTint = AvionicsAmber,
                        modifier = Modifier.weight(1f)
                    )
                },
                container = PanelTranslucent,
                enabled = isConnected,
                border = BorderStroke(1.dp.scaled(), Color.White.copy(alpha = 0.5f)),
                onClick = onSwitchModeClick,
                modifier = Modifier.weight(1f),
                // The mode button hands almost all of its height to the
                // segments so the active border can span a half of the button
                // instead of being squeezed around the text.
                contentPadding = PaddingValues(horizontal = 4.dp.scaled(), vertical = 0.dp)
            )
        }
    }
}

@Composable
private fun DockButton(
    label: @Composable RowScope.() -> Unit,
    container: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
    textColor: Color = Color.White,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding
) {
    // --- Tap feedback animation -------------------------------------------
    // Material's ripple only shows while the finger is DOWN, so it is gone by
    // the time the user lifts it and cannot answer "what did I just tap?".
    // On press -> RELEASE we fire a short pulse that plays AFTER lift-off:
    // bright flash + glowing outline + quick scale bounce (~320 ms).
    // NOTE: applied as modifiers directly on the Button — identical layout
    // and sizing as before the animation was introduced.
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    var wasPressed by remember { mutableStateOf(false) }
    val pulse = remember { Animatable(0f) }

    LaunchedEffect(pressed) {
        if (!pressed && wasPressed) {
            // Released: play the pulse now (1 = fully lit, 0 = idle).
            pulse.snapTo(1f)
            pulse.animateTo(0f, animationSpec = tween(durationMillis = 320))
        }
        wasPressed = pressed
    }

    val scale = if (pressed) 0.94f else 1f - 0.06f * pulse.value

    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .width(120.dp.scaled())
            .height(44.dp.scaled())
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawWithContent {
                drawContent()
                if (pulse.value > 0f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.45f * pulse.value),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
                    )
                }
            },
        shape = ChamferShape(8.dp.scaled()),
        border = if (pulse.value > 0f) {
            BorderStroke(2.dp, textColor.copy(alpha = pulse.value))
        } else {
            border
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = textColor,
            disabledContainerColor = container.copy(alpha = 0.35f),
            disabledContentColor = textColor.copy(alpha = 0.4f)
        ),
        contentPadding = contentPadding
    ) {
        label()
        if (!enabled) Spacer(Modifier.size(0.dp))
    }
}

/**
 * One half of the segmented mode display: "MANUAL" / "AUTO".
 *
 * The ACTIVE state (the one the drone's Md: echo confirms) gets a chamfered
 * border that fills its whole half of the button (small inset from the
 * edges), bold weight and its status colour; the other state fades to 35%
 * white. With no echo at all ("---") neither is active, so both simply sit
 * faded and unbordered.
 */
@Composable
private fun RowScope.ModeSegment(
    name: String,
    active: Boolean,
    activeTint: Color,
    modifier: Modifier = Modifier
) {
    // The Box fills its half-slot (weight × the button's inner height, which
    // the mode DockButton opens up with vertical contentPadding = 0) so the
    // active border turns a half of the button into the border instead of
    // hugging the text.
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(3.dp.scaled())
            .then(
                if (active) {
                    Modifier.border(
                        2.dp.scaled(),
                        activeTint,
                        ChamferShape(6.dp.scaled())
                    )
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = name,
            color = if (active) activeTint else Color.White.copy(alpha = 0.35f),
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            fontSize = 12.sp,
            maxLines = 1
        )
    }
}
