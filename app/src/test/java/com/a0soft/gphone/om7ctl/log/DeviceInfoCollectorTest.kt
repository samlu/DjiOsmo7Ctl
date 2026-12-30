package com.a0soft.gphone.om7ctl.log

import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.LinkDiagnostics
import com.a0soft.gphone.om7ctl.om7.control.MountState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceInfoCollectorTest {
    @Test
    fun buildsDeviceInfoAndMasksMacWhenRequested() {
        val app = DeviceInfoCollector.AppInfo("Om7Ctl", "0.0.1", 199, "debug")
        val meta = DeviceInfoCollector.DeviceMeta("Google", "Pixel 6", "oriole", "16", 36, "arm64-v8a", "en-US")
        val diag = LinkDiagnostics(
            connectionInfo = ConnectionInfo(
                state = ConnectionState.CONNECTED,
                address = "AA:BB:CC:11:22:33",
                name = "OM7-40TB3T",
                mtu = 247,
            ),
            hardwareVersion = "GB98W",
            modelId = 0x6A,
            battery = BatteryState(82, 4050, false, 100L),
            mountState = MountState.PORTRAIT,
            telemetryRateHz = 1.0f,
            rxFrames = 100L,
            txFrames = 50L,
        )

        val masked = DeviceInfoCollector.buildDeviceInfoText(app, meta, true, diag, includeFullMac = false)
        assertTrue(masked.contains("AA:BB:CC:**:**:**"))
        assertFalse(masked.contains("AA:BB:CC:11:22:33"))
        assertTrue(masked.contains("GB98W"))
        assertTrue(masked.contains("0x6A"))

        val unmasked = DeviceInfoCollector.buildDeviceInfoText(app, meta, true, diag, includeFullMac = true)
        assertTrue(unmasked.contains("AA:BB:CC:11:22:33"))

        val subject = DeviceInfoCollector.buildEmailSubject(app, meta)
        assertTrue(subject.contains("[Om7Ctl v0.0.1]"))
        assertTrue(subject.contains("Google Pixel 6"))

        val bodyMasked = DeviceInfoCollector.buildEmailBodySummary(app, meta, true, diag, includeFullMac = false)
        assertTrue(bodyMasked.contains("Attached are diagnostic logs"))
        assertTrue(bodyMasked.contains("AA:BB:CC:**:**:**"))
        assertFalse(bodyMasked.contains("AA:BB:CC:11:22:33"))

        // Null-field resilience + MAC embedded in device name is also masked when includeFullMac = false.
        val sparse = LinkDiagnostics(
            connectionInfo = ConnectionInfo(
                state = ConnectionState.DISCONNECTED,
                address = null,
                name = "OM7 AA:BB:CC:11:22:33",
            ),
        )
        val sparseText = DeviceInfoCollector.buildDeviceInfoText(app, meta, false, sparse, includeFullMac = false)
        assertTrue(sparseText.contains("MAC Address: none"))
        assertTrue(sparseText.contains("OM7 HW Version: unknown"))
        assertTrue(sparseText.contains("Battery: unknown"))
        assertTrue(sparseText.contains("Attitude: none"))
        assertTrue(sparseText.contains("AA:BB:CC:**:**:**"))
        assertFalse(sparseText.contains("AA:BB:CC:11:22:33"))
    }
}
