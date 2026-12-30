package com.a0soft.gphone.om7ctl.om7.ble

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice

/**
 * Runtime BLE permission matrix (API 28–30 vs API 31+) and pure scan-result ranking.
 */
object BlePermissionHelper {
    fun requiredPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
        }

    fun missingPermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): List<String> = requiredPermissions(sdkInt).filter { perm ->
        ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
    }

    fun hasRequiredPermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean = missingPermissions(context, sdkInt).isEmpty()

    /** Returns true if a discovered device looks like a DJI Osmo Mobile gimbal. */
    fun isLikelyGimbal(name: String, hasGimbalService: Boolean): Boolean {
        if (hasGimbalService) return true
        val lower = name.lowercase()
        return lower.startsWith("om7") ||
            lower.startsWith("om") ||
            lower.contains("osmo") ||
            lower.contains("dji")
    }

    /**
     * Ranks discovered BLE devices with OM7 / FFF0 matches first, then strongest RSSI.
     * Deduplicates by MAC address keeping the latest record.
     */
    fun rankScanResults(devices: List<ScannedDevice>): List<ScannedDevice> {
        val byAddress = LinkedHashMap<String, ScannedDevice>()
        for (d in devices) {
            byAddress[d.address] = d
        }
        return byAddress.values.sortedWith(
            compareByDescending<ScannedDevice> { it.hasGimbalService }
                .thenByDescending { it.likelyGimbal }
                .thenByDescending { it.name.lowercase().startsWith("om7") }
                .thenByDescending { it.rssi },
        )
    }
}
