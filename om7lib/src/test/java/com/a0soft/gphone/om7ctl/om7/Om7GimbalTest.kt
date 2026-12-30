package com.a0soft.gphone.om7ctl.om7

import com.a0soft.gphone.om7ctl.om7.control.ConnectionState
import com.a0soft.gphone.om7ctl.om7.control.GimbalAxis
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.OperationState
import com.a0soft.gphone.om7ctl.om7.fakes.FakeGimbal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Om7GimbalTest {
    @Test
    fun singleClassFacadeExposesAllUiIndependentApis() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal()
        val logs = mutableListOf<String>()
        val logger = Om7Logger { level, sub, msg, _ -> logs.add("${level.name}/$sub: $msg") }

        val om7 = Om7Gimbal.createForTransport(
            transport = fake,
            tickDispatcher = dispatcher,
            logger = logger,
            nowMs = { testScheduler.currentTime },
        )

        try {
            om7.connect("AA:BB:CC:11:22:33", "OM7-UNIT")
            assertEquals(ConnectionState.CONNECTED, om7.connectionInfo.value.state)
            runCurrent()

            fake.emitAttitudeQuat(yawDeg = 12f, pitchDeg = -3f, rollDeg = -90f)
            fake.emitMountState(byteArrayOf(0x00, 0x00, 0x10, 0x00, 0x00))
            fake.emitBattery(77, charging = false)
            runCurrent()

            assertNotNull(om7.attitude.value)
            assertEquals(MountState.PORTRAIT, om7.mountState.value)
            assertEquals(77, om7.battery.value?.percent)

            val ping = om7.pingVersion()
            assertTrue(ping.ok)
            assertEquals("GB98W", om7.hardwareVersion.value)

            // Default Experimental is OFF; verified Roll & Orientation are enabled, 04/14 stays gated.
            assertFalse(om7.experimentalCommandsEnabled.value)
            assertTrue(om7.safetyCapabilities.value.rollEnabled)
            assertTrue(om7.safetyCapabilities.value.orientationEnabled)
            assertFalse(om7.safetyCapabilities.value.angleMoveEnabled)
            om7.setExperimentalCommandsEnabled(true)
            assertTrue(om7.safetyCapabilities.value.angleMoveEnabled)

            om7.pressAxisButton(GimbalAxis.YAW, +1)
            om7.emergencyStop()
            assertEquals(OperationState.Stopped, om7.operationState.value)
            assertEquals(1, fake.emergencyStopFrames.size)

            om7.onHostBackground()
            assertEquals(1, fake.pauseQuietCalls)
            om7.onHostForeground()
            assertEquals(1, fake.resumeQuietCalls)

            om7.disconnect(forget = true)
            assertTrue(fake.lastDisconnectForget)
            assertTrue(logs.isNotEmpty())
        } finally {
            om7.close()
        }
    }

    @Test
    fun disconnectSyncCancelsActiveMotionAndForwardsToTransport() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal()
        val om7 = Om7Gimbal.createForTransport(
            transport = fake,
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )

        try {
            om7.connect("AA:BB:CC:11:22:33", "OM7-UNIT")
            assertEquals(ConnectionState.CONNECTED, om7.connectionInfo.value.state)
            runCurrent()

            om7.pressAxisButton(GimbalAxis.YAW, +1)
            om7.disconnectSync(forget = false, timeoutMs = 250L)

            assertEquals(1, fake.disconnectSyncCalls)
            assertEquals(1, fake.disconnectCalls)
            assertFalse(fake.lastDisconnectForget)
            assertEquals(ConnectionState.DISCONNECTED, om7.connectionInfo.value.state)
        } finally {
            om7.close()
        }
    }
}
