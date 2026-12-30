package com.a0soft.gphone.om7ctl.om7.ble

import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanRankingTest {
    @Test
    fun ranksFff0AndOm7MatchesAboveOthersThenRssi() {
        val devices = listOf(
            ScannedDevice("11:11", "Headphones", rssi = -30, hasGimbalService = false, likelyGimbal = false),
            ScannedDevice("22:22", "OM6-XYZ", rssi = -70, hasGimbalService = false, likelyGimbal = true),
            ScannedDevice("33:33", "OM7-40TB3T", rssi = -65, hasGimbalService = true, likelyGimbal = true),
            ScannedDevice("44:44", "OM7-OTHER", rssi = -50, hasGimbalService = true, likelyGimbal = true),
            ScannedDevice("55:55", "Speaker", rssi = -45, hasGimbalService = false, likelyGimbal = false),
        )
        val ranked = BlePermissionHelper.rankScanResults(devices)
        assertEquals(
            listOf("44:44", "33:33", "22:22", "11:11", "55:55"),
            ranked.map { it.address },
        )
    }

    @Test
    fun deduplicatesByAddressKeepingLatestEntry() {
        val ranked = BlePermissionHelper.rankScanResults(
            listOf(
                ScannedDevice("AA:BB", "OM7", rssi = -80, hasGimbalService = false, likelyGimbal = true),
                ScannedDevice("AA:BB", "OM7-40TB3T", rssi = -55, hasGimbalService = true, likelyGimbal = true),
            ),
        )
        assertEquals(1, ranked.size)
        assertEquals(-55, ranked[0].rssi)
        assertEquals("OM7-40TB3T", ranked[0].name)
    }
}
