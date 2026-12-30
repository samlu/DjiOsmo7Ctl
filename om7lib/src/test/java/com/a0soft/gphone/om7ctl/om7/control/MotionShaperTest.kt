package com.a0soft.gphone.om7ctl.om7.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MotionShaperTest {
    @Test
    fun respectsAccelAndJerkBoundsAndSettlesSmoothlyToZero() {
        val shaper = MotionShaper()
        val dt = 0.04f
        var prevV = 0f
        var prevA = 0f

        repeat(25) {
            val v = shaper.step(40f, dt)
            val a = (v - prevV) / dt
            val j = abs(a - prevA) / dt
            assertTrue("Accel exceeded bound: $a", abs(a) <= MotionShaper.DEFAULT_MAX_ACCEL + 1f)
            assertTrue("Jerk exceeded bound: $j", j <= MotionShaper.DEFAULT_MAX_JERK + 5f)
            prevV = v
            prevA = a
        }
        assertEquals(40f, shaper.velocity, 0.5f)

        // Ramp back to zero with no overshoot.
        repeat(30) {
            val v = shaper.step(0f, dt)
            assertTrue("Overshot negative while stopping: $v", v >= 0f)
        }
        assertEquals(0f, shaper.velocity, 0.001f)
    }

    @Test
    fun deadbandSuppressesTinyInputs() {
        val shaper = MotionShaper(deadbandDps = 0.5f)
        assertEquals(0f, shaper.step(0.3f, 0.04f), 0.001f)
        assertEquals(0f, shaper.step(-0.49f, 0.04f), 0.001f)
    }

    @Test
    fun negativeRampReversalResetAndInvalidDtRespectBounds() {
        val shaper = MotionShaper()
        val dt = 0.04f
        var prevV = 0f
        var prevA = 0f

        // Ramp to +40, then reverse straight to -40, then back to 0 verifying accel & jerk every tick.
        val targets = List(20) { 40f } + List(35) { -40f } + List(35) { 0f }
        for (target in targets) {
            val v = shaper.step(target, dt)
            val a = (v - prevV) / dt
            val j = abs(a - prevA) / dt
            assertTrue("Accel exceeded bound: $a", abs(a) <= MotionShaper.DEFAULT_MAX_ACCEL + 1f)
            assertTrue("Jerk exceeded bound: $j", j <= MotionShaper.DEFAULT_MAX_JERK + 5f)
            prevV = v
            prevA = a
        }
        assertEquals(0f, shaper.velocity, 0.001f)

        // dt <= 0 or NaN returns current velocity unchanged.
        shaper.step(40f, dt)
        val before = shaper.velocity
        assertEquals(before, shaper.step(0f, 0f), 0.0001f)
        assertEquals(before, shaper.step(0f, -0.04f), 0.0001f)
        assertEquals(before, shaper.step(0f, Float.NaN), 0.0001f)

        // reset() zeroes velocity and acceleration immediately.
        shaper.reset()
        assertEquals(0f, shaper.velocity, 0.0001f)
        assertEquals(0f, shaper.acceleration, 0.0001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveMaxAccel() {
        MotionShaper(maxAccelDps2 = 0f)
    }
}
