package com.a0soft.gphone.om7ctl.om7.control

import kotlin.math.abs
import kotlin.math.sign

/**
 * Acceleration- and jerk-limited velocity shaper for smooth, non-overshooting gimbal motion.
 *
 * Shared by manual buttons, virtual joystick, and closed-loop Re-center using the single
 * named constants [DEFAULT_MAX_ACCEL] (240 °/s²) and [DEFAULT_MAX_JERK] (1200 °/s³).
 */
class MotionShaper(
    val maxAccelDps2: Float = DEFAULT_MAX_ACCEL,
    val maxJerkDps3: Float = DEFAULT_MAX_JERK,
    val deadbandDps: Float = DEFAULT_DEADBAND,
) {
    init {
        require(maxAccelDps2.isFinite() && maxAccelDps2 > 0f) { "maxAccelDps2 must be finite and > 0" }
        require(maxJerkDps3.isFinite() && maxJerkDps3 > 0f) { "maxJerkDps3 must be finite and > 0" }
        require(deadbandDps.isFinite() && deadbandDps >= 0f) { "deadbandDps must be finite and >= 0" }
    }
    private var currentVelocity: Float = 0f
    private var currentAccel: Float = 0f

    val velocity: Float get() = currentVelocity
    val acceleration: Float get() = currentAccel

    fun reset() {
        currentVelocity = 0f
        currentAccel = 0f
    }

    /**
     * Advances the shaper by [dtSeconds] toward [targetDps].
     * Applies deadband suppression and snaps cleanly to 0 when stopping so velocity never oscillates.
     */
    fun step(targetDps: Float, dtSeconds: Float): Float {
        if (dtSeconds <= 0f || !dtSeconds.isFinite()) return currentVelocity
        val cleanTarget = if (!targetDps.isFinite() || abs(targetDps) < deadbandDps) 0f else targetDps

        val da = maxJerkDps3 * dtSeconds
        val error = cleanTarget - currentVelocity
        if (cleanTarget == 0f && abs(currentVelocity) < deadbandDps && abs(currentAccel) <= da) {
            currentVelocity = 0f
            currentAccel = 0f
            return 0f
        }

        val absErr = abs(error)
        val desiredAccel = if (absErr <= 1e-5f) {
            0f
        } else {
            // Exact integer number of subsequent ramp-down ticks n >= 0 for discrete sum:
            // stopDeltaV(a) = dt * (n + 1) * (a - 0.5 * n * da) == absErr
            val unit = da * dtSeconds
            val n = kotlin.math.floor((-1.0 + kotlin.math.sqrt(1.0 + 8.0 * absErr / unit)) * 0.5)
                .toInt()
                .coerceAtLeast(0)
            val aSafe = (absErr / ((n + 1) * dtSeconds)) + 0.5f * n * da
            sign(error) * aSafe.coerceIn(0f, maxAccelDps2)
        }

        currentAccel += (desiredAccel - currentAccel).coerceIn(-da, da)
        currentAccel = currentAccel.coerceIn(-maxAccelDps2, maxAccelDps2)
        currentVelocity += currentAccel * dtSeconds

        // Clean zero snap only when both velocity and accel are already negligible (never violates jerk bound).
        if (cleanTarget == 0f && abs(currentVelocity) < 1e-3f && abs(currentAccel) <= da) {
            currentVelocity = 0f
            currentAccel = 0f
        }
        return currentVelocity
    }

    companion object {
        const val DEFAULT_MAX_ACCEL = 240f
        const val DEFAULT_MAX_JERK = 1200f
        const val DEFAULT_DEADBAND = 0.5f
    }
}
