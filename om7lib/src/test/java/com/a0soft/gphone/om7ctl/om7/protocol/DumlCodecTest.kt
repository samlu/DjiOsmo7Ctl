package com.a0soft.gphone.om7ctl.om7.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DumlCodecTest {
    /** Independent bitwise CRC-8/DJI (poly 0x31 reflected = 0x8C, init 0x77) to verify lookup table. */
    private fun referenceCrc8(data: ByteArray, length: Int): Int {
        var crc = 0x77
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8C else crc ushr 1
            }
        }
        return crc and 0xFF
    }

    /** Independent bitwise CRC-16/CCITT-DJI (poly 0x1021 reflected = 0x8408, init 0x3692). */
    private fun referenceCrc16(data: ByteArray, length: Int): Int {
        var crc = 0x3692
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8408 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    @Test
    fun buildsValidDumlFrameWithHardcodedReferenceCrcs() {
        // Known DUML v1 header vector: 55 15 04 -> CRC-8 = 0xA9
        val header = byteArrayOf(0x55, 0x15, 0x04)
        assertEquals(0xA9, DumlCodec.crc8(header, 3))
        assertEquals(0xA9, referenceCrc8(header, 3))

        val payload = GimbalCommands.zeroSpeed()
        val frame = DumlCodec.build(
            cmdSet = GimbalCommands.CMD_SET_GIMBAL,
            cmdId = GimbalCommands.CMD_SPEED,
            payload = payload,
            seq = 0x1234,
            flags = DumlCodec.FLAG_NO_ACK,
        )
        assertEquals(21, frame.size)
        assertEquals(0x55.toByte(), frame[0])
        assertEquals(21.toByte(), frame[1])
        assertEquals(0x04.toByte(), frame[2]) // version 1
        assertEquals(0xA9.toByte(), frame[3]) // hardcoded reference CRC-8
        assertEquals(0x34.toByte(), frame[6])
        assertEquals(0x12.toByte(), frame[7])

        val expectedCrc16 = referenceCrc16(frame, frame.size - 2)
        assertEquals(expectedCrc16, DumlCodec.crc16(frame, frame.size - 2))
        assertEquals((expectedCrc16 and 0xFF).toByte(), frame[frame.size - 2])
        assertEquals(((expectedCrc16 ushr 8) and 0xFF).toByte(), frame[frame.size - 1])
    }

    @Test
    fun parserReassemblesSplitMergedAndGarbagePrefixedFrames() {
        val f1 = DumlCodec.build(0x00, 0x01, byteArrayOf(), seq = 1, flags = 0x40)
        val f2 = DumlCodec.build(0x04, 0x0C, GimbalCommands.speed(10f, 0f, -5f), seq = 2)
        val combined = byteArrayOf(0x00, 0xFF.toByte(), 0x55, 0x01, 0x02, 0x03) + f1 + f2

        val parser = DumlParser()
        val decoded = mutableListOf<DumlFrame>()
        // Feed 3 bytes at a time to verify split reassembly.
        var idx = 0
        while (idx < combined.size) {
            val end = (idx + 3).coerceAtMost(combined.size)
            decoded.addAll(parser.feed(combined.copyOfRange(idx, end)))
            idx = end
        }
        assertEquals(2, decoded.size)
        assertEquals(1, decoded[0].seq)
        assertEquals(0x00, decoded[0].cmdSet)
        assertEquals(2, decoded[1].seq)
        assertEquals(0x0C, decoded[1].cmdId)
        assertTrue(parser.crcErrors > 0L)
    }

    @Test
    fun parserRejectsBadVersionShortLenAndSupportsReset() {
        val parser = DumlParser()

        // Valid CRC-8 header with version = 2 (byte[2] = 0x08) and len = 13 -> rejected.
        val badVersion = byteArrayOf(0x55, 13, 0x08, 0)
        badVersion[3] = DumlCodec.crc8(badVersion, 3).toByte()
        assertEquals(0, parser.feed(badVersion + ByteArray(9)).size)
        assertTrue(parser.crcErrors >= 1L)

        // Valid CRC-8 header with len = 10 (< MIN_FRAME_LEN 13) -> rejected.
        val errsBefore = parser.crcErrors
        val shortLen = byteArrayOf(0x55, 10, 0x04, 0)
        shortLen[3] = DumlCodec.crc8(shortLen, 3).toByte()
        assertEquals(0, parser.feed(shortLen + ByteArray(10)).size)
        assertTrue(parser.crcErrors > errsBefore)

        // Partial frame discarded by reset(), then clean frame parses normally.
        val good = DumlCodec.build(0x00, 0x01, byteArrayOf(), seq = 42)
        assertEquals(0, parser.feed(good.copyOfRange(0, 6)).size)
        parser.reset()
        val parsed = parser.feed(good)
        assertEquals(1, parsed.size)
        assertEquals(42, parsed[0].seq)
    }

    @Test
    fun parserRejectsBadCrc16AndOversizedBurstsDoNotOom() {
        val good = DumlCodec.build(0x00, 0x01, byteArrayOf(), seq = 7)
        val corrupted = good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        val parser = DumlParser(initialCapacity = 64, maxBufferSize = 256)
        assertEquals(0, parser.feed(corrupted).size)
        assertEquals(1L, parser.crcErrors)

        val giantGarbage = ByteArray(2_000) { 0xAB.toByte() }
        assertEquals(0, parser.feed(giantGarbage).size)

        val after = parser.feed(good)
        assertEquals(1, after.size)
        assertEquals(7, after[0].seq)
    }

    @Test
    fun hexRoundTripAndMalformedHexRejected() {
        val bytes = parseHex("55 15 04 A9")!!
        assertArrayEquals(byteArrayOf(0x55, 0x15, 0x04, 0xA9.toByte()), bytes)
        assertEquals("55 15 04 A9", bytes.toHex())
        assertNull(parseHex("55 ZZ"))
        assertNull(parseHex("551"))
        assertNull(parseHex(""))
    }
}
