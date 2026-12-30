package com.a0soft.gphone.om7ctl.om7.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GimbalSafetyGateTest {
    @Test
    fun allowsVerifiedVersionYawPitchRollOrientationAndStop() {
        val gate = GimbalSafetyGate()
        assertTrue(gate.check(0x00, 0x01, byteArrayOf()).allowed)
        assertTrue(gate.check(0x04, 0x0C, GimbalCommands.speed(10f, 0f, -15f)).allowed)
        assertTrue(gate.check(0x04, 0x0C, GimbalCommands.speed(0f, 10f, 0f)).allowed) // roll verified live
        assertTrue(gate.check(0x04, 0x3A, GimbalCommands.orientation(true)).allowed) // 04/3A verified live
        // STOP is an ordinary valid 04/0C frame.
        assertTrue(gate.check(0x04, 0x0C, GimbalCommands.zeroSpeed()).allowed)
        // 04/14 remains unverified until brought up on hardware.
        assertFalse(gate.check(0x04, 0x14, GimbalCommands.angle(5f, 0f, 0f, true, 0.5f)).allowed)
    }

    @Test
    fun blocksForbiddenCommandsEvenWhenExperimentalIsOn() {
        val gate = GimbalSafetyGate(experimentalEnabled = true)
        val forbidden = listOf(
            0x08, // calibrate
            0x0D, // suspend
            0x11, // save params
            0x13, // reset params
            0x39, // lock
            0x99, // unknown
        )
        for (cmdId in forbidden) {
            assertFalse("Expected 04/%02X to be blocked".format(cmdId), gate.check(0x04, cmdId, byteArrayOf()).allowed)
        }
        // 04/4C blocked for ALL modes (0, 1, 2, 3, 255) in v0.0.1.
        for (mode in listOf(0, 1, 2, 3, 255)) {
            assertFalse("04/4C mode=$mode must be blocked", gate.check(0x04, 0x4C, byteArrayOf(mode.toByte(), 0)).allowed)
        }
        // Unknown cmdSet and non-empty 00/01.
        assertFalse(gate.check(0x05, 0x01, byteArrayOf()).allowed)
        assertFalse(gate.check(0x00, 0x01, byteArrayOf(1)).allowed)
    }

    @Test
    fun enforcesExperimentalFlagOnUnverifiedOpcodesAndRoll() {
        val gate = GimbalSafetyGate(
            rollVerified = false,
            angleMoveVerified = false,
            orientationVerified = false,
            experimentalEnabled = false,
        )
        assertFalse(gate.check(0x04, 0x0C, GimbalCommands.speed(0f, 10f, 0f)).allowed)
        assertFalse(gate.check(0x04, 0x14, GimbalCommands.angle(5f, 0f, 0f, true, 0.5f)).allowed)
        assertFalse(gate.check(0x04, 0x3A, GimbalCommands.orientation(true)).allowed)

        gate.experimentalEnabled = true
        assertTrue(gate.check(0x04, 0x0C, GimbalCommands.speed(0f, 10f, 0f)).allowed)
        assertTrue(gate.check(0x04, 0x14, GimbalCommands.angle(5f, 0f, 0f, true, 0.5f)).allowed)
        assertTrue(gate.check(0x04, 0x3A, GimbalCommands.orientation(true)).allowed)
    }

    @Test
    fun rejectsBadDurationAndOutOfBoundsSpeed() {
        val gate = GimbalSafetyGate(experimentalEnabled = true)
        val dur0 = GimbalCommands.zeroSpeed().also { it[7] = 0 }
        val dur4 = GimbalCommands.zeroSpeed().also { it[7] = 4 }
        assertFalse(gate.check(0x04, 0x0C, dur0).allowed)
        assertFalse(gate.check(0x04, 0x0C, dur4).allowed)

        val overSpeed = GimbalCommands.zeroSpeed().also {
            it[0] = (1201 and 0xFF).toByte()
            it[1] = (1201 ushr 8).toByte()
        }
        assertFalse(gate.check(0x04, 0x0C, overSpeed).allowed)

        // Negative yaw, roll, and pitch out-of-bounds (-1201 / +1201)
        for (offset in listOf(0, 2, 4)) {
            for (v in listOf(1201, -1201)) {
                val bad = GimbalCommands.zeroSpeed().also {
                    it[offset] = (v and 0xFF).toByte()
                    it[offset + 1] = (v ushr 8).toByte()
                }
                assertFalse("offset=$offset v=$v must be rejected", gate.check(0x04, 0x0C, bad).allowed)
            }
        }
    }

    @Test
    fun rejectsMalformedPayloadsAndUnknownGeneralCommands() {
        val gate = GimbalSafetyGate(experimentalEnabled = true)

        // Unknown general command 00/02
        assertFalse(gate.check(0x00, 0x02, byteArrayOf()).allowed)

        // 04/0C bad length and bad flag byte
        assertFalse(gate.check(0x04, 0x0C, ByteArray(7)).allowed)
        val badFlag = GimbalCommands.zeroSpeed().also { it[6] = 0x00 }
        assertFalse(gate.check(0x04, 0x0C, badFlag).allowed)

        // 04/14 bad length, bad mode, out-of-bounds angle, zero duration
        assertFalse(gate.check(0x04, 0x14, ByteArray(4)).allowed)
        val badMode = GimbalCommands.angle(0f, 0f, 0f, true, 0.5f).also { it[6] = 0x03 }
        assertFalse(gate.check(0x04, 0x14, badMode).allowed)
        val badAngle = GimbalCommands.angle(0f, 0f, 0f, true, 0.5f).also {
            it[0] = (1801 and 0xFF).toByte()
            it[1] = (1801 ushr 8).toByte()
        }
        assertFalse(gate.check(0x04, 0x14, badAngle).allowed)
        val zeroDur = GimbalCommands.angle(0f, 0f, 0f, true, 0.5f).also { it[7] = 0 }
        assertFalse(gate.check(0x04, 0x14, zeroDur).allowed)

        // 04/3A bad length and invalid angle (450 != 0/900)
        assertFalse(gate.check(0x04, 0x3A, ByteArray(1)).allowed)
        assertFalse(gate.check(0x04, 0x3A, byteArrayOf((450 and 0xFF).toByte(), (450 ushr 8).toByte())).allowed)
    }
}
