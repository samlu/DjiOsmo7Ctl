package com.a0soft.gphone.om7ctl.om7.ble

import android.Manifest
import android.os.Build
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePermissionHelperTest {
    @Test
    fun api28To30RequiresFineLocation() {
        val expected = listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(expected, BlePermissionHelper.requiredPermissions(Build.VERSION_CODES.P))
        assertEquals(expected, BlePermissionHelper.requiredPermissions(Build.VERSION_CODES.Q))
        assertEquals(expected, BlePermissionHelper.requiredPermissions(Build.VERSION_CODES.R))
    }

    @Test
    fun api31PlusRequiresScanAndConnect() {
        val expected = listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        assertEquals(expected, BlePermissionHelper.requiredPermissions(Build.VERSION_CODES.S))
        assertEquals(expected, BlePermissionHelper.requiredPermissions(Build.VERSION_CODES.TIRAMISU))
        assertEquals(expected, BlePermissionHelper.requiredPermissions(37))
    }

    @Test
    fun identifiesLikelyGimbalsAndRanksDeduplicatedResults() {
        assertTrue(BlePermissionHelper.isLikelyGimbal("OM7-40TB3T", hasGimbalService = false))
        assertTrue(BlePermissionHelper.isLikelyGimbal("Osmo Mobile 7", hasGimbalService = false))
        assertTrue(BlePermissionHelper.isLikelyGimbal("DJI Gimbal", hasGimbalService = false))
        assertTrue(BlePermissionHelper.isLikelyGimbal("", hasGimbalService = true))
        assertFalse(BlePermissionHelper.isLikelyGimbal("Pixel Buds", hasGimbalService = false))

        val ranked = BlePermissionHelper.rankScanResults(
            listOf(
                ScannedDevice("AA:01", "Other", rssi = -40, hasGimbalService = false, likelyGimbal = false),
                ScannedDevice("AA:02", "OM7-Weak", rssi = -80, hasGimbalService = false, likelyGimbal = true),
                ScannedDevice("AA:03", "", rssi = -75, hasGimbalService = true, likelyGimbal = true),
                // Duplicate MAC with stronger RSSI should replace earlier entry.
                ScannedDevice("AA:02", "OM7-Weak", rssi = -55, hasGimbalService = true, likelyGimbal = true),
            ),
        )
        assertEquals(3, ranked.size)
        assertEquals("AA:02", ranked[0].address)
        assertEquals(-55, ranked[0].rssi)
        assertEquals("AA:03", ranked[1].address)
        assertEquals("AA:01", ranked[2].address)
    }
}
