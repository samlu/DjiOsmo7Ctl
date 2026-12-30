package com.a0soft.gphone.om7ctl.ui.connect

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import com.a0soft.gphone.om7ctl.ui.ControlUiState
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectBottomSheet(
    state: ControlUiState,
    hasPermissions: Boolean,
    onDismiss: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (String, String?) -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onPing: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val conn = state.connectionInfo
    val isScanning = conn.state == ConnectionState.SCANNING
    val savedAddr = state.settings.lastDeviceAddress ?: conn.address
    val stateLabel = when (conn.state) {
        ConnectionState.IDLE -> stringResource(R.string.conn_idle)
        ConnectionState.SCANNING -> stringResource(R.string.conn_scanning)
        ConnectionState.CONNECTING -> stringResource(R.string.conn_connecting)
        ConnectionState.SETTING_UP -> stringResource(R.string.conn_setting_up)
        ConnectionState.CONNECTED -> stringResource(R.string.conn_connected)
        ConnectionState.DISCONNECTED -> stringResource(R.string.conn_disconnected)
        ConnectionState.ERROR -> stringResource(R.string.conn_error)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Om7Colors.Surface,
    ) {
        // Single LazyColumn so the entire sheet scrolls cleanly in landscape without clipping.
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.connect_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Om7Colors.OnSurface,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stateLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = when (conn.state) {
                            ConnectionState.CONNECTED -> Om7Colors.ConnectedGreen
                            ConnectionState.ERROR -> Om7Colors.ErrorRed
                            ConnectionState.CONNECTING,
                            ConnectionState.SETTING_UP,
                            ConnectionState.SCANNING,
                            -> Om7Colors.WarnAmber
                            else -> Om7Colors.OnSurfaceMuted
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Conflict / bond / error banners
            if (conn.sharedWithOtherApp) {
                item(key = "warn_mimo") {
                    WarnBanner(stringResource(R.string.connect_warn_mimo))
                }
            }
            if (conn.bonded) {
                item(key = "warn_bonded") {
                    WarnBanner(stringResource(R.string.connect_warn_bonded))
                }
            }
            if (conn.bluetoothOff) {
                item(key = "warn_bt_off") {
                    WarnBanner(stringResource(R.string.banner_bt_off))
                }
            }
            if (conn.state == ConnectionState.ERROR || !conn.message.isNullOrBlank()) {
                item(key = "conn_msg") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                (if (conn.state == ConnectionState.ERROR) Om7Colors.ErrorRed else Om7Colors.WarnAmber)
                                    .copy(alpha = 0.16f),
                                RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = conn.message ?: stateLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (conn.state == ConnectionState.ERROR) Om7Colors.ErrorRed else Om7Colors.WarnAmber,
                            modifier = Modifier.weight(1f),
                        )
                        if (conn.state == ConnectionState.ERROR && hasPermissions) {
                            TextButton(
                                onClick = {
                                    if (savedAddr != null) {
                                        onConnect(savedAddr, state.settings.lastDeviceName)
                                    } else {
                                        onStartScan()
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                    }
                }
            }

            if (!hasPermissions) {
                item(key = "perms") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Om7Colors.SurfaceElevated, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.connect_perm_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = Om7Colors.OnSurface,
                        )
                        Text(
                            text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                stringResource(R.string.connect_perm_rationale_modern)
                            } else {
                                stringResource(R.string.connect_perm_rationale_legacy)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Om7Colors.OnSurfaceMuted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onRequestPermissions) {
                                Text(stringResource(R.string.connect_grant_permissions))
                            }
                            TextButton(onClick = onOpenAppSettings) {
                                Text(stringResource(R.string.action_open_app_settings))
                            }
                        }
                    }
                }
            }

            // Active / saved device card
            if (savedAddr != null) {
                item(key = "saved_device") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Om7Colors.SurfaceElevated, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conn.name ?: state.settings.lastDeviceName
                                        ?: stringResource(R.string.connect_saved_device),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Om7Colors.OnSurface,
                                )
                                Text(
                                    text = savedAddr,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Om7Colors.OnSurfaceMuted,
                                )
                            }
                            Text(
                                text = stringResource(R.string.connect_mtu_fmt, conn.mtu),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = Om7Colors.OnSurfaceMuted,
                            )
                        }

                        Text(
                            text = stringResource(
                                R.string.connect_diag_fmt,
                                state.diagnostics.rxFrames,
                                state.diagnostics.txFrames,
                                state.diagnostics.crcErrors,
                                state.diagnostics.writeFailures,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Om7Colors.OnSurfaceMuted,
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (conn.isConnected) {
                                OutlinedButton(onClick = onDisconnect) {
                                    Text(stringResource(R.string.connect_disconnect))
                                }
                                Button(onClick = onPing, enabled = !state.isPinging) {
                                    Text(stringResource(R.string.connect_ping))
                                }
                            } else {
                                Button(
                                    onClick = { onConnect(savedAddr, state.settings.lastDeviceName) },
                                    enabled = hasPermissions,
                                ) {
                                    Text(stringResource(R.string.connect_reconnect))
                                }
                            }
                            TextButton(onClick = onForget) {
                                Text(stringResource(R.string.connect_forget), color = Om7Colors.ErrorRed)
                            }
                        }

                        state.pingResult?.let { ping ->
                            val text = if (ping.ok) {
                                stringResource(
                                    R.string.connect_ping_result_fmt,
                                    ping.version ?: "?",
                                    ping.rttMs,
                                )
                            } else {
                                stringResource(R.string.connect_ping_failed)
                            }
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = if (ping.ok) Om7Colors.ConnectedGreen else Om7Colors.WarnAmber,
                            )
                        }
                    }
                }
            }

            item(key = "divider") {
                HorizontalDivider(color = Om7Colors.SurfaceElevated)
            }

            item(key = "nearby_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.connect_nearby_devices),
                        style = MaterialTheme.typography.labelLarge,
                        color = Om7Colors.Primary,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .height(18.dp)
                                    .width(18.dp),
                                strokeWidth = 2.dp,
                            )
                            OutlinedButton(onClick = onStopScan) {
                                Text(stringResource(R.string.connect_stop_scan))
                            }
                        } else {
                            Button(onClick = onStartScan, enabled = hasPermissions) {
                                Text(stringResource(R.string.connect_scan))
                            }
                        }
                    }
                }
            }

            if (state.scannedDevices.isEmpty()) {
                item(key = "no_devices") {
                    Text(
                        text = stringResource(R.string.connect_no_devices),
                        style = MaterialTheme.typography.bodySmall,
                        color = Om7Colors.OnSurfaceMuted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                items(state.scannedDevices, key = { it.address }) { dev ->
                    ScannedDeviceRow(dev) {
                        onConnect(dev.address, dev.name.ifBlank { null })
                    }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ScannedDeviceRow(device: ScannedDevice, onClick: () -> Unit) {
    val bg = if (device.likelyGimbal) Om7Colors.Primary.copy(alpha = 0.14f) else Om7Colors.SurfaceElevated
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = device.name.ifBlank { stringResource(R.string.connect_unnamed) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Om7Colors.OnSurface,
                    fontWeight = if (device.likelyGimbal) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (device.hasGimbalService) {
                    Box(
                        modifier = Modifier
                            .background(Om7Colors.ConnectedGreen.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.connect_badge_fff0),
                            style = MaterialTheme.typography.labelSmall,
                            color = Om7Colors.ConnectedGreen,
                        )
                    }
                }
            }
            Text(
                text = device.address,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Om7Colors.OnSurfaceMuted,
            )
        }
        Text(
            text = stringResource(R.string.connect_rssi_fmt, device.rssi),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = Om7Colors.OnSurfaceMuted,
        )
    }
}

@Composable
private fun WarnBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Om7Colors.WarnAmber.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Om7Colors.WarnAmber,
        )
    }
}
