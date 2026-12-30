package com.a0soft.gphone.om7ctl.notify

import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Om7BleNotificationTest {
    @Test
    fun hidesNotificationWhenNotConnectingOrConnected() {
        val hiddenStates = listOf(
            ConnectionState.IDLE,
            ConnectionState.SCANNING,
            ConnectionState.DISCONNECTED,
            ConnectionState.ERROR,
        )
        for (state in hiddenStates) {
            assertNull(
                "Expected no notification for $state",
                Om7BleNotificationManager.buildNotificationSpec(ConnectionInfo(state = state), null),
            )
        }
    }

    @Test
    fun showsDisconnectOnlyWhileConnectingOrSettingUp() {
        for (state in listOf(ConnectionState.CONNECTING, ConnectionState.SETTING_UP)) {
            val spec = Om7BleNotificationManager.buildNotificationSpec(
                ConnectionInfo(state = state, name = "OM7-40TB3T"),
                null,
            )
            assertNotNull(spec)
            assertEquals("OM7-40TB3T", spec!!.deviceLabel)
            assertTrue(spec.showDisconnectAction)
        }
    }

    @Test
    fun showsDisconnectWithBatteryWhenConnected() {
        val spec = Om7BleNotificationManager.buildNotificationSpec(
            ConnectionInfo(state = ConnectionState.CONNECTED, name = "OM7-40TB3T"),
            BatteryState(percent = 71, cellMv = 3960, charging = false, timestampMs = 1L),
        )
        assertNotNull(spec)
        assertEquals(71, spec!!.batteryPercent)
        assertTrue(spec.showDisconnectAction)
    }

    @Test
    fun fallsBackFromBlankNameToAddressToFallbackAndIgnoresBatteryTimestamp() {
        val blankName = Om7BleNotificationManager.buildNotificationSpec(
            ConnectionInfo(state = ConnectionState.CONNECTED, name = "   ", address = "AA:BB:CC:11:22:33"),
            null,
        )!!
        assertEquals("AA:BB:CC:11:22:33", blankName.deviceLabel)

        val bothBlank = Om7BleNotificationManager.buildNotificationSpec(
            ConnectionInfo(state = ConnectionState.CONNECTING, name = "", address = " "),
            null,
            fallbackName = "OM7",
        )!!
        assertEquals("OM7", bothBlank.deviceLabel)

        // Two battery snapshots differing ONLY by timestampMs produce equal NotificationSpecs (no ~2 Hz spam).
        val info = ConnectionInfo(state = ConnectionState.CONNECTED, name = "OM7-40TB3T")
        val s1 = Om7BleNotificationManager.buildNotificationSpec(info, BatteryState(80, 4010, false, timestampMs = 1_000L))
        val s2 = Om7BleNotificationManager.buildNotificationSpec(info, BatteryState(80, 4005, false, timestampMs = 2_000L))
        assertEquals(s1, s2)
    }
}
