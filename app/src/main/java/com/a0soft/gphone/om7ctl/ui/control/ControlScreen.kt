package com.a0soft.gphone.om7ctl.ui.control

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.GimbalAxis
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.NoticeKind
import com.a0soft.gphone.om7ctl.om7.control.OperationState
import com.a0soft.gphone.om7ctl.om7.control.SpeedPreset
import com.a0soft.gphone.om7ctl.ui.ControlTab
import com.a0soft.gphone.om7ctl.ui.ControlUiState
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors
import kotlin.math.abs

@Composable
fun ControlScreen(
    state: ControlUiState,
    onOpenConnect: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onEmergencyStop: () -> Unit,
    onSelectTab: (ControlTab) -> Unit,
    onSelectSpeedPreset: (SpeedPreset) -> Unit,
    onButtonPress: (GimbalAxis, Int) -> Unit,
    onButtonRelease: (GimbalAxis, Int) -> Unit,
    onButtonCancel: (GimbalAxis) -> Unit,
    onJoystickYawPitch: (Float, Float) -> Unit,
    onJoystickYawPitchRelease: () -> Unit,
    onJoystickRoll: (Float) -> Unit,
    onJoystickRollRelease: () -> Unit,
    onRecenter: () -> Unit,
    onSetHome: () -> Unit,
    onGoHome: () -> Unit,
    onToggleOrientation: () -> Unit,
    onRotateRoll90: (Boolean) -> Unit,
    onDismissNotice: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Om7Colors.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        // Always-visible Top App Bar with Connection Pill, Logs, Settings, and high-contrast STOP
        TopControlBar(
            state = state,
            onOpenConnect = onOpenConnect,
            onOpenLogs = onOpenLogs,
            onOpenSettings = onOpenSettings,
            onEmergencyStop = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onEmergencyStop()
            },
        )

        Spacer(Modifier.height(6.dp))

        // Adaptive landscape two-pane layout vs portrait single-column layout — all widgets fit on 1 screen
        val (inlineStatus, inlineStatusColor) = resolveInlineStatus(state)
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWide = maxWidth >= 600.dp
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusBanners(state, onOpenConnect, onRotateRoll90, onDismissNotice)
                        AttitudeHudCard(
                            attitude = state.attitude,
                            mountState = state.mountState,
                            handleState = state.handleState,
                            telemetryRateHz = state.telemetryRateHz,
                            isPhysicalStickActive = state.isPhysicalStickActive,
                            commandedSpeed = state.commandedSpeed,
                            operationStatusText = inlineStatus,
                            operationStatusColor = inlineStatusColor,
                        )
                        QuickActionRow(state, onRecenter, onSetHome, onGoHome, onToggleOrientation, onSelectSpeedPreset)
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ControlSurfacePanel(
                            state = state,
                            isCompact = true,
                            onSelectTab = onSelectTab,
                            onButtonPress = onButtonPress,
                            onButtonRelease = onButtonRelease,
                            onButtonCancel = onButtonCancel,
                            onJoystickYawPitch = onJoystickYawPitch,
                            onJoystickYawPitchRelease = onJoystickYawPitchRelease,
                            onJoystickRoll = onJoystickRoll,
                            onJoystickRollRelease = onJoystickRollRelease,
                            onRecenter = onRecenter,
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusBanners(state, onOpenConnect, onRotateRoll90, onDismissNotice)
                    AttitudeHudCard(
                        attitude = state.attitude,
                        mountState = state.mountState,
                        handleState = state.handleState,
                        telemetryRateHz = state.telemetryRateHz,
                        isPhysicalStickActive = state.isPhysicalStickActive,
                        commandedSpeed = state.commandedSpeed,
                        operationStatusText = inlineStatus,
                        operationStatusColor = inlineStatusColor,
                    )
                    QuickActionRow(state, onRecenter, onSetHome, onGoHome, onToggleOrientation, onSelectSpeedPreset)
                    ControlSurfacePanel(
                        state = state,
                        isCompact = false,
                        modifier = Modifier.padding(top = 20.dp),
                        onSelectTab = onSelectTab,
                        onButtonPress = onButtonPress,
                        onButtonRelease = onButtonRelease,
                        onButtonCancel = onButtonCancel,
                        onJoystickYawPitch = onJoystickYawPitch,
                        onJoystickYawPitchRelease = onJoystickYawPitchRelease,
                        onJoystickRoll = onJoystickRoll,
                        onJoystickRollRelease = onJoystickRollRelease,
                        onRecenter = onRecenter,
                    )
                }
            }
        }
    }
}

