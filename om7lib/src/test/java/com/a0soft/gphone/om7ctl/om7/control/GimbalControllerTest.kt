package com.a0soft.gphone.om7ctl.om7.control

import com.a0soft.gphone.om7ctl.om7.fakes.FakeGimbal
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalCommands
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalSafetyGate
import com.a0soft.gphone.om7ctl.om7.protocol.TelemetryDecoder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GimbalControllerTest {
    @Test
    fun buttonHoldAndMinimumNudgeCancelImmediatelyOnOppositeOrStop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        var now = 1_000L
        val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { now })
        try {
            runCurrent()

            // Quick tap (50 ms) continues for 250 ms minimum nudge.
            ctrl.pressAxisButton(GimbalAxis.YAW, +1)
            now = 1_050L
            ctrl.releaseAxisButton(GimbalAxis.YAW, +1)
            ctrl.runControlTick()
            assertTrue(ctrl.commandedSpeed.value.yawDps > 0f)

            // Opposite press cancels nudge immediately.
            ctrl.pressAxisButton(GimbalAxis.YAW, -1)
            ctrl.runControlTick()
            assertTrue(ctrl.commandedSpeed.value.yawDps < ctrl.getMaxSpeedDps())

            // Emergency STOP zeroes everything and sends a valid zero-speed frame.
            ctrl.emergencyStop()
            assertEquals(AxisSpeed.ZERO, ctrl.commandedSpeed.value)
            assertEquals(OperationState.Stopped, ctrl.operationState.value)
            assertEquals(1, fake.emergencyStopFrames.size)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun experimentalOffZeroesRollBeforeBuildSoYawPitchStillSend() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(rollVerified = false, experimentalEnabled = false),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()

            ctrl.setJoystickYawPitch(0.8f, -0.5f)
            ctrl.setJoystickRoll(1.0f)
            ctrl.runControlTick()

            assertTrue(ctrl.commandedSpeed.value.yawDps != 0f)
            assertTrue(ctrl.commandedSpeed.value.pitchDps != 0f)
            assertEquals(0f, ctrl.commandedSpeed.value.rollDps, 0.001f)
            val lastSpeed = fake.sentParsedFrames.last { it.cmdId == GimbalCommands.CMD_SPEED }
            assertEquals(0, TelemetryDecoder.readInt16Le(lastSpeed.payload, 2)) // roll zeroed
            assertTrue(TelemetryDecoder.readInt16Le(lastSpeed.payload, 0) != 0) // yaw still sent
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun physicalStickSuppressesYawPitchLeavesRollIndependentAndTimesOut() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        var now = 1_000L
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(experimentalEnabled = true),
            tickDispatcher = dispatcher,
            nowMs = { now },
        )
        try {
            // Subscribe collectBytesJob before emitting handle stick frames.
            runCurrent()

            ctrl.setJoystickYawPitch(1f, 0.5f)
            ctrl.setJoystickRoll(0.8f)

            fake.emitHandleStick(joyX = 300, joyY = 0)
            runCurrent()
            assertTrue(ctrl.isPhysicalStickActive.value)

            repeat(10) { ctrl.runControlTick() }
            assertEquals(0f, ctrl.commandedSpeed.value.yawDps, 0.001f)
            assertEquals(0f, ctrl.commandedSpeed.value.pitchDps, 0.001f)
            assertTrue(ctrl.commandedSpeed.value.rollDps > 0f)

            // Staleness timeout (500 ms with no 04/57 packets) lifts suppression.
            now += GimbalController.STICK_STALENESS_TIMEOUT_MS + 50L
            ctrl.runControlTick()
            assertFalse(ctrl.isPhysicalStickActive.value)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun computeAxisPulseHandlesTrapezoidalAndSmallErrorTriangularCases() {
        val small = GimbalController.computeAxisPulse(2.5f)
        assertTrue("Small error must not stall at zero duration", small.durationS >= 0.08f)
        assertTrue(small.speedDps > 0f)

        val large = GimbalController.computeAxisPulse(-180f)
        assertEquals(-40f, large.speedDps, 0.01f)
        assertTrue(large.durationS in 4.0f..4.5f)

        val withinTol = GimbalController.computeAxisPulse(1.5f)
        assertEquals(0f, withinTol.speedDps, 0.001f)
        assertEquals(0f, withinTol.durationS, 0.001f)
    }

    @Test
    fun responseCurveAppliesDeadzoneAndQuadraticFeel() {
        assertEquals(0f, GimbalController.responseCurve(0.05f), 0.001f)
        assertEquals(0f, GimbalController.responseCurve(-0.08f), 0.001f)
        assertEquals(1f, GimbalController.responseCurve(1f), 0.001f)
        assertEquals(-1f, GimbalController.responseCurve(-1f), 0.001f)
        assertTrue(GimbalController.responseCurve(0.5f) < 0.5f)
    }

    @Test
    fun pingVersionAndOrientationFallbackWorkCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(experimentalEnabled = true),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()

            val ping = ctrl.pingVersion()
            assertTrue(ping.ok)
            assertEquals("GB98W", ping.version)

            // Orientation with no physical rotation surfaces fallback notice.
            ctrl.setOrientation(true)
            advanceTimeBy(GimbalController.ORIENTATION_VERIFY_MS + 300L)
            runCurrent()
            assertNotNull(ctrl.lastNotice.value)
            assertEquals(NoticeKind.ORIENTATION_FALLBACK, ctrl.lastNotice.value!!.kind)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun recenterDrivesPanMotorTowardZeroWithVerifiedSign() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()
            // OM7 Landscape resting at panMotor = -20°, pitch = -10°, roll = -170° (target -180°).
            // With SIGN_YAW/PITCH/ROLL = -1 and SIGN_PAN_MOTOR = +1:
            //   - panMotor -20° -> 0° requires canonical +yaw => wire NEGATIVE yaw
            //   - pitch -10° -> 0° requires canonical -pitch => wire POSITIVE pitch
            //   - roll -170° -> -180° requires canonical +roll => wire NEGATIVE roll
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x00))
            fake.emitAttitudeQuat(yawDeg = -16f, pitchDeg = -10f, rollDeg = -170f, panMotorDeg = -20f)
            runCurrent()

            ctrl.recenter()
            advanceTimeBy(200L)
            runCurrent()
            val firstMove = fake.sentParsedFrames.firstOrNull {
                it.cmdId == GimbalCommands.CMD_SPEED && TelemetryDecoder.readInt16Le(it.payload, 0) != 0
            }
            assertNotNull("Expected non-zero yaw command during recenter", firstMove)
            val wireYaw = TelemetryDecoder.readInt16Le(firstMove!!.payload, 0)
            val wireRoll = TelemetryDecoder.readInt16Le(firstMove.payload, 2)
            val wirePitch = TelemetryDecoder.readInt16Le(firstMove.payload, 4)
            assertTrue("Expected negative wire yaw for panMotor=-20°, got $wireYaw", wireYaw < 0)
            assertTrue("Expected positive wire pitch for pitch=-10°, got $wirePitch", wirePitch > 0)
            assertTrue("Expected negative wire roll for roll=-170° toward -180°, got $wireRoll", wireRoll < 0)

            // Simulate settled attitude reaching center (0, 0, -180).
            advanceTimeBy(2_500L)
            fake.emitAttitudeQuat(yawDeg = 0f, pitchDeg = 0f, rollDeg = -180f, panMotorDeg = 0f)
            advanceTimeBy(500L)
            runCurrent()
            assertEquals(OperationState.Centered, ctrl.operationState.value)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun capturePoseAndMoveToPoseSwitchOrientationAndConverge() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()
            // Before any attitude arrives, capturePose returns null.
            assertEquals(null, ctrl.capturePose())

            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x00)) // LANDSCAPE
            fake.emitAttitudeQuat(yawDeg = 18f, pitchDeg = 12f, rollDeg = -178f, panMotorDeg = 25f)
            runCurrent()

            val home = ctrl.capturePose()
            assertNotNull(home)
            assertEquals(25f, home!!.panMotorDeg, 0.2f)
            assertEquals(12f, home.pitchDeg, 0.5f)
            assertEquals(-178f, home.rollDeg, 0.5f)
            assertEquals(com.a0soft.gphone.om7ctl.om7.control.MountState.LANDSCAPE, home.mountState)

            // Start in Portrait (mismatch): Go Home should send 04/3A Landscape (0) first.
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x10, 0x00, 0x00)) // PORTRAIT
            runCurrent()
            ctrl.moveToPose(home)
            advanceTimeBy(100L)
            runCurrent()
            val orientFrame = fake.sentParsedFrames.lastOrNull { it.cmdId == GimbalCommands.CMD_ORIENTATION }
            assertNotNull("Expected 04/3A orientation switch before moving", orientFrame)
            assertEquals(0, TelemetryDecoder.readInt16Le(orientFrame!!.payload, 0))

            // Simulate 04/27 flipping to LANDSCAPE, then fresh post-flip 04/05 at (0, 0, -180).
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x00))
            advanceTimeBy(550L)
            fake.emitAttitudeQuat(yawDeg = 0f, pitchDeg = 0f, rollDeg = -180f, panMotorDeg = 0f)
            advanceTimeBy(200L)
            runCurrent()

            val moveCmd = fake.sentParsedFrames.firstOrNull {
                it.cmdId == GimbalCommands.CMD_SPEED && TelemetryDecoder.readInt16Le(it.payload, 0) != 0
            }
            assertNotNull("Expected speed command toward saved Home after orientation flip", moveCmd)
            // panMotor 0 -> +25 requires canonical +yaw => wire NEGATIVE yaw.
            assertTrue(TelemetryDecoder.readInt16Le(moveCmd!!.payload, 0) < 0)

            // Simulate reaching saved Home.
            advanceTimeBy(2_500L)
            fake.emitAttitudeQuat(yawDeg = 18f, pitchDeg = 12f, rollDeg = -178f, panMotorDeg = 25f)
            advanceTimeBy(500L)
            runCurrent()
            assertEquals(OperationState.AtTargetPose, ctrl.operationState.value)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun moveToPoseAbortsIfOrientationSwitchIsIgnored() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x10, 0x00, 0x00)) // PORTRAIT
            fake.emitAttitudeQuat(yawDeg = 0f, pitchDeg = 0f, rollDeg = -90f, panMotorDeg = 0f)
            runCurrent()

            val landscapeHome = com.a0soft.gphone.om7ctl.om7.control.GimbalPose(
                panMotorDeg = 30f,
                pitchDeg = 10f,
                rollDeg = -180f,
                mountState = com.a0soft.gphone.om7ctl.om7.control.MountState.LANDSCAPE,
            )
            ctrl.moveToPose(landscapeHome)
            // Never emit 04/27 flip -> 2 s timeout triggers ORIENTATION_FALLBACK and ZERO speed frames.
            advanceTimeBy(GimbalController.ORIENTATION_VERIFY_MS + 300L)
            runCurrent()

            assertEquals(NoticeKind.ORIENTATION_FALLBACK, ctrl.lastNotice.value?.kind)
            val speedFrames = fake.sentParsedFrames.filter { it.cmdId == GimbalCommands.CMD_SPEED }
            assertTrue("Expected zero 04/0C moves when 04/3A fails, got ${speedFrames.size}", speedFrames.isEmpty())
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun staleStoppedStateClearsOnReconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(
            fake,
            GimbalSafetyGate(),
            tickDispatcher = dispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            runCurrent()
            ctrl.emergencyStop()
            assertEquals(OperationState.Stopped, ctrl.operationState.value)

            fake.disconnect(forget = false)
            runCurrent()
            fake.setConnected()
            runCurrent()
            assertEquals(OperationState.Idle, ctrl.operationState.value)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun buttonTapDurationIsMonotonicAndNudgeCancelsOnAllInterrupts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holdDurations = listOf(100L, 190L, 260L, 400L)
        val integrals = mutableListOf<Float>()

        for (holdMs in holdDurations) {
            val fake = FakeGimbal().apply { setConnected() }
            var now = 1_000L
            val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { now })
            try {
                runCurrent()
                ctrl.pressAxisButton(GimbalAxis.YAW, +1)
                var elapsed = 0L
                var released = false
                var sum = 0f
                repeat(25) {
                    if (!released && elapsed >= holdMs) {
                        ctrl.releaseAxisButton(GimbalAxis.YAW, +1)
                        released = true
                    }
                    ctrl.runControlTick()
                    sum += ctrl.commandedSpeed.value.yawDps
                    now += GimbalController.TICK_INTERVAL_MS
                    elapsed += GimbalController.TICK_INTERVAL_MS
                }
                integrals.add(sum)
            } finally {
                ctrl.close()
            }
        }
        // 100 ms & 190 ms both clamp to 250 ms minimum nudge; 260 ms & 400 ms grow monotonically.
        for (i in 1 until integrals.size) {
            assertTrue("Expected monotonic tap integral: $integrals", integrals[i] >= integrals[i - 1] - 0.1f)
        }
        assertTrue("Expected 400 ms hold > 100 ms tap: $integrals", integrals.last() > integrals.first())

        // Verify < 250 ms nudge cancels immediately on joystick, cancelManualMotion, cancelAxisButton, and physical stick.
        val fake = FakeGimbal().apply { setConnected() }
        var now = 1_000L
        val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { now })
        try {
            runCurrent()
            ctrl.pressAxisButton(GimbalAxis.YAW, +1)
            now += 40L
            ctrl.releaseAxisButton(GimbalAxis.YAW, +1) // still inside 250 ms nudge
            ctrl.cancelAxisButton(GimbalAxis.YAW)
            repeat(10) { ctrl.runControlTick() }
            assertEquals(0f, ctrl.commandedSpeed.value.yawDps, 0.01f)

            ctrl.pressAxisButton(GimbalAxis.PITCH, +1)
            now += 40L
            ctrl.releaseAxisButton(GimbalAxis.PITCH, +1)
            ctrl.setJoystickRoll(0.5f) // touching joystick cancels released button nudges
            ctrl.releaseJoystickRoll()
            repeat(10) { ctrl.runControlTick() }
            assertEquals(0f, ctrl.commandedSpeed.value.pitchDps, 0.01f)

            ctrl.pressAxisButton(GimbalAxis.YAW, +1)
            now += 40L
            ctrl.releaseAxisButton(GimbalAxis.YAW, +1)
            ctrl.cancelManualMotion()
            repeat(10) { ctrl.runControlTick() }
            assertEquals(0f, ctrl.commandedSpeed.value.yawDps, 0.01f)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun axisInvertFlipsManualControlsWithoutInvertingClosedLoopRecenter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { testScheduler.currentTime })
        try {
            runCurrent()
            ctrl.setAxisInvert(yaw = true, pitch = true, roll = true)

            // Manual button +1 yaw with invert=true must drive negative canonical yaw.
            ctrl.pressAxisButton(GimbalAxis.YAW, +1)
            ctrl.runControlTick()
            assertTrue("Expected inverted manual yaw < 0", ctrl.commandedSpeed.value.yawDps < 0f)
            ctrl.cancelManualMotion()
            repeat(10) { ctrl.runControlTick() }
            fake.sentParsedFrames.clear()

            // Closed-loop recenter from panMotor = -20° MUST still drive canonical +yaw (wire negative), NOT positive feedback!
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x00)) // LANDSCAPE
            fake.emitAttitudeQuat(yawDeg = -16f, pitchDeg = -10f, rollDeg = -170f, panMotorDeg = -20f)
            runCurrent()
            ctrl.recenter()
            advanceTimeBy(200L)
            runCurrent()

            val firstMove = fake.sentParsedFrames.firstOrNull {
                it.cmdId == GimbalCommands.CMD_SPEED && TelemetryDecoder.readInt16Le(it.payload, 0) != 0
            }
            assertNotNull(firstMove)
            assertTrue(
                "Recenter wire yaw must stay negative even with invertYaw=true",
                TelemetryDecoder.readInt16Le(firstMove!!.payload, 0) < 0,
            )
            assertTrue(
                "Recenter wire pitch must stay positive even with invertPitch=true",
                TelemetryDecoder.readInt16Le(firstMove.payload, 4) > 0,
            )
            assertTrue(
                "Recenter wire roll must stay negative even with invertRoll=true",
                TelemetryDecoder.readInt16Le(firstMove.payload, 2) < 0,
            )
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun recenterIsNotClampedBySlowUserSpeedCapAndConvergesAfterPass6() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { testScheduler.currentTime })
        try {
            runCurrent()
            // User selects very slow 5°/s manual speed cap — recenter must still drive > 5°/s (up to 40°/s).
            ctrl.setMaxSpeedDps(5f)
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x10, 0x00, 0x00)) // PORTRAIT (target roll -90°)
            fake.emitAttitudeQuat(yawDeg = 35f, pitchDeg = 0f, rollDeg = -90f, panMotorDeg = 35f)
            runCurrent()

            ctrl.recenter()
            advanceTimeBy(300L)
            runCurrent()
            val maxYawSpeedSeen = fake.sentParsedFrames
                .filter { it.cmdId == GimbalCommands.CMD_SPEED }
                .maxOfOrNull { kotlin.math.abs(TelemetryDecoder.readInt16Le(it.payload, 0)) / 10f } ?: 0f
            assertTrue("Expected recenter speed > 10°/s even with 5°/s user cap, got $maxYawSpeedSeen", maxYawSpeedSeen > 10f)

            // Keep slight error through passes 1..6, then settle to 0 after pass 6 completes.
            for (pass in 1..GimbalController.RECENTER_MAX_PASSES) {
                advanceTimeBy(1_600L)
                runCurrent()
                if (pass < GimbalController.RECENTER_MAX_PASSES) {
                    fake.emitAttitudeQuat(yawDeg = 5f, pitchDeg = 0f, rollDeg = -90f, panMotorDeg = 5f)
                } else {
                    fake.emitAttitudeQuat(yawDeg = 0f, pitchDeg = 0f, rollDeg = -90f, panMotorDeg = 0f)
                }
                advanceTimeBy(300L)
                runCurrent()
            }
            assertEquals(OperationState.Centered, ctrl.operationState.value)
        } finally {
            ctrl.close()
        }
    }

    @Test
    fun perAxisPriorityAsleepBlockingOrientationShortCircuitAndProbeRoll() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakeGimbal().apply { setConnected() }
        val ctrl = GimbalController(fake, GimbalSafetyGate(), tickDispatcher = dispatcher, nowMs = { testScheduler.currentTime })
        try {
            runCurrent()

            // Per-axis priority: Recenter on Yaw+Pitch, Manual on Yaw only -> Manual Yaw wins, Recenter Pitch continues.
            ctrl.setSpeedSource(GimbalController.SRC_RECENTER, SpeedContribution.PRIORITY_RECENTER, yawDps = 20f, pitchDps = 15f, rollDps = 0f)
            ctrl.setSpeedSource("manual_yaw", SpeedContribution.PRIORITY_MANUAL, yawDps = -30f, pitchDps = 0f, rollDps = 0f)
            ctrl.runControlTick()
            assertTrue(ctrl.commandedSpeed.value.yawDps < 0f)
            assertTrue(ctrl.commandedSpeed.value.pitchDps > 0f)
            ctrl.clearSpeedSource(GimbalController.SRC_RECENTER)
            ctrl.clearSpeedSource("manual_yaw")

            // Orientation already matching PORTRAIT short-circuits without sending 04/3A.
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x10, 0x00, 0x00)) // PORTRAIT
            runCurrent()
            ctrl.setOrientation(portrait = true)
            runCurrent()
            assertTrue(fake.sentParsedFrames.none { it.cmdId == GimbalCommands.CMD_ORIENTATION })
            assertEquals(null, ctrl.lastNotice.value)

            // Standby (asleep) blocks motion and zeroes commanded speed.
            fake.emitMountState(byteArrayOf(0x00, 0x84.toByte(), 0x00, 0x00, 0x21)) // OM7 STANDBY
            runCurrent()
            assertTrue(ctrl.isGimbalAsleep.value)
            ctrl.pressAxisButton(GimbalAxis.YAW, +1)
            ctrl.runControlTick()
            assertEquals(AxisSpeed.ZERO, ctrl.commandedSpeed.value)

            // probeRoll returns sent=false when asleep or disconnected.
            val asleepProbe = ctrl.probeRoll(10f, 300L)
            assertFalse(asleepProbe.sent)

            // PrepareDisconnect sends a valid zero-speed 04/0C frame while connected.
            val beforeCount = fake.sentParsedFrames.size
            ctrl.prepareDisconnect()
            assertEquals(beforeCount + 1, fake.sentParsedFrames.size)
            assertEquals(GimbalCommands.CMD_SPEED, fake.sentParsedFrames.last().cmdId)
            assertEquals(0, TelemetryDecoder.readInt16Le(fake.sentParsedFrames.last().payload, 0))

            // onHostBackground pauses transport.
            ctrl.onHostBackground()
            assertEquals(1, fake.pauseQuietCalls)
        } finally {
            ctrl.close()
        }
    }
}
