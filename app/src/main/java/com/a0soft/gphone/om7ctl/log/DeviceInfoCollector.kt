package com.a0soft.gphone.om7ctl.log

import android.os.Build
import com.a0soft.gphone.om7ctl.om7.control.LinkDiagnostics
import java.util.Locale

/**
 * Builds `device_info.txt`, email subject, and inline summary for diagnostic log export.
 */
object DeviceInfoCollector {
    data class AppInfo(
        val appName: String,
        val versionName: String,
        val versionCode: Int,
        val buildType: String,
    )

    data class DeviceMeta(
        val manufacturer: String,
        val model: String,
        val product: String,
        val androidRelease: String,
        val sdkInt: Int,
        val abis: String,
        val locale: String,
    )

    fun currentDeviceMeta(): DeviceMeta = DeviceMeta(
        manufacturer = Build.MANUFACTURER ?: "unknown",
        model = Build.MODEL ?: "unknown",
        product = Build.PRODUCT ?: "unknown",
        androidRelease = Build.VERSION.RELEASE ?: "unknown",
        sdkInt = Build.VERSION.SDK_INT,
        abis = Build.SUPPORTED_ABIS?.joinToString(",") ?: "unknown",
        locale = Locale.getDefault().toLanguageTag(),
    )

    fun buildDeviceInfoText(
        app: AppInfo,
        device: DeviceMeta,
        bluetoothEnabled: Boolean,
        diagnostics: LinkDiagnostics,
        includeFullMac: Boolean,
    ): String {
        val rawMac = diagnostics.connectionInfo.address
        val displayedMac = when {
            rawMac == null -> "none"
            includeFullMac -> rawMac
            else -> AppLogger.maskMacs(rawMac)
        }
        val att = diagnostics.attitude
        val batt = diagnostics.battery
        val rawText = buildString {
            appendLine("=== App ===")
            appendLine("Name: ${app.appName}")
            appendLine("Version: ${app.versionName} (${app.versionCode})")
            appendLine("Build Type: ${app.buildType}")
            appendLine()
            appendLine("=== Device ===")
            appendLine("Manufacturer: ${device.manufacturer}")
            appendLine("Model: ${device.model}")
            appendLine("Product: ${device.product}")
            appendLine("Android: ${device.androidRelease} (API ${device.sdkInt})")
            appendLine("ABIs: ${device.abis}")
            appendLine("Locale: ${device.locale}")
            appendLine()
            appendLine("=== Bluetooth & OM7 ===")
            appendLine("BT Adapter Enabled: $bluetoothEnabled")
            appendLine("Link State: ${diagnostics.connectionInfo.state}")
            appendLine("Device Name: ${diagnostics.connectionInfo.name ?: "none"}")
            appendLine("MAC Address: $displayedMac")
            appendLine("MTU: ${diagnostics.connectionInfo.mtu}")
            appendLine("Bonded: ${diagnostics.connectionInfo.bonded}")
            appendLine("Shared GATT Warning: ${diagnostics.connectionInfo.sharedWithOtherApp}")
            appendLine("OM7 HW Version: ${diagnostics.hardwareVersion ?: "unknown"}")
            appendLine("OM7 Model ID: ${diagnostics.modelId?.let { String.format(Locale.US, "0x%02X", it) } ?: "unknown"}")
            appendLine("Battery: ${batt?.let { "${it.percent}% (${it.cellMv ?: "-"}mV, charging=${it.charging})" } ?: "unknown"}")
            appendLine("Mount State: ${diagnostics.mountState}")
            appendLine("Telemetry Rate: ${"%.1f".format(Locale.US, diagnostics.telemetryRateHz)} Hz")
            appendLine("Counters: rx=${diagnostics.rxFrames} tx=${diagnostics.txFrames} crcErr=${diagnostics.crcErrors} writeFail=${diagnostics.writeFailures}")
            appendLine(
                "Attitude: " + (att?.let {
                    "yaw=%.1f pitch=%.1f roll=%.1f panMotor=%s quat=%s".format(
                        Locale.US,
                        it.yawDeg,
                        it.pitchDeg,
                        it.rollDeg,
                        it.panMotorDeg?.let { p -> "%.1f".format(Locale.US, p) } ?: "-",
                        it.fromQuaternion,
                    )
                } ?: "none"),
            )
        }
        return if (includeFullMac) rawText else AppLogger.maskMacs(rawText)
    }

    fun buildEmailSubject(app: AppInfo, device: DeviceMeta): String =
        "[${app.appName} v${app.versionName}] Debug Logs - ${device.manufacturer} ${device.model} (Android ${device.androidRelease})"

    fun buildEmailBodySummary(
        app: AppInfo,
        device: DeviceMeta,
        bluetoothEnabled: Boolean,
        diagnostics: LinkDiagnostics,
        includeFullMac: Boolean,
    ): String = buildString {
        appendLine("Attached are diagnostic logs from ${app.appName}.")
        appendLine()
        append(buildDeviceInfoText(app, device, bluetoothEnabled, diagnostics, includeFullMac))
    }
}
