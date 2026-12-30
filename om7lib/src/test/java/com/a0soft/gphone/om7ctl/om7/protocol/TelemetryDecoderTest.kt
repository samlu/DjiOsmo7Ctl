package com.a0soft.gphone.om7ctl.om7.protocol

import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.fakes.FakeGimbal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TelemetryDecoderTest {
    private fun quatPayload(w: Float, x: Float, y: Float, z: Float, panMotorDeg: Float = 0f, limitFlags: Int = 0): ByteArray {
        val p = ByteArray(49)
        val panDeci = (panMotorDeg * 10f).toInt()
        p[8] = (panDeci and 0xFF).toByte()
        p[9] = (panDeci ushr 8).toByte()
        p[10] = limitFlags.toByte()
        ByteBuffer.wrap(p, 24, 16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(w); putFloat(x); putFloat(y); putFloat(z)
        }
        return p
    }

    @Test
    fun decodesUnitAndNonUnitQuaternionAndRejectsInvalid() {
        val decoder = TelemetryDecoder()
        val q = FakeGimbal.eulerDegToQuat(yawDeg = 35f, pitchDeg = -12f, rollDeg = -90f)
        // Scale by 2x to confirm normalization.
        val att = decoder.decodeAttitude(quatPayload(q[0] * 2f, q[1] * 2f, q[2] * 2f, q[3] * 2f, panMotorDeg = 18.5f, limitFlags = 0x80), 100L)
        assertNotNull(att)
        assertTrue(att!!.fromQuaternion)
        assertEquals(35f, att.yawDeg, 0.2f)
        assertEquals(-12f, att.pitchDeg, 0.2f)
        assertEquals(-90f, att.rollDeg, 0.2f)
        assertEquals(18.5f, att.panMotorDeg!!, 0.1f)
        assertTrue(att.isAsleepOrFolded)

        // NaN and near-zero norm dropped with warning.
        var warned = 0
        assertNull(decoder.decodeAttitude(quatPayload(Float.NaN, 0f, 0f, 1f), 200L) { warned++ })
        assertNull(decoder.decodeAttitude(quatPayload(Float.POSITIVE_INFINITY, 0f, 0f, 1f), 200L) { warned++ })
        assertNull(decoder.decodeAttitude(quatPayload(1e-6f, 0f, 0f, 0f), 200L) { warned++ })
        assertEquals(3, warned)
    }

    @Test
    fun holdsLastGoodYawRollNearGimbalLock() {
        val decoder = TelemetryDecoder()
        val qGood = FakeGimbal.eulerDegToQuat(yawDeg = 20f, pitchDeg = 10f, rollDeg = -5f)
        decoder.decodeAttitude(quatPayload(qGood[0], qGood[1], qGood[2], qGood[3]), 100L)

        val qLock = FakeGimbal.eulerDegToQuat(yawDeg = 140f, pitchDeg = 89.6f, rollDeg = 70f)
        val locked = decoder.decodeAttitude(quatPayload(qLock[0], qLock[1], qLock[2], qLock[3]), 200L)!!
        assertTrue(locked.gimbalLockRegion)
        assertEquals(20f, locked.yawDeg, 0.2f)
        assertEquals(-5f, locked.rollDeg, 0.2f)
    }

    @Test
    fun decodesLegacyFallbackOrderPitchRollYaw() {
        val decoder = TelemetryDecoder()
        val p = ByteArray(6)
        // pitch=10.0, roll=-20.0, yaw=30.0
        putI16(p, 0, 100)
        putI16(p, 2, -200)
        putI16(p, 4, 300)
        val att = decoder.decodeAttitude(p, 50L)!!
        assertFalse(att.fromQuaternion)
        assertEquals(10f, att.pitchDeg, 0.01f)
        assertEquals(-20f, att.rollDeg, 0.01f)
        assertEquals(30f, att.yawDeg, 0.01f)
    }

    @Test
    fun standby0427SignatureTestedBeforePortraitBit() {
        val standby = byteArrayOf(0x00, 0x00, 0x11, 0x00, 0x01)
        val standbyOm7 = byteArrayOf(0x00, 0x84.toByte(), 0x00, 0x00, 0x21)
        val wakingOm7 = byteArrayOf(0x00, 0x80.toByte(), 0x00, 0x02, 0x00)
        val activeOm7Landscape = byteArrayOf(0x28, 0x80.toByte(), 0x00, 0x02, 0x00)
        val portrait = byteArrayOf(0x00, 0x00, 0x10, 0x00, 0x00)
        val landscape = byteArrayOf(0x00, 0x00, 0x01, 0x00, 0x00)
        assertEquals(MountState.STANDBY, TelemetryDecoder.decodeMountState(standby))
        assertEquals(MountState.STANDBY, TelemetryDecoder.decodeMountState(standbyOm7))
        assertEquals(MountState.LANDSCAPE, TelemetryDecoder.decodeMountState(wakingOm7))
        assertEquals(MountState.LANDSCAPE, TelemetryDecoder.decodeMountState(activeOm7Landscape))
        assertEquals(MountState.PORTRAIT, TelemetryDecoder.decodeMountState(portrait))
        assertEquals(MountState.LANDSCAPE, TelemetryDecoder.decodeMountState(landscape))
    }

    @Test
    fun unwrapAngleCrossesPlusMinus180ShortestArc() {
        assertEquals(182f, TelemetryDecoder.unwrapAngle(179f, -178f), 0.01f)
        assertEquals(-182f, TelemetryDecoder.unwrapAngle(-179f, 178f), 0.01f)
    }

    @Test
    fun decodesHandleStickBatteryAndModelId() {
        val stick = ByteArray(8)
        putI16(stick, 0, -660)
        putI16(stick, 2, 330)
        stick[4] = 0x10
        stick[5] = 0x20
        stick[6] = 0x08
        val hs = TelemetryDecoder.decodeHandleState(stick, 99L)!!
        assertEquals(-1f, hs.normX, 0.01f)
        assertEquals(0.5f, hs.normY, 0.01f)
        assertTrue(hs.isStickDeflected)
        assertTrue(hs.triggerClick)
        assertTrue(hs.switchPressed)
        assertTrue(hs.recordPressed)

        val battPayload = ByteArray(40)
        battPayload[0] = 84
        putI16(battPayload, 16, 4050)
        battPayload[39] = 1
        val batt = TelemetryDecoder.decodeBattery(battPayload, 100L)!!
        assertEquals(84, batt.percent)
        assertEquals(4050, batt.cellMv)
        assertTrue(batt.charging)

        assertEquals(TelemetryDecoder.MODEL_OM7, TelemetryDecoder.decodeModelId(byteArrayOf(0x6A)))
    }

    @Test
    fun rejectsAllZero49BytePacketShortPayloadsAndDecodesExtendedFields() {
        val decoder = TelemetryDecoder()

        // Short < 6 B payload returns null.
        assertNull(decoder.decodeAttitude(ByteArray(5), 10L))

        // All-zero 49-byte packet is dropped with warning instead of emitting (0,0,0).
        var warned = false
        assertNull(decoder.decodeAttitude(ByteArray(49), 20L) { warned = true })
        assertTrue(warned)

        // Extended fields: modeByte[6] and tiltMotorDeg[20..21].
        val q = FakeGimbal.eulerDegToQuat(10f, 5f, -180f)
        val p = quatPayload(q[0], q[1], q[2], q[3], panMotorDeg = -12.5f)
        p[6] = 0x02
        putI16(p, 20, -145)
        val att = decoder.decodeAttitude(p, 30L)!!
        assertEquals(0x02, att.modeByte)
        assertEquals(-14.5f, att.tiltMotorDeg!!, 0.05f)

        // 04/27 < 3 B -> UNKNOWN.
        assertEquals(MountState.UNKNOWN, TelemetryDecoder.decodeMountState(byteArrayOf(0, 0)))

        // 04/57 remaining flags and short payload.
        assertNull(TelemetryDecoder.decodeHandleState(ByteArray(3), 1L))
        val flagsPayload = ByteArray(7).also {
            it[4] = (0x60 or 0x80).toByte() // triggerDoubleOrHold + zoomUpClick
            it[5] = (0x03 or 0x18 or 0x04).toByte() // zoomUpHold + zoomDownHold + zoomDownClick
        }
        val hs = TelemetryDecoder.decodeHandleState(flagsPayload, 5L)!!
        assertTrue(hs.triggerDoubleOrHold)
        assertTrue(hs.zoomUpClick)
        assertTrue(hs.zoomUpHold)
        assertTrue(hs.zoomDownHold)
        assertTrue(hs.zoomDownClick)

        // 05/06 clamping > 100% and empty payload.
        assertNull(TelemetryDecoder.decodeBattery(ByteArray(0), 1L))
        assertEquals(100, TelemetryDecoder.decodeBattery(byteArrayOf(150.toByte()), 1L)!!.percent)

        // Secondary quaternion 04/71 valid, short, and invalid.
        assertNull(TelemetryDecoder.decodeSecondaryQuaternion(ByteArray(12)))
        assertNull(TelemetryDecoder.decodeSecondaryQuaternion(ByteArray(16)))
        val q71 = ByteArray(16).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(q[0] * 3f); putFloat(q[1] * 3f); putFloat(q[2] * 3f); putFloat(q[3] * 3f)
            }
        }
        val decoded71 = TelemetryDecoder.decodeSecondaryQuaternion(q71)
        assertNotNull(decoded71)
        assertEquals(q[0], decoded71!![0], 0.01f)

        // wrap180 and shortestDelta across ±180°.
        assertEquals(180f, TelemetryDecoder.wrap180(-180f), 0.01f)
        assertEquals(-170f, TelemetryDecoder.wrap180(190f), 0.01f)
        assertEquals(4f, TelemetryDecoder.shortestDelta(-178f, 178f), 0.01f)
        assertEquals(-4f, TelemetryDecoder.shortestDelta(178f, -178f), 0.01f)
    }

    private fun putI16(b: ByteArray, offset: Int, v: Int) {
        b[offset] = (v and 0xFF).toByte()
        b[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }
}
