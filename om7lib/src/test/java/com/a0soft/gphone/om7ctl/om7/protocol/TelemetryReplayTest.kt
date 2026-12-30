package com.a0soft.gphone.om7ctl.om7.protocol

import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.fakes.FakeGimbal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TelemetryReplayTest {
    @Test
    fun replaysSplitAndCoalescedFff4Stream() {
        val parser = DumlParser()
        val decoder = TelemetryDecoder()

        val q = FakeGimbal.eulerDegToQuat(15f, -5f, -90f)
        val attPayload = ByteArray(49).also {
            ByteBuffer.wrap(it, 24, 16).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(q[0]); putFloat(q[1]); putFloat(q[2]); putFloat(q[3])
            }
        }
        val fAtt = DumlCodec.build(0x04, 0x05, attPayload, seq = 1, sender = 0x04, receiver = 0x02)
        val fMount = DumlCodec.build(0x04, 0x27, byteArrayOf(0x00, 0x00, 0x11, 0x00, 0x01), seq = 2, sender = 0x04, receiver = 0x02)
        val fModel = DumlCodec.build(0x04, 0x1C, byteArrayOf(0x6A), seq = 3, sender = 0x04, receiver = 0x02)
        val handlePayload = ByteArray(7).also {
            it[0] = (330 and 0xFF).toByte()
            it[1] = (330 ushr 8).toByte()
            it[4] = 0x10
        }
        val fHandle = DumlCodec.build(0x04, 0x57, handlePayload, seq = 4, sender = 0x04, receiver = 0x02)
        val battPayload = ByteArray(40).also {
            it[0] = 77
            it[39] = 1
        }
        val fBatt = DumlCodec.build(0x05, 0x06, battPayload, seq = 5, sender = 0x05, receiver = 0x02)

        val stream = fAtt + fMount + fModel + fHandle + fBatt
        val frames = mutableListOf<DumlFrame>()
        var i = 0
        while (i < stream.size) {
            val end = (i + 7).coerceAtMost(stream.size)
            frames.addAll(parser.feed(stream.copyOfRange(i, end)))
            i = end
        }

        assertEquals(5, frames.size)
        val att = decoder.decodeAttitude(frames[0].payload, 10L)
        assertNotNull(att)
        assertEquals(15f, att!!.yawDeg, 0.2f)
        assertEquals(MountState.STANDBY, TelemetryDecoder.decodeMountState(frames[1].payload))
        assertEquals(0x6A, TelemetryDecoder.decodeModelId(frames[2].payload))
        val hs = TelemetryDecoder.decodeHandleState(frames[3].payload, 11L)!!
        assertEquals(0.5f, hs.normX, 0.01f)
        val batt = TelemetryDecoder.decodeBattery(frames[4].payload, 12L)!!
        assertEquals(77, batt.percent)
        assertEquals(true, batt.charging)
        assertEquals(0L, parser.crcErrors)
    }
}
