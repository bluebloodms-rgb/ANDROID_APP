package com.dronegcs.app.ui.components.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dronegcs.app.domain.model.MAX_PITCH
import com.dronegcs.app.domain.model.MIN_PITCH
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.PhosphorGreen
import com.dronegcs.app.ui.theme.PhosphorGreenDim
import com.dronegcs.app.ui.theme.scaled
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Degrees a single tap on +/- moves, scaled by camera zoom: the operator
 * needs a coarse nudge at wide angle and 1° precision once zoomed in.
 * Integer steps only — [PitchSlider] commits whole degrees, so fractional
 * steps would round into irregular jumps.
 *
 * | zoom | 1.0..2.0 | 2.0..5.0 | 5.0..10.0 |
 * |------|----------|----------|-----------|
 * | step | 3°       | 2°       | 1°        |
 */
fun pitchTapStepDeg(zoom: Float): Float = when {
    zoom >= 5f -> 1f
    zoom > 2f -> 2f
    else -> 3f
}

/** Slow phase of the hold ramp: fine enough to frame with, and easy to stop. */
private const val RAMP_FINE_STEP_DEG = 0.5f
private const val RAMP_FINE_INTERVAL_MS = 100L
private const val RAMP_FINE_FOR_MS = 1_000L

/** Fast phase: long travels finish quickly without flooding the link. */
private const val RAMP_COARSE_STEP_DEG = 1f
private const val RAMP_COARSE_INTERVAL_MS = 60L

/**
 * Vertical pitch slider (-90..+90 degrees).
 *
 * Mobile-first: compact edge panel; the track fills the available height
 * (no fixed 300 dp) and the current value is shown under the track.
 *
 * Three ways to move it, because one at 1 degree per tap cannot reach 45 in a
 * usable number of taps and a raw pixel drag cannot land on an exact angle:
 *
 *  - **Hold the arrow buttons** to ramp. A press nudges [pitchTapStepDeg]
 *    degrees for the current zoom (3° wide, 2° mid, 1° from zoom 5), then holds
 *    repeat at 0.5 deg / 100 ms for a second and 1 deg / 60 ms after, so 0 -> 45
 *    is a single ~3 s press. This restores the auto-repeat the Python desktop
 *    app had (ui/slider_buttons_pitch.py) and the first Android rewrite dropped.
 *  - **Drag the track** and the draft follows the finger live; on release the
 *    value snaps to the nearest whole degree, so a drag always commits a
 *    predictable angle instead of wherever the finger happened to stop.
 *  - **Tap the track** to jump straight to that angle, snapped to 1 degree.
 *
 * Semantics: top of track = +90 (gimbal up, red), bottom = -90 (blue).
 *
 * [onPitchChange] reports (value, isRamping) so the caller can decide whether a
 * change warrants a send: ramp steps are smaller than the send threshold on
 * purpose and must not be filtered out.
 */
@Composable
fun PitchSlider(
    modifier: Modifier = Modifier,
    pitch: Float,
    onPitchChange: (Float, Boolean) -> Unit,
    enabled: Boolean = true,
    zoom: Float = 1f
) {
    // Always-current state inside gesture/launch lambdas (no stale closures)
    val currentPitch by rememberUpdatedState(pitch)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnChange by rememberUpdatedState(onPitchChange)
    val currentZoom by rememberUpdatedState(zoom)

    var trackHeightPx by remember { mutableFloatStateOf(1f) }
    // Live drag value so the thumb follows the finger; committed on release.
    var dragDraft by remember { mutableStateOf<Float?>(null) }
    val density = LocalDensity.current
    val thumbSizeDp = 34.dp.scaled()
    val thumbSizePx = with(density) { thumbSizeDp.toPx() }

    val shownPitch = dragDraft ?: pitch

    // Snap to a whole degree. A drag lands wherever the finger stopped, so
    // without this it commits fractions like 76.8° — exactly the imprecision the
    // operator is trying to escape. The ramp does NOT go through here (it needs
    // its 0.5° steps), so ramp values stay fractional by design.
    fun commit(value: Float) = currentOnChange(
        value.coerceIn(MIN_PITCH, MAX_PITCH).roundToInt().toFloat(),
        false
    )

    // Single increment per ramp tick. The TIMING belongs to RampButton's coroutine
    // (which delays between ticks) — this must not loop on its own, or two
    // unthrottled loops race and the ramp runs at thousands of sends/sec.
    fun ramp(stepDeg: Float) {
        if (!currentEnabled) return
        val next = (currentPitch + stepDeg).coerceIn(MIN_PITCH, MAX_PITCH)
        if (next == currentPitch) return // already at the end of travel
        currentOnChange(next, true)
    }

    Column(
        modifier = modifier.padding(vertical = 10.dp.scaled()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp.scaled())
    ) {
        RampButton(
            icon = Icons.Default.ExpandLess,
            description = "Increase pitch",
            enabled = currentEnabled && pitch < MAX_PITCH,
            // Press nudges a zoom-scaled number of degrees, then holding ramps
            // (Windows parity).
            onPress = {
                if (!currentEnabled) return@RampButton
                commit(currentPitch + pitchTapStepDeg(currentZoom))
            },
            onRamp = { ramp(it) },
            direction = 1
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .width(30.dp.scaled())
                .clip(RoundedCornerShape(10.dp.scaled()))
                .background(
                    Brush.verticalGradient(
                        0f to AlertRed,   // +90 (top)
                        0.5f to PhosphorGreenDim,
                        1f to PhosphorGreen    // -90 (bottom)
                    )
                )
                .pointerInput(currentEnabled) {
                    if (currentEnabled) {
                        detectTapGestures { offset ->
                            val frac = 1f - (offset.y / size.height.toFloat())
                            commit(MIN_PITCH + frac * (MAX_PITCH - MIN_PITCH))
                        }
                    }
                }
                .pointerInput(currentEnabled) {
                    if (!currentEnabled) return@pointerInput
                    val degPerPx = (MAX_PITCH - MIN_PITCH) / trackHeightPx
                    // Local draft during the drag: the thumb tracks the finger but
                    // nothing is committed or sent until release, when it snaps
                    // to a whole degree.
                    var draft = 0f
                    var dragging = false
                    detectVerticalDragGestures(
                        onDragStart = { start ->
                            dragging = true
                            draft = currentPitch
                            dragDraft = currentPitch
                            val frac = 1f - (start.y / size.height.toFloat())
                            // Seed from the touched position so the thumb does not
                            // jump on the first pixel of movement.
                            draft = MIN_PITCH + frac * (MAX_PITCH - MIN_PITCH)
                            dragDraft = draft
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            draft = (draft - dragAmount * degPerPx)
                                .coerceIn(MIN_PITCH, MAX_PITCH)
                            dragDraft = draft
                        },
                        onDragEnd = {
                            if (!dragging) return@detectVerticalDragGestures
                            dragging = false
                            dragDraft = null
                            // Snap to a whole degree so a drag always lands on a
                            // predictable angle rather than a fractional one.
                            commit(draft)
                        },
                        onDragCancel = {
                            dragging = false
                            dragDraft = null
                        }
                    )
                }
                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
        ) {
            val frac = ((shownPitch - MIN_PITCH) / (MAX_PITCH - MIN_PITCH)).coerceIn(0f, 1f)
            val travel = (trackHeightPx - thumbSizePx).coerceAtLeast(0f)
            val thumbY = with(density) { ((1f - frac) * travel).toDp() }
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = thumbY)
                    .size(thumbSizeDp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }

        Text(
            text = "%.0f\u00b0".format(shownPitch),
            color = AvionicsAmber,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )

        RampButton(
            icon = Icons.Default.ExpandMore,
            description = "Decrease pitch",
            enabled = currentEnabled && pitch > MIN_PITCH,
            onPress = {
                if (!currentEnabled) return@RampButton
                commit(currentPitch - pitchTapStepDeg(currentZoom))
            },
            onRamp = { ramp(it) },
            direction = -1
        )
    }
}