@Composable
private fun TopControlBar(
    state: ControlUiState,
    onOpenConnect: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onEmergencyStop: () -> Unit,
) {
    val conn = state.connectionInfo
    val isBusy = conn.state == ConnectionState.CONNECTING ||
        conn.state == ConnectionState.SETTING_UP ||
        conn.state == ConnectionState.SCANNING
    val accentColor = when {
        conn.isConnected -> Om7Colors.ConnectedGreen
        isBusy -> Om7Colors.WarnAmber
        else -> Om7Colors.Primary
    }
    val statusIcon = when {
        conn.isConnected -> Icons.Filled.BluetoothConnected
        isBusy -> Icons.AutoMirrored.Filled.BluetoothSearching
        else -> Icons.Filled.Bluetooth
    }
    val batteryText = state.battery?.let { b ->
        if (b.charging) stringResource(R.string.conn_battery_charging_fmt, b.percent)
        else stringResource(R.string.conn_battery_fmt, b.percent)
    }
    val statusText = when {
        conn.isConnected -> {
            val base = conn.name ?: stringResource(R.string.conn_connected)
            if (batteryText != null) "$base · $batteryText" else base
        }
        conn.state == ConnectionState.SCANNING -> stringResource(R.string.conn_scanning)
        conn.state == ConnectionState.CONNECTING -> stringResource(R.string.conn_connecting)
        conn.state == ConnectionState.SETTING_UP -> stringResource(R.string.conn_setting_up)
        else -> stringResource(R.string.conn_action_connect)
    }
    val pillDesc = stringResource(R.string.conn_pill_desc_fmt, statusText, batteryText ?: "")
    val stopCd = stringResource(R.string.action_stop_cd)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        OutlinedButton(
            onClick = onOpenConnect,
            border = BorderStroke(
                width = if (conn.isConnected) 1.2.dp else 1.5.dp,
                color = if (conn.isConnected) accentColor.copy(alpha = 0.7f) else accentColor,
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (conn.isConnected) Om7Colors.Surface else accentColor.copy(alpha = 0.16f),
                contentColor = Om7Colors.OnSurface,
            ),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(min = 44.dp)
                .semantics { contentDescription = pillDesc },
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Om7Colors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                tint = Om7Colors.OnSurfaceMuted,
                modifier = Modifier.size(18.dp),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onOpenLogs) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Article,
                    contentDescription = stringResource(R.string.action_logs),
                    tint = Om7Colors.OnSurface,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.action_settings),
                    tint = Om7Colors.OnSurface,
                )
            }
            Spacer(Modifier.width(2.dp))
            Button(
                onClick = onEmergencyStop,
                enabled = state.stopEnabled,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Om7Colors.StopRed,
                    contentColor = Color.White,
                    disabledContainerColor = Om7Colors.StopRed.copy(alpha = 0.25f),
                    disabledContentColor = Color.White.copy(alpha = 0.4f),
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 72.dp)
                    .semantics { contentDescription = stopCd },
            ) {
                Text(
                    text = stringResource(R.string.action_stop),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
        }
    }
}

