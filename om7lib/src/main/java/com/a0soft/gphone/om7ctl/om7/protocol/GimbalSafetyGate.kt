package com.a0soft.gphone.om7ctl.om7.protocol

import com.a0soft.gphone.om7ctl.om7.control.SafetyCapabilities
import kotlin.math.abs

/**
 * Strict, non-bypassable allow-list guarding every outgoing DUML frame.
 *
 * Emergency STOP is an ordinary valid 04/0C frame (zero speed, duration byte 2)
 * and passes through [check] with no bypass path.
 */
class GimbalSafetyGate(
    val versionVerified: Boolean = true,
    val speedYawPitchVerified: Boolean = true,
    @Volatile var rollVerified: Boolean = true,
    @Volatile var angleMoveVerified: Boolean = false,
    @Volatile var orientationVerified: Boolean = true,
    @Volatile var experimentalEnabled: Boolean = false,
) {
    data class Decision(
        val allowed: Boolean,
        val reason: String,
    )

    fun capabilities(): SafetyCapabilities = SafetyCapabilities(
        rollVerified = rollVerified,
        angleMoveVerified = angleMoveVerified,
        orientationVerified = orientationVerified,
        experimentalEnabled = experimentalEnabled,
    )

    fun check(cmdSet: Int, cmdId: Int, payload: ByteArray): Decision {
        // General command set: only empty 00/01 version query allowed.
        if (cmdSet == GimbalCommands.CMD_SET_GENERAL) {
            return if (cmdId == GimbalCommands.CMD_VERSION) {
                if (!versionVerified && !experimentalEnabled) {
                    deny("00/01 is not verified and Experimental mode is OFF")
                } else if (payload.isNotEmpty()) {
                    deny("Blocked: 00/01 version query must have empty payload (got ${payload.size} B)")
                } else {
                    ALLOW
                }
            } else {
                deny("Blocked: general command 00/%02X is not allow-listed".format(cmdId))
            }
        }

        // Everything outside cmdSet 0x04 is unconditionally rejected.
        if (cmdSet != GimbalCommands.CMD_SET_GIMBAL) {
            return deny("Blocked: command set 0x%02X is not allow-listed".format(cmdSet))
        }

        return when (cmdId) {
            GimbalCommands.CMD_CALIBRATE,
            GimbalCommands.CMD_SAVE_PARAMS,
            GimbalCommands.CMD_RESET_PARAMS,
            GimbalCommands.CMD_SUSPEND,
            GimbalCommands.CMD_LOCK,
            GimbalCommands.CMD_FOLLOW_MODE,
            -> deny("Blocked: dangerous command 04/%02X is unconditionally forbidden".format(cmdId))

            GimbalCommands.CMD_SPEED -> checkSpeed(payload)
            GimbalCommands.CMD_ANGLE -> checkAngle(payload)
            GimbalCommands.CMD_ORIENTATION -> checkOrientation(payload)

            else -> deny("Blocked: unknown gimbal command 04/%02X".format(cmdId))
        }
    }

    private fun checkSpeed(payload: ByteArray): Decision {
        if (!speedYawPitchVerified && !experimentalEnabled) {
            return deny("04/0C is not verified and Experimental mode is OFF")
        }
        if (payload.size != 8) {
            return deny("Blocked: 04/0C payload must be 8 bytes (got ${payload.size})")
        }
        if (payload[6] != GimbalCommands.SPEED_FLAG_BYTE) {
            return deny("Blocked: 04/0C flag byte must be 0x80 (got 0x%02X)".format(payload[6].toInt() and 0xFF))
        }
        val duration = payload[7].toInt() and 0xFF
        if (duration !in 1..3) {
            return deny("Blocked: 04/0C watchdog duration byte must be in 1..3 (got $duration)")
        }
        val yaw = readInt16Le(payload, 0)
        val roll = readInt16Le(payload, 2)
        val pitch = readInt16Le(payload, 4)

        if (abs(yaw) > GimbalCommands.HARD_MAX_SPEED_DECI ||
            abs(roll) > GimbalCommands.HARD_MAX_SPEED_DECI ||
            abs(pitch) > GimbalCommands.HARD_MAX_SPEED_DECI
        ) {
            return deny("Blocked: 04/0C axis speed exceeds hard limit ±1200 (y=$yaw r=$roll p=$pitch)")
        }
        if (roll != 0 && !rollVerified && !experimentalEnabled) {
            return deny("Blocked: non-zero roll in 04/0C requires verified flag or Experimental mode")
        }
        return ALLOW
    }

    private fun checkAngle(payload: ByteArray): Decision {
        if (!angleMoveVerified && !experimentalEnabled) {
            return deny("Blocked: 04/14 angle move requires verified flag or Experimental mode")
        }
        if (payload.size != 8) {
            return deny("Blocked: 04/14 payload must be 8 bytes (got ${payload.size})")
        }
        val mode = payload[6]
        if (mode != GimbalCommands.ANGLE_MODE_RELATIVE && mode != GimbalCommands.ANGLE_MODE_ABSOLUTE) {
            return deny("Blocked: 04/14 mode byte must be 0x04 or 0x05 (got 0x%02X)".format(mode.toInt() and 0xFF))
        }
        val yaw = readInt16Le(payload, 0)
        val roll = readInt16Le(payload, 2)
        val pitch = readInt16Le(payload, 4)
        if (abs(yaw) > 1800 || abs(roll) > 1800 || abs(pitch) > 1800) {
            return deny("Blocked: 04/14 angle exceeds ±1800 (y=$yaw r=$roll p=$pitch)")
        }
        val duration = payload[7].toInt() and 0xFF
        if (duration !in 1..255) {
            return deny("Blocked: 04/14 duration byte must be in 1..255 (got $duration)")
        }
        return ALLOW
    }

    private fun checkOrientation(payload: ByteArray): Decision {
        if (!orientationVerified && !experimentalEnabled) {
            return deny("Blocked: 04/3A orientation requires verified flag or Experimental mode")
        }
        if (payload.size != 2) {
            return deny("Blocked: 04/3A payload must be 2 bytes (got ${payload.size})")
        }
        val angle = readInt16Le(payload, 0)
        if (angle != 0 && angle != 900) {
            return deny("Blocked: 04/3A angle must be 0 or 900 (got $angle)")
        }
        return ALLOW
    }

    private fun readInt16Le(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) or (b[offset + 1].toInt() shl 8))

    private fun deny(reason: String) = Decision(allowed = false, reason = reason)

    companion object {
        private val ALLOW = Decision(allowed = true, reason = "")
    }
}
