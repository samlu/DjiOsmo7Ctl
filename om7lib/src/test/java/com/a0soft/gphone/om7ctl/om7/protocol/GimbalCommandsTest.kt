package com.a0soft.gphone.om7ctl.om7.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class GimbalCommandsTest {
    @Test
    fun speedEncodesYawRollPitchOrderWithWatchdogAndClamps() {
        val payload = GimbalCommands.speed(
            yawDps = 20f,
            rollDps = -15f,
            pitchDps = 200f, // clamped to +120°/s
            durationS = 0.2f,
        )
        assertEquals(8, payload.size)
        // OM7 verified camera-view signs: SIGN_YAW = -1, SIGN_ROLL = -1, SIGN_PITCH = -1.
        assertEquals(-200, TelemetryDecoder.readInt16Le(payload, 0))   // yaw
        assertEquals(150, TelemetryDecoder.readInt16Le(payload, 2))    // roll
        assertEquals(-1200, TelemetryDecoder.readInt16Le(payload, 4))  // pitch clamped
        assertEquals(0x80.toByte(), payload[6])
        assertEquals(2.toByte(), payload[7])
    }

    @Test
    fun speedRespectsUserCapBeforeHardwareLimit() {
        val payload = GimbalCommands.speed(yawDps = 80f, rollDps = 0f, pitchDps = -60f, maxSpeedDps = 40f)
        assertEquals(-400, TelemetryDecoder.readInt16Le(payload, 0))
        assertEquals(400, TelemetryDecoder.readInt16Le(payload, 4))
    }

    @Test
    fun angleEncodesRelativeAndAbsoluteModes() {
        val rel = GimbalCommands.angle(yawDeg = 5f, rollDeg = -10f, pitchDeg = 180f, relative = true, durationS = 0.5f)
        assertEquals(-50, TelemetryDecoder.readInt16Le(rel, 0))
        assertEquals(100, TelemetryDecoder.readInt16Le(rel, 2))
        assertEquals(-1800, TelemetryDecoder.readInt16Le(rel, 4))
        assertEquals(0x04.toByte(), rel[6])
        assertEquals(5.toByte(), rel[7])

        val abs = GimbalCommands.angle(0f, 0f, 0f, relative = false, durationS = 1.0f)
        assertEquals(0x05.toByte(), abs[6])
    }

    @Test
    fun orientationEncodesPortrait900AndLandscape0() {
        assertEquals(900, TelemetryDecoder.readInt16Le(GimbalCommands.orientation(true), 0))
        assertEquals(0, TelemetryDecoder.readInt16Le(GimbalCommands.orientation(false), 0))
    }

    @Test
    fun zeroSpeedVersionQueryDurationClampAndNonFiniteInputsSafe() {
        val zero = GimbalCommands.zeroSpeed()
        assertEquals(8, zero.size)
        assertEquals(0, TelemetryDecoder.readInt16Le(zero, 0))
        assertEquals(0, TelemetryDecoder.readInt16Le(zero, 2))
        assertEquals(0, TelemetryDecoder.readInt16Le(zero, 4))
        assertEquals(GimbalCommands.SPEED_FLAG_BYTE, zero[6])
        assertEquals(GimbalCommands.DEFAULT_WATCHDOG_BYTE, zero[7])

        assertEquals(0, GimbalCommands.versionQuery().size)

        // Watchdog duration clamped to 1..3 (0.1..0.3 s).
        assertEquals(1.toByte(), GimbalCommands.speed(0f, 0f, 0f, durationS = 0.0f)[7])
        assertEquals(3.toByte(), GimbalCommands.speed(0f, 0f, 0f, durationS = 5.0f)[7])

        // NaN / Infinity never throw and encode safely as 0 with valid watchdog byte.
        val nanSpeed = GimbalCommands.speed(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, durationS = Float.NaN, maxSpeedDps = Float.NaN)
        assertEquals(0, TelemetryDecoder.readInt16Le(nanSpeed, 0))
        assertEquals(0, TelemetryDecoder.readInt16Le(nanSpeed, 2))
        assertEquals(0, TelemetryDecoder.readInt16Le(nanSpeed, 4))
        assertEquals(2.toByte(), nanSpeed[7])

        val nanAngle = GimbalCommands.angle(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, relative = true, durationS = Float.NaN)
        assertEquals(0, TelemetryDecoder.readInt16Le(nanAngle, 0))
        assertEquals(0, TelemetryDecoder.readInt16Le(nanAngle, 2))
        assertEquals(0, TelemetryDecoder.readInt16Le(nanAngle, 4))
        assertEquals(1.toByte(), nanAngle[7])
    }
}