@Composable
private fun resolveInlineStatus(state: ControlUiState): Pair<String?, Color> {
    if (state.isPhysicalStickActive) {
        return stringResource(R.string.banner_physical_stick) to Om7Colors.WarnAmber
    }
    return when (val op = state.operationState) {
        is OperationState.Recentering -> stringResource(R.string.op_recentering, op.pass) to Om7Colors.InfoBlue
        OperationState.Centered -> stringResource(R.string.op_centered) to Om7Colors.ConnectedGreen
        is OperationState.RecenterFailed -> stringResource(R.string.op_recenter_failed) to Om7Colors.WarnAmber
        is OperationState.MovingToPose -> stringResource(R.string.op_moving_home, op.pass) to Om7Colors.InfoBlue
        OperationState.AtTargetPose -> stringResource(R.string.op_at_home) to Om7Colors.ConnectedGreen
        is OperationState.MoveToPoseFailed -> stringResource(R.string.op_home_failed) to Om7Colors.WarnAmber
        is OperationState.ChangingOrientation -> stringResource(R.string.op_orienting) to Om7Colors.InfoBlue
        OperationState.Stopped -> stringResource(R.string.op_stopped) to Om7Colors.ErrorRed
        OperationState.Cancelled -> stringResource(R.string.op_cancelled) to Om7Colors.OnSurfaceMuted
        OperationState.Idle -> null to Om7Colors.InfoBlue
    }
}

@Composable
private fun StatusBanners(
    state: ControlUiState,
    onOpenConnect: () -> Unit,
    onRotateRoll90: (Boolean) -> Unit,
    onDismissNotice: () -> Unit,
) {
    if (state.connectionInfo.bluetoothOff) {
        BannerChip(stringResource(R.string.banner_bt_off), Om7Colors.ErrorRed)
    } else if (!state.connectionInfo.isConnected) {
        BannerChip(
            text = stringResource(R.string.banner_disconnected),
            color = Om7Colors.Primary,
            onClick = onOpenConnect,
        )
    } else if (state.isAsleep) {
        BannerChip(stringResource(R.string.banner_asleep), Om7Colors.WarnAmber)
    }
    if (state.connectionInfo.refusingConnections) {
        BannerChip(stringResource(R.string.banner_refusing), Om7Colors.WarnAmber)
    }

    val notice = state.lastNotice
    if (notice != null) {
        val color = when (notice.kind) {
            NoticeKind.ERROR, NoticeKind.STOPPED -> Om7Colors.ErrorRed
            NoticeKind.WARNING, NoticeKind.ORIENTATION_FALLBACK -> Om7Colors.WarnAmber
            NoticeKind.INFO -> Om7Colors.InfoBlue
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(color.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (notice.kind == NoticeKind.ORIENTATION_FALLBACK) {
                        stringResource(R.string.hint_orient_fallback)
                    } else {
                        notice.message
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissNotice) {
                    Text(stringResource(R.string.action_close), color = color)
                }
            }
            if (notice.kind == NoticeKind.ORIENTATION_FALLBACK && state.rollControlsEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onRotateRoll90(false) }) {
                        Text(stringResource(R.string.action_roll_ccw_90))
                    }
                    OutlinedButton(onClick = { onRotateRoll90(true) }) {
                        Text(stringResource(R.string.action_roll_cw_90))
                    }
                }
            }
        }
    }
}

