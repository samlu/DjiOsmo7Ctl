package com.a0soft.gphone.om7ctl.ui.control

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.om7.control.AxisSpeed
import com.a0soft.gphone.om7ctl.om7.control.GimbalController
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

private const val CENTER_HOLD_RADIUS = 0.25f
private const val CENTER_HOLD_MS = 600L

@Composable
fun JoystickPanel(
    controlsEnabled: Boolean,
    rollEnabled: Boolean,
    commandedSpeed: AxisSpeed,
    onYawPitch: (Float, Float) -> Unit,
    onYawPitchRelease: () -> Unit,
    onRoll: (Float) -> Unit,
    onRollRelease: () -> Unit,
    onRecenter: () -> Unit,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val currentYawPitchRelease by rememberUpdatedState(onYawPitchRelease)
    val currentRollRelease by rememberUpdatedState(onRollRelease)

    DisposableEffect(Unit) {
        onDispose {
            currentYawPitchRelease()
            currentRollRelease()
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Om7Colors.Surface),
        shape = RoundedCornerShape(14.dp),
    ) {
        if (isCompact) {
            // Landscape side-by-side layout: Thumbstick left + live speed & Roll rocker right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Thumbstick2D(
                        enabled = controlsEnabled,
                        stickSize = 140.dp,
                        onVector = onYawPitch,
                        onRelease = onYawPitchRelease,
                        onCenterHoldRecenter = onRecenter,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.joystick_center_recenter_hint),
                        fontSize = 10.sp,
                        color = Om7Colors.OnSurfaceMuted,
                        textAlign = TextAlign.Center,
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.joystick_yaw_pitch),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.YawAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            R.string.joystick_output_fmt,
                            commandedSpeed.yawDps,
                            commandedSpeed.pitchDps,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Om7Colors.OnSurfaceMuted,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.joystick_roll),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.RollAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    RollSpringRocker(
                        enabled = rollEnabled,
                        rockerHeight = 40.dp,
                        onRoll = onRoll,
                        onRelease = onRollRelease,
                    )
                    if (!rollEnabled && controlsEnabled) {
                        Text(
                            text = stringResource(R.string.hint_experimental_required),
                            style = MaterialTheme.typography.labelSmall,
                            color = Om7Colors.WarnAmber,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.joystick_roll_output_fmt, commandedSpeed.rollDps),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Om7Colors.OnSurfaceMuted,
                        )
                    }
                }
            }
        } else {
            // Portrait stacked layout sized to keep all controls visible on one screen
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "${stringResource(R.string.joystick_yaw_pitch)} · ${stringResource(R.string.joystick_center_recenter_hint)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Om7Colors.YawAccent,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))

                Thumbstick2D(
                    enabled = controlsEnabled,
                    stickSize = 164.dp,
                    onVector = onYawPitch,
                    onRelease = onYawPitchRelease,
                    onCenterHoldRecenter = onRecenter,
                )

                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.joystick_output_fmt,
                        commandedSpeed.yawDps,
                        commandedSpeed.pitchDps,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = Om7Colors.OnSurfaceMuted,
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.joystick_roll),
                    style = MaterialTheme.typography.labelSmall,
                    color = Om7Colors.RollAccent,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))

                RollSpringRocker(
                    enabled = rollEnabled,
                    rockerHeight = 44.dp,
                    onRoll = onRoll,
                    onRelease = onRollRelease,
                )

                if (!rollEnabled && controlsEnabled) {
                    Text(
                        text = stringResource(R.string.hint_experimental_required),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.WarnAmber,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.joystick_roll_output_fmt, commandedSpeed.rollDps),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Om7Colors.OnSurfaceMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun Thumbstick2D(
    enabled: Boolean,
    stickSize: Dp,
    onVector: (Float, Float) -> Unit,
    onRelease: () -> Unit,
    onCenterHoldRecenter: () -> Unit,
) {
    var knobX by remember { mutableFloatStateOf(0f) }
    var knobY by remember { mutableFloatStateOf(0f) }
    var centerHoldProgress by remember { mutableFloatStateOf(0f) }
    val currentOnVector by rememberUpdatedState(onVector)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val currentOnCenterHoldRecenter by rememberUpdatedState(onCenterHoldRecenter)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    Canvas(
        modifier = Modifier
            .size(stickSize)
            .alpha(if (enabled) 1f else 0.4f)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxRadius = (minOf(size.width, size.height) / 2f) - 20.dp.toPx()

                    var holdJob: Job? = null
                    var recenterTriggered = false

                    fun normFrom(pos: Offset): Pair<Float, Float> {
                        val dx = pos.x - center.x
                        val dy = center.y - pos.y // Up = +tilt
                        val dist = hypot(dx, dy)
                        val clampedDist = dist.coerceAtMost(maxRadius)
                        val scale = if (dist > 0f) clampedDist / dist else 0f
                        val nx = if (maxRadius > 0f) (dx * scale) / maxRadius else 0f
                        val ny = if (maxRadius > 0f) (dy * scale) / maxRadius else 0f
                        return nx to ny
                    }

                    fun cancelCenterHold() {
                        holdJob?.cancel()
                        holdJob = null
                        centerHoldProgress = 0f
                    }

                    fun updateFrom(pos: Offset, isInitialDown: Boolean) {
                        val (nx, ny) = normFrom(pos)
                        val mag = hypot(nx, ny)

                        if (isInitialDown && mag <= CENTER_HOLD_RADIUS) {
                            knobX = nx
                            knobY = ny
                            holdJob = scope.launch {
                                val stepMs = 30L
                                var elapsed = 0L
                                while (elapsed < CENTER_HOLD_MS) {
                                    delay(stepMs)
                                    elapsed += stepMs
                                    centerHoldProgress = (elapsed.toFloat() / CENTER_HOLD_MS).coerceIn(0f, 1f)
                                }
                                recenterTriggered = true
                                centerHoldProgress = 0f
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnRelease()
                                currentOnCenterHoldRecenter()
                            }
                            return
                        }

                        if (recenterTriggered) {
                            return
                        }

                        // While inside center-hold ring awaiting long-press, don't emit joystick velocity.
                        if (holdJob?.isActive == true && mag <= CENTER_HOLD_RADIUS) {
                            knobX = nx
                            knobY = ny
                            return
                        }

                        if (mag > CENTER_HOLD_RADIUS) {
                            cancelCenterHold()
                        }
                        knobX = nx
                        knobY = ny
                        currentOnVector(nx, ny)
                    }

                    try {
                        updateFrom(down.position, isInitialDown = true)
                        drag(down.id) { change ->
                            change.consume()
                            updateFrom(change.position, isInitialDown = false)
                        }
                    } finally {
                        cancelCenterHold()
                        knobX = 0f
                        knobY = 0f
                        // Always release manual joystick source so velocity can never get stuck.
                        currentOnRelease()
                    }
                }
            },
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f - 4.dp.toPx()
        val puckRadius = if (size.minDimension < 155.dp.toPx()) 17.dp.toPx() else 21.dp.toPx()
        val puckMax = radius - puckRadius

        drawCircle(color = Om7Colors.SurfaceElevated, radius = radius, center = center)
        drawCircle(
            color = Om7Colors.OnSurfaceMuted.copy(alpha = 0.35f),
            radius = radius,
            center = center,
            style = Stroke(width = 2.dp.toPx()),
        )
        drawLine(
            color = Om7Colors.OnSurfaceMuted.copy(alpha = 0.2f),
            start = Offset(center.x - radius, center.y),
            end = Offset(center.x + radius, center.y),
            strokeWidth = 1.dp.toPx(),
        )
        drawLine(
            color = Om7Colors.OnSurfaceMuted.copy(alpha = 0.2f),
            start = Offset(center.x, center.y - radius),
            end = Offset(center.x, center.y + radius),
            strokeWidth = 1.dp.toPx(),
        )
        drawCircle(
            color = Om7Colors.YawAccent.copy(alpha = 0.35f),
            radius = puckMax * GimbalController.JOYSTICK_DEADZONE,
            center = center,
            style = Stroke(width = 1.5.dp.toPx()),
        )
        if (centerHoldProgress > 0f) {
            val ringR = puckRadius + 9.dp.toPx()
            drawArc(
                color = Om7Colors.ConnectedGreen,
                startAngle = -90f,
                sweepAngle = centerHoldProgress * 360f,
                useCenter = false,
                topLeft = Offset(center.x - ringR, center.y - ringR),
                size = Size(ringR * 2, ringR * 2),
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        val puckPos = Offset(center.x + knobX * puckMax, center.y - knobY * puckMax)
        drawCircle(color = Om7Colors.Primary, radius = puckRadius, center = puckPos)
        drawCircle(
            color = Om7Colors.OnSurface,
            radius = puckRadius * 0.35f,
            center = puckPos,
        )
    }
}

@Composable
private fun RollSpringRocker(
    enabled: Boolean,
    rockerHeight: Dp,
    onRoll: (Float) -> Unit,
    onRelease: () -> Unit,
) {
    var rollNorm by remember { mutableFloatStateOf(0f) }
    val currentOnRoll by rememberUpdatedState(onRoll)
    val currentOnRelease by rememberUpdatedState(onRelease)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(rockerHeight)
            .alpha(if (enabled) 1f else 0.4f)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val halfWidth = (size.width / 2f) - 24.dp.toPx()

                    fun updateFromX(x: Float) {
                        val center = size.width / 2f
                        val norm = if (halfWidth > 0f) ((x - center) / halfWidth).coerceIn(-1f, 1f) else 0f
                        rollNorm = norm
                        currentOnRoll(norm)
                    }

                    try {
                        updateFromX(down.position.x)
                        drag(down.id) { change ->
                            change.consume()
                            updateFromX(change.position.x)
                        }
                    } finally {
                        rollNorm = 0f
                        currentOnRelease()
                    }
                }
            },
    ) {
        val cy = size.height / 2f
        val trackH = 10.dp.toPx()
        val pad = 16.dp.toPx()
        drawRoundRect(
            color = Om7Colors.SurfaceElevated,
            topLeft = Offset(pad, cy - trackH / 2f),
            size = Size(size.width - pad * 2, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
        )
        drawLine(
            color = Om7Colors.OnSurfaceMuted.copy(alpha = 0.5f),
            start = Offset(size.width / 2f, cy - 12.dp.toPx()),
            end = Offset(size.width / 2f, cy + 12.dp.toPx()),
            strokeWidth = 2.dp.toPx(),
        )
        val usableHalf = (size.width / 2f) - pad
        val knobX = (size.width / 2f) + rollNorm * usableHalf
        val knobR = (size.height * 0.36f).coerceAtMost(17.dp.toPx())
        drawCircle(
            color = Om7Colors.RollAccent,
            radius = knobR,
            center = Offset(knobX, cy),
        )
        drawCircle(
            color = Om7Colors.OnSurface,
            radius = knobR * 0.35f,
            center = Offset(knobX, cy),
        )
    }
}
