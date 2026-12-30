package com.a0soft.gphone.om7ctl.om7.protocol

import kotlin.math.roundToInt

/**
 * DUML payload builders and coordinate-system constants for DJI OM7.
 *
 * Intentionally ships NO builder for blocked opcodes (04/08, 04/11, 04/13, 04/0D, 04/39, 04/4C).
 */
object GimbalCommands {
    const val CMD_SET_GENERAL = 0x00
    const val CMD_VERSION = 0x01

    const val CMD_SET_GIMBAL = 0x04
    const val CMD_PUSH_ATTITUDE = 0x05
    const val CMD_SPEED = 0x0C
    const val CMD_ANGLE = 0x14
    const val CMD_MODEL_ID = 0x1C
    const val CMD_MOUNT_STATE = 0x27
    const val CMD_ORIENTATION = 0x3A
    const val CMD_HANDLE_STATE = 0x57
    const val CMD_HIGH_RATE_UNKNOWN = 0x66
    const val CMD_ATTITUDE_SECONDARY = 0x71

    const val CMD_SET_BATTERY = 0x05
    const val CMD_BATTERY = 0x06

    // Explicitly blocked opcodes (referenced by GimbalSafetyGate & tests only)
    const val CMD_CALIBRATE = 0x08
    const val CMD_SUSPEND = 0x0D
    const val CMD_SAVE_PARAMS = 0x11
    const val CMD_RESET_PARAMS = 0x13
    const val CMD_LOCK = 0x39
    const val CMD_FOLLOW_MODE = 0x4C

    // Canonical camera-view sign multipliers verified by user on OM7 0x6A (2026-12-29):
    // Wire -yaw pans Right (+canonical), wire -pitch tilts Up (+canonical), wire -roll rolls CW (+canonical).
    const val SIGN_YAW = -1f
    const val SIGN_PITCH = -1f
    const val SIGN_ROLL = -1f

    // Because canonical +yaw sends wire -yaw (which increases panMotor), panMotor now matches canonical yaw (+1f).
    const val SIGN_PAN_MOTOR = 1f

    // Resting ZYX roll targets verified live on Pixel 6 Pro + OM7 0x6A (Portrait -90.2°, Landscape +179.8°).
    const val PORTRAIT_ROLL_DEG = -90.0f
    const val LANDSCAPE_ROLL_DEG = -180.0f

    const val HARD_MAX_SPEED_DPS = 120f
    const val HARD_MAX_SPEED_DECI = 1200
    const val DEFAULT_WATCHDOG_DURATION_S = 0.2f
    const val DEFAULT_WATCHDOG_BYTE: Byte = 2
    const val SPEED_FLAG_BYTE: Byte = 0x80.toByte()

    const val ANGLE_MODE_RELATIVE: Byte = 0x04
    const val ANGLE_MODE_ABSOLUTE: Byte = 0x05

    /** Empty read-only version query (00/01). */
    fun versionQuery(): ByteArray = ByteArray(0)

    /**
     * 3-axis speed control payload (04/0C).
     * Wire order: int16 yaw, int16 roll, int16 pitch (0.1 deg/s LE), flag 0x80, uint8 duration (0.1 s).
     * User speed cap is applied here before clamping to the hardware limit ±120°/s.
     */
    fun speed(
        yawDps: Float,
        rollDps: Float,
        pitchDps: Float,
        durationS: Float = DEFAULT_WATCHDOG_DURATION_S,
        maxSpeedDps: Float = HARD_MAX_SPEED_DPS,
    ): ByteArray {
        val cap = if (maxSpeedDps.isFinite()) maxSpeedDps.coerceIn(0f, HARD_MAX_SPEED_DPS) else HARD_MAX_SPEED_DPS
        val safeDurS = if (durationS.isFinite()) durationS else DEFAULT_WATCHDOG_DURATION_S
        val out = ByteArray(8)
        putInt16Le(out, 0, toDeci(yawDps * SIGN_YAW, cap))
        putInt16Le(out, 2, toDeci(rollDps * SIGN_ROLL, cap))
        putInt16Le(out, 4, toDeci(pitchDps * SIGN_PITCH, cap))
        out[6] = SPEED_FLAG_BYTE
        out[7] = (safeDurS * 10f).roundToInt().coerceIn(1, 3).toByte()
        return out
    }

    /** Zero-speed watchdog frame used by Emergency STOP (ordinary valid 04/0C frame). */
    fun zeroSpeed(): ByteArray = byteArrayOf(0, 0, 0, 0, 0, 0, SPEED_FLAG_BYTE, DEFAULT_WATCHDOG_BYTE)

    /**
     * 3-axis angle move payload (04/14). Experimental (ignored on OM7 GB98W; see Specification §8).
     * Wire order: int16 yaw, int16 roll, int16 pitch (0.1° LE), mode (0x04 rel / 0x05 abs), duration (0.1 s).
     */
    fun angle(
        yawDeg: Float,
        rollDeg: Float,
        pitchDeg: Float,
        relative: Boolean,
        durationS: Float,
    ): ByteArray {
        val out = ByteArray(8)
        putInt16Le(out, 0, toAngleDeci(yawDeg * SIGN_YAW))
        putInt16Le(out, 2, toAngleDeci(rollDeg * SIGN_ROLL))
        putInt16Le(out, 4, toAngleDeci(pitchDeg * SIGN_PITCH))
        out[6] = if (relative) ANGLE_MODE_RELATIVE else ANGLE_MODE_ABSOLUTE
        val safeDur = if (durationS.isFinite()) durationS else 0.1f
        out[7] = (safeDur * 10f).roundToInt().coerceIn(1, 255).toByte()
        return out
    }

    /** Orientation toggle payload (04/3A: 900 = Portrait, 0 = Landscape). Verified on OM7 0x6A. */
    fun orientation(portrait: Boolean): ByteArray {
        val out = ByteArray(2)
        putInt16Le(out, 0, if (portrait) 900 else 0)
        return out
    }

    private fun toDeci(dps: Float, capDps: Float): Int {
        if (!dps.isFinite()) return 0
        val clamped = dps.coerceIn(-capDps, capDps)
        return (clamped * 10f).roundToInt().coerceIn(-HARD_MAX_SPEED_DECI, HARD_MAX_SPEED_DECI)
    }

    private fun toAngleDeci(deg: Float): Int {
        if (!deg.isFinite()) return 0
        return (deg * 10f).roundToInt().coerceIn(-1800, 1800)
    }

    private fun putInt16Le(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
