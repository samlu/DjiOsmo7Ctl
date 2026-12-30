package com.a0soft.gphone.om7ctl.om7.protocol

import com.a0soft.gphone.om7ctl.om7.control.Attitude
import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.HandleState
import com.a0soft.gphone.om7ctl.om7.control.MountState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Decodes incoming DJI OM7 telemetry payloads on FFF4.
 *
 * Verification status:
 * - 04/05 (attitude quaternion & legacy bytes): verified = true
 * - 04/27 (mount orientation & standby signature): verified = true
 * - 04/57 (joystick X/Y verified = true; flag bits pending §8 unit check)
 * - 05/06 (battery): verified = true
 * - 04/1C (model ID): verified = true
 * - 04/66 (5 Hz candidate): verified = false (raw hex logged on change)
 * - 04/71 (secondary quaternion): verified = false (cross-check)
 */
class TelemetryDecoder {
    private var lastGoodYaw = 0f
    private var lastGoodRoll = 0f
    private var hasLastGood = false

    fun reset() {
        lastGoodYaw = 0f
        lastGoodRoll = 0f
        hasLastGood = false
    }

    /**
     * Decodes 04/05 attitude payload.
     * Returns null (and caller should log WARN) if quaternion bytes are present but
     * contain NaN/Infinity or have near-zero norm (< 1e-4).
     */
    fun decodeAttitude(
        payload: ByteArray,
        timestampMs: Long,
        onInvalidQuaternion: ((String) -> Unit)? = null,
    ): Attitude? {
        if (payload.size < 6) return null

        val hasQuatSlot = payload.size >= 40
        var fromQuat = false
        var quat: FloatArray? = null
        var yaw: Float
        var pitch: Float
        var roll: Float
        var gimbalLock = false

        if (hasQuatSlot) {
            val rawW = readFloat32Le(payload, 24)
            val rawX = readFloat32Le(payload, 28)
            val rawY = readFloat32Le(payload, 32)
            val rawZ = readFloat32Le(payload, 36)

            val allZero = rawW == 0f && rawX == 0f && rawY == 0f && rawZ == 0f
            if (!allZero) {
                if (!rawW.isFinite() || !rawX.isFinite() || !rawY.isFinite() || !rawZ.isFinite()) {
                    onInvalidQuaternion?.invoke("Dropped 04/05: non-finite quaternion ($rawW, $rawX, $rawY, $rawZ)")
                    return null
                }
                val normSq = rawW.toDouble() * rawW + rawX.toDouble() * rawX +
                    rawY.toDouble() * rawY + rawZ.toDouble() * rawZ
                val norm = sqrt(normSq)
                if (!norm.isFinite() || norm < QUAT_MIN_NORM) {
                    onInvalidQuaternion?.invoke("Dropped 04/05: near-zero quaternion norm=$norm")
                    return null
                }
                val inv = (1.0 / norm).toFloat()
                val normalized = floatArrayOf(rawW * inv, rawX * inv, rawY * inv, rawZ * inv)
                val euler = quaternionToZyxEulerDeg(normalized)
                quat = normalized
                fromQuat = true
                yaw = wrap180(euler[0])
                pitch = wrap180(euler[1])
                roll = wrap180(euler[2])

                if (abs(pitch) >= GIMBAL_LOCK_PITCH_THRESHOLD_DEG) {
                    gimbalLock = true
                    if (hasLastGood) {
                        yaw = lastGoodYaw
                        roll = lastGoodRoll
                    }
                } else {
                    lastGoodYaw = yaw
                    lastGoodRoll = roll
                    hasLastGood = true
                }
            } else {
                // Legacy fallback: bytes 0..5 = pitch, roll, yaw (0.1 deg LE).
                // If bytes 0..5 are also all zero on a 40+ B quaternion packet, treat as an invalid/glitch packet.
                val legacyPitch = readInt16Le(payload, 0)
                val legacyRoll = readInt16Le(payload, 2)
                val legacyYaw = readInt16Le(payload, 4)
                if (legacyPitch == 0 && legacyRoll == 0 && legacyYaw == 0) {
                    onInvalidQuaternion?.invoke("Dropped 04/05: all-zero quaternion and legacy angles")
                    return null
                }
                pitch = legacyPitch / 10f
                roll = legacyRoll / 10f
                yaw = legacyYaw / 10f
                lastGoodYaw = yaw
                lastGoodRoll = roll
                hasLastGood = true
            }
        } else {
            pitch = readInt16Le(payload, 0) / 10f
            roll = readInt16Le(payload, 2) / 10f
            yaw = readInt16Le(payload, 4) / 10f
            lastGoodYaw = yaw
            lastGoodRoll = roll
            hasLastGood = true
        }

        val modeByte = payload.getOrNull(6)?.toInt()?.and(0xFF)
        val panMotor = if (payload.size >= 10) readInt16Le(payload, 8) / 10f else null
        val limitFlags = payload.getOrNull(10)?.toInt()?.and(0xFF)
        val tiltMotor = if (payload.size >= 22) readInt16Le(payload, 20) / 10f else null

        return Attitude(
            yawDeg = yaw,
            pitchDeg = pitch,
            rollDeg = roll,
            fromQuaternion = fromQuat,
            quaternion = quat,
            modeByte = modeByte,
            panMotorDeg = panMotor,
            limitFlags = limitFlags,
            tiltMotorDeg = tiltMotor,
            gimbalLockRegion = gimbalLock,
            payloadSize = payload.size,
            timestampMs = timestampMs,
        )
    }

