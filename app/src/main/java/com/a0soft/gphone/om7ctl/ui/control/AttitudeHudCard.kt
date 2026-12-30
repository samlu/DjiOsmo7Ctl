package com.a0soft.gphone.om7ctl.ui.control

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.om7.control.Attitude
import com.a0soft.gphone.om7ctl.om7.control.AxisSpeed
import com.a0soft.gphone.om7ctl.om7.control.HandleState
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.protocol.TelemetryDecoder
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors

@Composable
fun AttitudeHudCard(
    attitude: Attitude?,
    mountState: MountState,
    handleState: HandleState,
    telemetryRateHz: Float,
    isPhysicalStickActive: Boolean,
    commandedSpeed: AxisSpeed,
    operationStatusText: String? = null,
    operationStatusColor: Color = Om7Colors.InfoBlue,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Om7Colors.Surface),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            // Compact header: title + optional inline status pill + mount badge + Hz (zero extra vertical rows)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.hud_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = Om7Colors.OnSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (operationStatusText != null) {
                        StatusPill(text = operationStatusText, color = operationStatusColor)
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MountBadge(mountState)
                    Text(
                        text = stringResource(R.string.hud_rate_fmt, telemetryRateHz),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Om7Colors.OnSurfaceMuted,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // Compact 2-line 3-axis chips with consumer-friendly labels (Pan / Tilt / Roll)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AxisReadoutChip(
                    icon = Icons.Filled.SwapHoriz,
                    label = stringResource(R.string.hud_yaw_label),
                    angleDeg = attitude?.yawDeg,
                    accent = Om7Colors.YawAccent,
                    modifier = Modifier.weight(1f),
                )
                AxisReadoutChip(
                    icon = Icons.Filled.SwapVert,
                    label = stringResource(R.string.hud_pitch_label),
                    angleDeg = attitude?.pitchDeg,
                    accent = Om7Colors.PitchAccent,
                    modifier = Modifier.weight(1f),
                )
                AxisReadoutChip(
                    icon = Icons.AutoMirrored.Filled.RotateRight,
                    label = stringResource(R.string.hud_roll_label),
                    angleDeg = attitude?.rollDeg,
                    accent = Om7Colors.RollAccent,
                    modifier = Modifier.weight(1f),
                )
            }

            if (attitude?.gimbalLockRegion == true) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(R.string.banner_gimbal_lock),
                    style = MaterialTheme.typography.labelSmall,
                    color = Om7Colors.WarnAmber,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(6.dp))

            // Single compact footer row: Handle Pan + optional moving speed + handle stick reticle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.hud_pan_joint_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.OnSurfaceMuted,
                    )
                    Text(
                        text = attitude?.panMotorDeg?.let {
                            stringResource(R.string.hud_deg_fmt, it)
                        } ?: stringResource(R.string.hud_deg_unknown),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = Om7Colors.OnSurface,
                    )
                }

                if (!commandedSpeed.isZero) {
                    Text(
                        text = stringResource(
                            R.string.hud_cmd_fmt,
                            commandedSpeed.yawDps,
                            commandedSpeed.pitchDps,
                            commandedSpeed.rollDps,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Om7Colors.Primary,
                        maxLines = 1,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    PhysicalStickReticle(
                        normX = handleState.normX,
                        normY = handleState.normY,
                        active = isPhysicalStickActive,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (isPhysicalStickActive) {
                            stringResource(
                                R.string.hud_stick_fmt,
                                handleState.normX * 100f,
                                handleState.normY * 100f,
                            )
                        } else {
                            stringResource(R.string.hud_stick_idle)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (isPhysicalStickActive) Om7Colors.WarnAmber else Om7Colors.OnSurfaceMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun AxisReadoutChip(
    icon: ImageVector,
    label: String,
    angleDeg: Float?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(Om7Colors.SurfaceElevated, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(1.dp))
        Text(
            text = angleDeg?.let {
                stringResource(R.string.hud_deg_fmt, TelemetryDecoder.wrap180(it))
            } ?: stringResource(R.string.hud_deg_unknown),
            style = MaterialTheme.typography.titleMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = Om7Colors.OnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.2f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MountBadge(mountState: MountState) {
    val label = when (mountState) {
        MountState.PORTRAIT -> stringResource(R.string.hud_mount_portrait)
        MountState.LANDSCAPE -> stringResource(R.string.hud_mount_landscape)
        MountState.STANDBY -> stringResource(R.string.hud_mount_standby)
        MountState.UNKNOWN -> stringResource(R.string.hud_mount_unknown)
    }
    val bg = when (mountState) {
        MountState.STANDBY -> Om7Colors.WarnAmber.copy(alpha = 0.2f)
        MountState.UNKNOWN -> Om7Colors.SurfaceElevated
        else -> Om7Colors.Primary.copy(alpha = 0.18f)
    }
    val fg = when (mountState) {
        MountState.STANDBY -> Om7Colors.WarnAmber
        MountState.UNKNOWN -> Om7Colors.OnSurfaceMuted
        else -> Om7Colors.Primary
    }
    Box(
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun PhysicalStickReticle(
    normX: Float,
    normY: Float,
    active: Boolean,
) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val r = size.minDimension / 2f
        val center = Offset(r, r)
        drawCircle(
            color = if (active) Om7Colors.WarnAmber.copy(alpha = 0.25f) else Om7Colors.SurfaceElevated,
            radius = r,
            center = center,
        )
        drawCircle(
            color = if (active) Om7Colors.WarnAmber else Om7Colors.OnSurfaceMuted.copy(alpha = 0.45f),
            radius = r - 1.dp.toPx(),
            center = center,
            style = Stroke(width = 1.dp.toPx()),
        )
        val dotOffset = Offset(
            x = center.x + normX.coerceIn(-1f, 1f) * (r - 3.5.dp.toPx()),
            y = center.y - normY.coerceIn(-1f, 1f) * (r - 3.5.dp.toPx()),
        )
        drawCircle(
            color = if (active) Om7Colors.WarnAmber else Om7Colors.OnSurfaceMuted,
            radius = 2.5.dp.toPx(),
            center = dotOffset,
        )
    }
}