/**
 * Arrow button that nudges once on press and then ramps while held.
 *
 * The ramp accelerates: a fine phase first so a short hold stays easy to stop on
 * an exact degree, then a coarse phase so a long travel (0 -> 45) finishes in a
 * few seconds. Repeats are sent on a coroutine that is cancelled on release, so
 * letting go stops immediately — the same behaviour as the Python desktop app's
 * QTimer auto-repeat.
 */
@Composable
private fun RampButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onPress: () -> Unit,
    // Receives the SIGNED step for the current phase: |step| is the size, the
    // sign is the direction. Passing only a direction and hardcoding the size
    // here is why the coarse phase changed the interval but never the step.
    onRamp: (Float) -> Unit,   // signed step: |size|, direction
    direction: Int
) {
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    val currentOnRamp by rememberUpdatedState(onRamp)
    val currentOnPress by rememberUpdatedState(onPress)
    val currentEnabled by rememberUpdatedState(enabled)

    // One pointerInput for the whole interaction: press, hold-detection, ramp
    // start/stop. Two separate blocks raced each other in an earlier attempt —
    // the release handler could cancel a ramp the press block had not started.
    Box(
        modifier = Modifier
            .size(44.dp.scaled())
            .clip(RoundedCornerShape(8.dp.scaled()))
            .background(
                if (held) AvionicsAmber.copy(alpha = 0.28f)
                else Color.White.copy(alpha = 0.06f)
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) {
                        // Swallow the gesture so a disabled button does nothing.
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    currentOnPress()
                    down.consume()
                    held = true

                    // Accelerating repeat in one coroutine, owned by this gesture:
                    // fine (0.5 deg / 100 ms) for the first second so a short hold
                    // is easy to stop on an exact degree, then coarse (1 deg /
                    // 60 ms) so a long travel (0 -> 45) finishes in a few seconds.
                    val ramp = scope.launch {
                        var elapsedMs = 0L
                        while (true) {
                            // Wall-clock decides the phase, not a counter that only
                            // the fine branch advances — otherwise the coarse
                            // phase is never reached.
                            val coarse = elapsedMs >= RAMP_FINE_FOR_MS
                            if (coarse) {
                                delay(RAMP_COARSE_INTERVAL_MS)
                                elapsedMs += RAMP_COARSE_INTERVAL_MS
                                currentOnRamp(RAMP_COARSE_STEP_DEG * direction)
                            } else {
                                delay(RAMP_FINE_INTERVAL_MS)
                                elapsedMs += RAMP_FINE_INTERVAL_MS
                                currentOnRamp(RAMP_FINE_STEP_DEG * direction)
                            }
                        }
                    }

                    // Stay here until the finger lifts; cancels the ramp with scope.
                    do {
                        val event = awaitPointerEvent()
                        val stillDown = event.changes.any { it.id == down.id && it.pressed }
                    } while (stillDown)

                    ramp.cancel()
                    held = false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) Color.White else Color.White.copy(alpha = 0.35f),
            modifier = Modifier.size(22.dp.scaled())
        )
    }
}