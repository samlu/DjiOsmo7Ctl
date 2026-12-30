package com.a0soft.gphone.om7ctl.prefs

import com.a0soft.gphone.om7ctl.om7.control.GimbalPose
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.SpeedPreset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppPreferencesTest {
    @Test
    fun defaultsAndPersistenceWorkCorrectly() = runTest {
        val prefs = AppPreferences(InMemoryPreferencesDataStore())

        val initial = prefs.settingsFlow.first()
        assertEquals(SpeedPreset.MEDIUM, initial.speedPreset)
        assertTrue(initial.autoReconnect)
        assertTrue(initial.keepScreenOn)
        assertFalse(initial.volumeDownStop)
        assertFalse(initial.askedNotificationPermission)
        assertEquals(AppPreferences.DEFAULT_CONTROL_TAB, initial.activeControlTab)

        prefs.saveLastDevice("AA:BB:CC:11:22:33", "OM7-40TB3T")
        prefs.setSpeedPreset(SpeedPreset.FAST)
        prefs.setInvertYaw(true)
        prefs.setKeepScreenOn(false)
        prefs.setVolumeDownStop(true)
        prefs.setAskedNotificationPermission(true)
        prefs.setActiveControlTab("JOYSTICK")

        val updated = prefs.settingsFlow.first()
        assertEquals("AA:BB:CC:11:22:33", updated.lastDeviceAddress)
        assertEquals(SpeedPreset.FAST, updated.speedPreset)
        assertEquals(80f, updated.maxSpeedDps, 0.01f)
        assertTrue(updated.invertYaw)
        assertFalse(updated.keepScreenOn)
        assertTrue(updated.volumeDownStop)
        assertTrue(updated.askedNotificationPermission)
        assertEquals("JOYSTICK", updated.activeControlTab)
        assertEquals(null, updated.homePose)

        val pose = GimbalPose(panMotorDeg = 24.5f, pitchDeg = -8.0f, rollDeg = -179.5f, mountState = MountState.LANDSCAPE)
        prefs.saveHomePose(pose)
        assertEquals(pose, prefs.settingsFlow.first().homePose)

        prefs.clearHomePose()
        assertEquals(null, prefs.settingsFlow.first().homePose)

        // Remaining setters, speed clamping, clearing saved device, and invalid enum fallback.
        prefs.setInvertPitch(true)
        prefs.setInvertRoll(true)
        prefs.setAutoReconnect(false)
        prefs.setMaxSpeedDps(999f) // clamps to 120
        assertEquals(120f, prefs.settingsFlow.first().maxSpeedDps, 0.01f)
        prefs.setMaxSpeedDps(1f) // clamps to 5
        assertEquals(5f, prefs.settingsFlow.first().maxSpeedDps, 0.01f)
        assertTrue(prefs.settingsFlow.first().invertPitch)
        assertTrue(prefs.settingsFlow.first().invertRoll)
        assertFalse(prefs.settingsFlow.first().autoReconnect)

        prefs.saveLastDevice(null, null)
        assertEquals(null, prefs.settingsFlow.first().lastDeviceAddress)
        assertEquals(null, prefs.settingsFlow.first().lastDeviceName)
    }
}
