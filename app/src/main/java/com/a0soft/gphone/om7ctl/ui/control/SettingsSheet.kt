package com.a0soft.gphone.om7ctl.ui.control

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.BuildConfig
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.ui.ControlUiState
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    state: ControlUiState,
    showBringUp: Boolean,
    onDismiss: () -> Unit,
    onInvertYaw: (Boolean) -> Unit,
    onInvertPitch: (Boolean) -> Unit,
    onInvertRoll: (Boolean) -> Unit,
    onMaxSpeedChange: (Float) -> Unit,
    onAutoReconnect: (Boolean) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onVolumeDownStop: (Boolean) -> Unit,
    onExperimental: (Boolean) -> Unit,
    onOpenBringUp: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val sliderState = rememberSliderState(
        state.settings.maxSpeedDps,
        0,
        5f..120f,
    )
    LaunchedEffect(state.settings.maxSpeedDps) {
        if (sliderState.value != state.settings.maxSpeedDps) {
            sliderState.value = state.settings.maxSpeedDps
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Om7Colors.Surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = Om7Colors.OnSurface,
                fontWeight = FontWeight.Bold,
            )

            SectionHeader(stringResource(R.string.settings_section_control))
            ToggleRow(
                title = stringResource(R.string.settings_invert_yaw),
                checked = state.settings.invertYaw,
                onCheckedChange = onInvertYaw,
            )
            ToggleRow(
                title = stringResource(R.string.settings_invert_pitch),
                checked = state.settings.invertPitch,
                onCheckedChange = onInvertPitch,
            )
            ToggleRow(
                title = stringResource(R.string.settings_invert_roll),
                checked = state.settings.invertRoll,
                onCheckedChange = onInvertRoll,
            )

            Column {
                Text(
                    text = stringResource(R.string.settings_max_speed_fmt, sliderState.value.roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Om7Colors.OnSurface,
                )
                Slider(
                    state = sliderState,
                    onValueChange = { sliderState.value = it },
                    onValueChangeFinished = { onMaxSpeedChange(sliderState.value) },
                )
            }

            HorizontalDivider(color = Om7Colors.SurfaceElevated)
            SectionHeader(stringResource(R.string.settings_section_link))
            ToggleRow(
                title = stringResource(R.string.settings_auto_reconnect),
                checked = state.settings.autoReconnect,
                onCheckedChange = onAutoReconnect,
            )
            ToggleRow(
                title = stringResource(R.string.settings_keep_screen_on),
                checked = state.settings.keepScreenOn,
                onCheckedChange = onKeepScreenOn,
            )

            HorizontalDivider(color = Om7Colors.SurfaceElevated)
            SectionHeader(stringResource(R.string.settings_section_safety))
            ToggleRow(
                title = stringResource(R.string.settings_volume_down_stop),
                description = stringResource(R.string.settings_volume_down_stop_desc),
                checked = state.settings.volumeDownStop,
                onCheckedChange = onVolumeDownStop,
            )
            ToggleRow(
                title = stringResource(R.string.settings_experimental),
                description = stringResource(R.string.settings_experimental_desc),
                checked = state.safetyCapabilities.experimentalEnabled,
                onCheckedChange = onExperimental,
            )

            if (showBringUp) {
                OutlinedButton(
                    onClick = onOpenBringUp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.settings_bringup))
                        Text(
                            text = stringResource(R.string.settings_bringup_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = Om7Colors.OnSurfaceMuted,
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    R.string.settings_version_fmt,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = Om7Colors.OnSurfaceMuted,
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = Om7Colors.Primary,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun ToggleRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = Om7Colors.OnSurface,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.labelSmall,
                    color = Om7Colors.OnSurfaceMuted,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
