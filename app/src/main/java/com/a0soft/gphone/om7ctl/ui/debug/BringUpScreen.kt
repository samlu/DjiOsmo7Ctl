package com.a0soft.gphone.om7ctl.ui.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.ui.ControlUiState
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors

private data class PendingProbe(
    val label: String,
    val execute: () -> Unit,
)

@Composable
fun BringUpScreen(
    state: ControlUiState,
    onBack: () -> Unit,
    onEmergencyStop: () -> Unit,
    onProbeRoll: (Float, Long) -> Unit,
    onProbeOrientation: (Boolean) -> Unit,
    onProbeAngleMove: (Float, Float, Float, Boolean, Float) -> Unit,
) {
    var pendingProbe by remember { mutableStateOf<PendingProbe?>(null) }
    val enabled = state.controlsEnabled && state.safetyCapabilities.experimentalEnabled && !state.isProbing

    val rollCwLabel = stringResource(R.string.bringup_probe_roll_cw)
    val rollCcwLabel = stringResource(R.string.bringup_probe_roll_ccw)
    val orientPortraitLabel = stringResource(R.string.bringup_probe_orient_portrait)
    val orientLandscapeLabel = stringResource(R.string.bringup_probe_orient_landscape)
    val angleRelLabel = stringResource(R.string.bringup_probe_angle_rel)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Om7Colors.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = Om7Colors.OnSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.bringup_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = Om7Colors.OnSurface,
                    fontWeight = FontWeight.Bold,
                )
            }
            Button(
                onClick = onEmergencyStop,
                enabled = state.connectionInfo.isConnected,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Om7Colors.StopRed,
                    contentColor = Color.White,
                    disabledContainerColor = Om7Colors.StopRed.copy(alpha = 0.25f),
                    disabledContentColor = Color.White.copy(alpha = 0.4f),
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.action_stop), fontWeight = FontWeight.ExtraBold)
            }
        }

        // Scrollable content so all 5 probes and Probe Log stay reachable in Landscape & Portrait.
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.bringup_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = Om7Colors.WarnAmber,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Om7Colors.WarnAmber.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                )
            }
            item {
                OutlinedButton(
                    enabled = enabled,
                    onClick = { pendingProbe = PendingProbe(rollCwLabel) { onProbeRoll(+10f, 500L) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(rollCwLabel) }
            }
            item {
                OutlinedButton(
                    enabled = enabled,
                    onClick = { pendingProbe = PendingProbe(rollCcwLabel) { onProbeRoll(-10f, 500L) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(rollCcwLabel) }
            }
            item {
                OutlinedButton(
                    enabled = enabled,
                    onClick = { pendingProbe = PendingProbe(orientPortraitLabel) { onProbeOrientation(true) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(orientPortraitLabel) }
            }
            item {
                OutlinedButton(
                    enabled = enabled,
                    onClick = { pendingProbe = PendingProbe(orientLandscapeLabel) { onProbeOrientation(false) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(orientLandscapeLabel) }
            }
            item {
                OutlinedButton(
                    enabled = enabled,
                    onClick = { pendingProbe = PendingProbe(angleRelLabel) { onProbeAngleMove(5f, 0f, 0f, true, 0.6f) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(angleRelLabel) }
            }
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.bringup_results_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = Om7Colors.Primary,
                )
            }
            if (state.probeResults.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.bringup_no_results),
                        style = MaterialTheme.typography.bodySmall,
                        color = Om7Colors.OnSurfaceMuted,
                    )
                }
            } else {
                items(state.probeResults) { res ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Om7Colors.Surface, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.bringup_result_header_fmt,
                                res.name,
                                res.sent.toString(),
                                res.acked.toString(),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = Om7Colors.OnSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = res.detail,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Om7Colors.OnSurfaceMuted,
                        )
                    }
                }
            }
        }
    }

    pendingProbe?.let { probe ->
        AlertDialog(
            onDismissRequest = { pendingProbe = null },
            title = { Text(stringResource(R.string.bringup_confirm_title)) },
            text = { Text(stringResource(R.string.bringup_confirm_body_fmt, probe.label)) },
            confirmButton = {
                TextButton(onClick = {
                    val run = probe.execute
                    pendingProbe = null
                    run()
                }) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingProbe = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}
