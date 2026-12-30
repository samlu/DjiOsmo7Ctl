package com.a0soft.gphone.om7ctl.om7.protocol

/**
 * Streaming DUML v1 frame reassembler for BLE FFF4 notifications.
 * Survives split chunks, merged multi-frame packets, garbage prefixes,
 * invalid CRCs, and oversized bursts without OOM.
 */
class DumlParser(
    initialCapacity: Int = 4096,
    private val maxBufferSize: Int = 16_384,
) {
    private var buf = ByteArray(initialCapacity.coerceAtLeast(DumlCodec.MIN_FRAME_LEN))
    private var count = 0

    @Volatile
    var crcErrors: Long = 0L
        private set

    fun reset() {
        count = 0
    }

    fun feed(data: ByteArray): List<DumlFrame> {
        if (data.isEmpty()) return emptyList()
        ensureCapacity(data.size)
        if (data.size > buf.size) {
            // Single chunk larger than max buffer: keep only its trailing window to prevent OOM.
            val start = data.size - buf.size
            data.copyInto(buf, 0, start, data.size)
            count = buf.size
        } else {
            data.copyInto(buf, count)
            count += data.size
        }

        val out = ArrayList<DumlFrame>(2)
        var i = 0
        while (true) {
            while (i < count && buf[i] != DumlCodec.SOF) i++
            if (count - i < DumlCodec.HEADER_LEN) break

            val headerCrcOk = DumlCodec.crc8(buf, 3, i) == (buf[i + 3].toInt() and 0xFF)
            if (!headerCrcOk) {
                crcErrors++
                i++
                continue
            }

            val len = (buf[i + 1].toInt() and 0xFF) or ((buf[i + 2].toInt() and 0x03) shl 8)
            val version = (buf[i + 2].toInt() and 0xFC) ushr 2
            if (len < DumlCodec.MIN_FRAME_LEN || len > DumlCodec.MAX_FRAME_LEN || version != 1) {
                crcErrors++
                i++
                continue
            }
            if (count - i < len) break

            val expectedCrc = DumlCodec.crc16(buf, len - 2, i)
            val gotCrc = (buf[i + len - 2].toInt() and 0xFF) or
                ((buf[i + len - 1].toInt() and 0xFF) shl 8)
            if (expectedCrc != gotCrc) {
                crcErrors++
                i++
                continue
            }

            val raw = buf.copyOfRange(i, i + len)
            out += DumlFrame(
                sender = raw[4].toInt() and 0xFF,
                receiver = raw[5].toInt() and 0xFF,
                seq = (raw[6].toInt() and 0xFF) or ((raw[7].toInt() and 0xFF) shl 8),
                flags = raw[8].toInt() and 0xFF,
                cmdSet = raw[9].toInt() and 0xFF,
                cmdId = raw[10].toInt() and 0xFF,
                payload = raw.copyOfRange(11, len - 2),
                raw = raw,
            )
            i += len
        }

        if (i > 0) {
            buf.copyInto(buf, 0, i, count)
            count -= i
        }
        return out
    }

    private fun ensureCapacity(incoming: Int) {
        if (count + incoming <= buf.size) return
        val desired = (count + incoming).coerceAtMost(maxBufferSize)
        if (desired > buf.size) {
            val grown = ByteArray(desired)
            buf.copyInto(grown, 0, 0, count)
            buf = grown
        }
        if (count + incoming > buf.size) {
            val drop = (count + incoming) - buf.size
            if (drop >= count) {
                count = 0
            } else {
                buf.copyInto(buf, 0, drop, count)
                count -= drop
            }
        }
    }
}
