package com.a0soft.gphone.om7ctl.om7.protocol

/**
 * DJI DUML v1 framing and CRC-8 / CRC-16 implementation.
 *
 * Frame layout:
 * 0      SOF (0x55)
 * 1..2   LE16: (length & 0x03FF) | (version << 10), version = 1
 * 3      CRC-8 over bytes [0..2] (reflected poly 0x8C, init 0x77)
 * 4      Sender (App = 0x02, Gimbal = 0x04, Handle = 0x27)
 * 5      Receiver (Gimbal = 0x04, App = 0x02)
 * 6..7   Sequence number (uint16 LE)
 * 8      Flags (0x00 = no ACK, 0x40 = ACK requested, 0x80 = reply)
 * 9      cmdSet
 * 10     cmdId
 * 11..N-3 payload
 * N-2..N-1 CRC-16 LE over bytes [0..N-3] (reflected poly 0x8408, init 0x3692)
 */
object DumlCodec {
    const val SOF: Byte = 0x55
    const val APP_ADDR = 0x02
    const val GIMBAL_ADDR = 0x04
    const val HANDLE_ADDR = 0x27

    const val FLAG_NO_ACK = 0x00
    const val FLAG_ACK_REQUEST = 0x40
    const val FLAG_REPLY = 0x80

    const val HEADER_LEN = 4
    const val MIN_FRAME_LEN = 13
    const val MAX_FRAME_LEN = 1023

    fun crc8(data: ByteArray, len: Int, start: Int = 0): Int {
        var c = 0x77
        for (i in start until start + len) {
            c = c xor (data[i].toInt() and 0xFF)
            repeat(8) {
                c = if ((c and 1) != 0) (c ushr 1) xor 0x8C else c ushr 1
            }
        }
        return c and 0xFF
    }

    fun crc16(data: ByteArray, len: Int, start: Int = 0): Int {
        var c = 0x3692
        for (i in start until start + len) {
            c = c xor (data[i].toInt() and 0xFF)
            repeat(8) {
                c = if ((c and 1) != 0) (c ushr 1) xor 0x8408 else c ushr 1
            }
        }
        return c and 0xFFFF
    }

    fun build(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        seq: Int,
        flags: Int = FLAG_NO_ACK,
        sender: Int = APP_ADDR,
        receiver: Int = GIMBAL_ADDR,
    ): ByteArray {
        val len = 11 + payload.size + 2
        require(len <= MAX_FRAME_LEN) { "DUML frame too long: $len bytes" }
        val frame = ByteArray(len)
        frame[0] = SOF
        frame[1] = (len and 0xFF).toByte()
        frame[2] = ((1 shl 2) or ((len shr 8) and 0x03)).toByte()
        frame[3] = crc8(frame, 3).toByte()
        frame[4] = sender.toByte()
        frame[5] = receiver.toByte()
        frame[6] = (seq and 0xFF).toByte()
        frame[7] = ((seq shr 8) and 0xFF).toByte()
        frame[8] = flags.toByte()
        frame[9] = cmdSet.toByte()
        frame[10] = cmdId.toByte()
        payload.copyInto(frame, 11)
        val crc = crc16(frame, len - 2)
        frame[len - 2] = (crc and 0xFF).toByte()
        frame[len - 1] = ((crc shr 8) and 0xFF).toByte()
        return frame
    }
}

/** Parsed DUML v1 frame. */
class DumlFrame(
    val sender: Int,
    val receiver: Int,
    val seq: Int,
    val flags: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val payload: ByteArray,
    val raw: ByteArray,
) {
    val isReply: Boolean get() = (flags and DumlCodec.FLAG_REPLY) != 0
    val key: Long
        get() = (sender.toLong() shl 24) or
            (receiver.toLong() shl 16) or
            (cmdSet.toLong() shl 8) or
            cmdId.toLong()

    override fun toString(): String =
        "%02X→%02X %02X/%02X fl=%02X seq=%d len=%d [%s]".format(
            sender,
            receiver,
            cmdSet,
            cmdId,
            flags,
            seq,
            payload.size,
            payload.toHex(),
        )
}

fun ByteArray.toHex(sep: String = " "): String =
    joinToString(sep) { "%02X".format(it.toInt() and 0xFF) }

fun parseHex(text: String): ByteArray? {
    val clean = text.replace("0x", "", ignoreCase = true).filter { it.isLetterOrDigit() }
    if (clean.isEmpty() || clean.length % 2 != 0) return null
    return try {
        ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    } catch (_: NumberFormatException) {
        null
    }
}