    companion object {
        const val QUAT_MIN_NORM = 1e-4
        const val GIMBAL_LOCK_PITCH_THRESHOLD_DEG = 89.0f

        const val MODEL_OM7 = 0x6A
        const val MODEL_OM6 = 0x47

        private val STANDBY_SIGNATURE_0427 = byteArrayOf(0x00, 0x00, 0x11, 0x00, 0x01)
        // Observed live on OM7 (0x6A, GB98W) during standby / flashing mode icon (2026-12-30).
        private val STANDBY_SIGNATURE_OM7_0427 = byteArrayOf(0x00, 0x84.toByte(), 0x00, 0x00, 0x21)

        /** ZYX Euler extraction in degrees: returns [yaw, pitch, roll]. */
        fun quaternionToZyxEulerDeg(unitQ: FloatArray): FloatArray {
            val w = unitQ[0]
            val x = unitQ[1]
            val y = unitQ[2]
            val z = unitQ[3]
            val roll = atan2(2f * (w * x + y * z), 1f - 2f * (x * x + y * y))
            val pitch = asin((2f * (w * y - z * x)).coerceIn(-1f, 1f))
            val yaw = atan2(2f * (w * z + x * y), 1f - 2f * (y * y + z * z))
            return floatArrayOf(radToDeg(yaw), radToDeg(pitch), radToDeg(roll))
        }

        /**
         * Decodes 04/27 mount state.
         * IMPORTANT: tests exact standby signatures (`00 00 11 00 01` legacy and `00 84 00 00 21`
         * observed live on OM7 `0x6A`) BEFORE checking byte[2] bit 0x10 so standby is never
         * misread as Portrait or Landscape.
         */
        fun decodeMountState(payload: ByteArray): MountState {
            if (payload.size < 3) return MountState.UNKNOWN
            if (payload.size >= 5 &&
                (matchesPrefix(payload, STANDBY_SIGNATURE_0427) ||
                    matchesPrefix(payload, STANDBY_SIGNATURE_OM7_0427))
            ) {
                return MountState.STANDBY
            }
            val b2 = payload[2].toInt() and 0xFF
            return if ((b2 and 0x10) != 0) MountState.PORTRAIT else MountState.LANDSCAPE
        }

        private fun matchesPrefix(payload: ByteArray, signature: ByteArray): Boolean {
            for (i in signature.indices) {
                if (payload[i] != signature[i]) return false
            }
            return true
        }

        /** Decodes 04/57 physical handle joystick & button flags (OM7 0x6A layout). */
        fun decodeHandleState(payload: ByteArray, timestampMs: Long): HandleState? {
            if (payload.size < 4) return null
            val joyX = readInt16Le(payload, 0)
            val joyY = readInt16Le(payload, 2)
            val b4 = payload.getOrNull(4)?.toInt()?.and(0xFF) ?: 0
            val b5 = payload.getOrNull(5)?.toInt()?.and(0xFF) ?: 0
            val b6 = payload.getOrNull(6)?.toInt()?.and(0xFF) ?: 0
            val rawFlags = if (payload.size >= 7) payload.copyOfRange(4, 7) else payload.copyOfRange(4, payload.size)

            return HandleState(
                joyX = joyX,
                joyY = joyY,
                triggerClick = (b4 and 0x10) != 0,
                triggerDoubleOrHold = (b4 and 0x60) != 0,
                zoomUpClick = (b4 and 0x80) != 0,
                switchPressed = (b5 and 0x20) != 0,
                zoomUpHold = (b5 and 0x03) == 0x03,
                zoomDownHold = (b5 and 0x18) == 0x18,
                zoomDownClick = (b5 and 0x04) != 0,
                recordPressed = (b6 and 0x08) != 0,
                rawFlags = rawFlags,
                timestampMs = timestampMs,
            )
        }

        /** Decodes 05/06 battery state. */
        fun decodeBattery(payload: ByteArray, timestampMs: Long): BatteryState? {
            if (payload.isEmpty()) return null
            val percent = (payload[0].toInt() and 0xFF).coerceIn(0, 100)
            val cellMv = if (payload.size >= 18) readUInt16Le(payload, 16) else null
            val charging = payload.size >= 40 && (payload[39].toInt() and 0xFF) == 1
            return BatteryState(
                percent = percent,
                cellMv = cellMv,
                charging = charging,
                timestampMs = timestampMs,
            )
        }

        /** Decodes 04/1C hardware model ID byte (0x6A = OM7, 0x47 = OM6). */
        fun decodeModelId(payload: ByteArray): Int? =
            payload.firstOrNull()?.toInt()?.and(0xFF)

        /** Decodes secondary attitude quaternion from 04/71 (diagnostic cross-check). */
        fun decodeSecondaryQuaternion(payload: ByteArray): FloatArray? {
            if (payload.size < 16) return null
            val w = readFloat32Le(payload, 0)
            val x = readFloat32Le(payload, 4)
            val y = readFloat32Le(payload, 8)
            val z = readFloat32Le(payload, 12)
            if (!w.isFinite() || !x.isFinite() || !y.isFinite() || !z.isFinite()) return null
            val norm = sqrt(w.toDouble() * w + x.toDouble() * x + y.toDouble() * y + z.toDouble() * z)
            if (!norm.isFinite() || norm < QUAT_MIN_NORM) return null
            val inv = (1.0 / norm).toFloat()
            return floatArrayOf(w * inv, x * inv, y * inv, z * inv)
        }

        /** Normalizes an angle in degrees into (-180, +180]. */
        fun wrap180(deg: Float): Float {
            var d = deg % 360f
            if (d > 180f) d -= 360f
            if (d <= -180f) d += 360f
            return if (d == -0f) 0f else d
        }

        /** Signed shortest-arc difference (targetDeg - currentDeg) in (-180, +180]. */
        fun shortestDelta(targetDeg: Float, currentDeg: Float): Float = wrap180(targetDeg - currentDeg)

        /** Unwraps [newDeg] relative to [prevUnwrapped] for smooth shortest-arc animation across ±180°. */
        fun unwrapAngle(prevUnwrapped: Float, newDeg: Float): Float {
            val delta = (((newDeg - prevUnwrapped) % 360f) + 540f) % 360f - 180f
            return prevUnwrapped + delta
        }

        fun readInt16Le(b: ByteArray, offset: Int): Int =
            (b[offset].toInt() and 0xFF) or (b[offset + 1].toInt() shl 8)

        fun readUInt16Le(b: ByteArray, offset: Int): Int =
            (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

        fun readFloat32Le(b: ByteArray, offset: Int): Float = java.lang.Float.intBitsToFloat(
            (b[offset].toInt() and 0xFF) or
                ((b[offset + 1].toInt() and 0xFF) shl 8) or
                ((b[offset + 2].toInt() and 0xFF) shl 16) or
                ((b[offset + 3].toInt() and 0xFF) shl 24),
        )

        private fun radToDeg(rad: Float): Float = (rad * (180.0 / PI)).toFloat()
    }
}