@Composable
private fun BannerChip(
    text: String,
    color: Color,
    onClick: (() -> Unit)? = null,
) {
    val base = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .background(color.copy(alpha = 0.14f))
    Box(
        modifier = (if (onClick != null) base.clickable(onClick = onClick) else base)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QuickActionRow(
    state: ControlUiState,
    onRecenter: () -> Unit,
    onSetHome: () -> Unit,
    onGoHome: () -> Unit,
    onToggleOrientation: () -> Unit,
    onSelectSpeedPreset: (SpeedPreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onRecenter,
                enabled = state.controlsEnabled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp),
            ) {
                Text(stringResource(R.string.action_recenter), maxLines = 1)
            }
            val mountLabel = when (state.mountState) {
                MountState.PORTRAIT -> stringResource(R.string.hud_mount_portrait)
                MountState.LANDSCAPE -> stringResource(R.string.hud_mount_landscape)
                else -> stringResource(R.string.action_orient_portrait_landscape)
            }
            OutlinedButton(
                onClick = onToggleOrientation,
                enabled = state.orientationControlsEnabled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp),
            ) {
                Text(
                    text = if (state.mountState == MountState.PORTRAIT || state.mountState == MountState.LANDSCAPE) {
                        stringResource(R.string.action_orient_toggle, mountLabel)
                    } else {
                        mountLabel
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onSetHome,
                enabled = state.controlsEnabled && state.attitude?.panMotorDeg != null,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp),
            ) {
                Text(stringResource(R.string.action_set_home), maxLines = 1)
            }
            FilledTonalButton(
                onClick = onGoHome,
                enabled = state.controlsEnabled && state.settings.homePose != null,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp),
            ) {
                Text(stringResource(R.string.action_go_home), maxLines = 1)
            }
        }
        if (state.controlsEnabled && !state.orientationControlsEnabled) {
            Text(
                text = stringResource(R.string.hint_orient_experimental),
                style = MaterialTheme.typography.labelSmall,
                color = Om7Colors.WarnAmber,
            )
        }

        val presets = SpeedPreset.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            presets.forEachIndexed { idx, preset ->
                val label = when (preset) {
                    SpeedPreset.SLOW -> stringResource(R.string.speed_slow)
                    SpeedPreset.MEDIUM -> stringResource(R.string.speed_medium)
                    SpeedPreset.FAST -> stringResource(R.string.speed_fast)
                }
                SegmentedButton(
                    selected = abs(state.settings.maxSpeedDps - preset.dps) < 0.5f,
                    onClick = { onSelectSpeedPreset(preset) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = presets.size),
                ) {
                    Text(stringResource(R.string.speed_preset_fmt, label, preset.dps.toInt()), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ControlSurfacePanel(
    state: ControlUiState,
    isCompact: Boolean,
    modifier: Modifier = Modifier,
    onSelectTab: (ControlTab) -> Unit,
    onButtonPress: (GimbalAxis, Int) -> Unit,
    onButtonRelease: (GimbalAxis, Int) -> Unit,
    onButtonCancel: (GimbalAxis) -> Unit,
    onJoystickYawPitch: (Float, Float) -> Unit,
    onJoystickYawPitchRelease: () -> Unit,
    onJoystickRoll: (Float) -> Unit,
    onJoystickRollRelease: () -> Unit,
    onRecenter: () -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val tabs = ControlTab.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { idx, tab ->
                val label = when (tab) {
                    ControlTab.BUTTONS -> stringResource(R.string.mode_buttons)
                    ControlTab.JOYSTICK -> stringResource(R.string.mode_joystick)
                }
                SegmentedButton(
                    selected = state.activeTab == tab,
                    onClick = { onSelectTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabs.size),
                ) {
                    Text(label, maxLines = 1)
                }
            }
        }

        when (state.activeTab) {
            ControlTab.BUTTONS -> AxisButtonsPanel(
                controlsEnabled = state.controlsEnabled,
                rollEnabled = state.rollControlsEnabled,
                onPress = onButtonPress,
                onRelease = onButtonRelease,
                onCancel = onButtonCancel,
            )

            ControlTab.JOYSTICK -> JoystickPanel(
                controlsEnabled = state.controlsEnabled,
                rollEnabled = state.rollControlsEnabled,
                commandedSpeed = state.commandedSpeed,
                onYawPitch = onJoystickYawPitch,
                onYawPitchRelease = onJoystickYawPitchRelease,
                onRoll = onJoystickRoll,
                onRollRelease = onJoystickRollRelease,
                onRecenter = onRecenter,
                isCompact = isCompact,
            )
        }
    }
}
