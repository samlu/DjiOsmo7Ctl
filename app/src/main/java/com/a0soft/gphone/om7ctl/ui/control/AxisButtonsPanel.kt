package com.a0soft.gphone.om7ctl.ui.control

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.om7.control.GimbalAxis
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AxisButtonsPanel(
    controlsEnabled: Boolean,
    rollEnabled: Boolean,
    onPress: (GimbalAxis, Int) -> Unit,
    onRelease: (GimbalAxis, Int) -> Unit,
    onCancel: (GimbalAxis) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnCancel by rememberUpdatedState(onCancel)

    // Always clear any active button hold when leaving composition (rotation/tab switch).
    DisposableEffect(Unit) {
        onDispose {
            currentOnCancel(GimbalAxis.YAW)
            currentOnCancel(GimbalAxis.PITCH)
            currentOnCancel(GimbalAxis.ROLL)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Om7Colors.Surface),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AxisRow(
                icon = Icons.Filled.SwapHoriz,
                title = stringResource(R.string.hud_yaw_label),
                accent = Om7Colors.YawAccent,
                negLabel = stringResource(R.string.btn_yaw_left),
                posLabel = stringResource(R.string.btn_yaw_right),
                enabled = controlsEnabled,
                onNegPress = { onPress(GimbalAxis.YAW, -1) },
                onNegRelease = { onRelease(GimbalAxis.YAW, -1) },
                onPosPress = { onPress(GimbalAxis.YAW, +1) },
                onPosRelease = { onRelease(GimbalAxis.YAW, +1) },
                onCancel = { onCancel(GimbalAxis.YAW) },
            )
            AxisRow(
                icon = Icons.Filled.SwapVert,
                title = stringResource(R.string.hud_pitch_label),
                accent = Om7Colors.PitchAccent,
                negLabel = stringResource(R.string.btn_pitch_down),
                posLabel = stringResource(R.string.btn_pitch_up),
                enabled = controlsEnabled,
                onNegPress = { onPress(GimbalAxis.PITCH, -1) },
                onNegRelease = { onRelease(GimbalAxis.PITCH, -1) },
                onPosPress = { onPress(GimbalAxis.PITCH, +1) },
                onPosRelease = { onRelease(GimbalAxis.PITCH, +1) },
                onCancel = { onCancel(GimbalAxis.PITCH) },
            )
            Column {
                AxisRow(
                    icon = Icons.AutoMirrored.Filled.RotateRight,
                    title = stringResource(R.string.hud_roll_label),
                    accent = Om7Colors.RollAccent,
                    negLabel = stringResource(R.string.btn_roll_ccw),
                    posLabel = stringResource(R.string.btn_roll_cw),
                    enabled = rollEnabled,
                    onNegPress = { onPress(GimbalAxis.ROLL, -1) },
                    onNegRelease = { onRelease(GimbalAxis.ROLL, -1) },
                    onPosPress = { onPress(GimbalAxis.ROLL, +1) },
                    onPosRelease = { onRelease(GimbalAxis.ROLL, +1) },
                    onCancel = { onCancel(GimbalAxis.ROLL) },
                )
                if (!rollEnabled && controlsEnabled) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = stringResource(R.string.hint_experimental_required),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.WarnAmber,
                    )
                }
            }
        }
    }
}

@Composable
private fun AxisRow(
    icon: ImageVector,
    title: String,
    accent: Color,
    negLabel: String,
    posLabel: String,
    enabled: Boolean,
    onNegPress: () -> Unit,
    onNegRelease: () -> Unit,
    onPosPress: () -> Unit,
    onPosRelease: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.width(64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title.substringBefore(" "),
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        HoldAxisButton(
            label = negLabel,
            accent = accent,
            enabled = enabled,
            onPress = onNegPress,
            onRelease = onNegRelease,
            onCancel = onCancel,
            modifier = Modifier.weight(1f),
        )
        HoldAxisButton(
            label = posLabel,
            accent = accent,
            enabled = enabled,
            onPress = onPosPress,
            onRelease = onPosRelease,
            onCancel = onCancel,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HoldAxisButton(
    label: String,
    accent: Color,
    enabled: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val scope = rememberCoroutineScope()
    val holdActionLabel = stringResource(R.string.btn_hold_action)

    val bg = when {
        !enabled -> Om7Colors.SurfaceElevated.copy(alpha = 0.5f)
        pressed -> accent.copy(alpha = 0.35f)
        else -> Om7Colors.SurfaceElevated
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics {
                contentDescription = label
                role = Role.Button
                if (!enabled) {
                    disabled()
                } else {
                    onClick(label = label) {
                        currentOnPress()
                        currentOnRelease()
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(holdActionLabel) {
                            scope.launch {
                                currentOnPress()
                                try {
                                    delay(300L)
                                } finally {
                                    currentOnRelease()
                                }
                            }
                            true
                        },
                    )
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    currentOnPress()
                    var releasedCleanly = false
                    try {
                        val up = waitForUpOrCancellation()
                        releasedCleanly = up != null
                    } finally {
                        pressed = false
                        if (releasedCleanly) {
                            currentOnRelease()
                        } else {
                            // Pointer cancel immediately zeroes velocity (bypasses 250 ms nudge window).
                            currentOnCancel()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) Om7Colors.OnSurface else Om7Colors.OnSurfaceMuted,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
        )
    }
}
