package com.a0soft.gphone.om7ctl.om7.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Om7BleStateMachineTest {
    @Test
    fun sessionGuardRejectsStaleEpochsAndDoubleDiscovery() {
        val guard = BleSessionGuard()
        val e1 = guard.nextEpoch()
        assertTrue(guard.isCurrent(e1))
        assertTrue(guard.claimServiceDiscovery(e1))
        // Duplicate onMtuChanged or 2 s fallback must NOT re-discover.
        assertFalse(guard.claimServiceDiscovery(e1))

        val e2 = guard.nextEpoch()
        assertFalse(guard.isCurrent(e1))
        assertFalse(guard.claimServiceDiscovery(e1))
        assertTrue(guard.isCurrent(e2))
        assertTrue(guard.claimServiceDiscovery(e2))
        assertFalse(guard.claimServiceDiscovery(e2))
    }

    @Test
    fun reconnectPolicyUsesDirectConnectUnder10sAndGuardsScanCooldown() {
        val policy = ReconnectPolicy()
        val d1 = policy.nextAttempt(0L)
        assertEquals(1_000L, d1.delayMs)
        assertFalse(d1.useScan)

        val d2 = policy.nextAttempt(1_000L)
        assertEquals(2_000L, d2.delayMs)
        assertFalse(d2.useScan)
        assertTrue(d2.refusingLikely)

        val d3 = policy.nextAttempt(3_000L)
        assertEquals(3_000L, d3.delayMs)
        assertFalse(d3.useScan)

        val d4 = policy.nextAttempt(6_000L)
        assertEquals(5_000L, d4.delayMs)
        assertFalse(d4.useScan)

        val d5 = policy.nextAttempt(11_000L)
        assertEquals(10_000L, d5.delayMs)
        assertTrue(d5.useScan)

        policy.recordScanStart(11_000L)
        assertFalse(policy.canStartScanNow(15_000L)) // < 7s cooldown
        assertTrue(policy.canStartScanNow(18_000L))  // >= 7s cooldown

        // Past 10 min cap stops retrying.
        val stop = policy.nextAttempt(ReconnectPolicy.MAX_TOTAL_DURATION_MS + 1L)
        assertFalse(stop.shouldRetry)
    }

    @Test
    fun writeQueueCoalescesWholeFramesSafelyUnderMtu23() {
        val dispatchedChunks = mutableListOf<ByteArray>()
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var now = 0L

        val queue = BleWriteQueue(
            dispatchChunk = { chunk -> dispatchedChunks.add(chunk.copyOf()); true },
            scheduleAt = { delay, action -> scheduled.add(delay to action) },
            nowMs = { now },
        )
        queue.setMtu(23) // 20-byte chunks

        val frameA = ByteArray(21) { 0xA0.toByte() }.also { it[20] = 0xAA.toByte() }
        val frameB = ByteArray(21) { 0xB0.toByte() }.also { it[20] = 0xBB.toByte() }
        val frameC = ByteArray(21) { 0xC0.toByte() }.also { it[20] = 0xCC.toByte() }

        queue.enqueue(frameA, BleTransport.COALESCE_SPEED)
        // frameA chunk 1 (20 bytes) is now in flight.
        assertEquals(1, dispatchedChunks.size)
        assertEquals(20, dispatchedChunks[0].size)

        // Queue B then C while A is mid-frame -> C replaces B (latest-wins), A is untouched.
        queue.enqueue(frameB, BleTransport.COALESCE_SPEED)
        queue.enqueue(frameC, BleTransport.COALESCE_SPEED)
        assertEquals(1, queue.pendingFrameCount())

        // Finish A chunk 1 -> A chunk 2 (1 byte, 0xAA) MUST be sent next (no interleaving!).
        queue.onWriteComplete(true)
        assertEquals(2, dispatchedChunks.size)
        assertEquals(1, dispatchedChunks[1].size)
        assertEquals(0xAA.toByte(), dispatchedChunks[1][0])

        // Finish A chunk 2 -> C chunk 1 (0xC0) sent next; B was dropped.
        queue.onWriteComplete(true)
        assertEquals(3, dispatchedChunks.size)
        assertEquals(0xC0.toByte(), dispatchedChunks[2][0])

        queue.onWriteComplete(true)
        assertEquals(4, dispatchedChunks.size)
        assertEquals(0xCC.toByte(), dispatchedChunks[3][0])
    }

    @Test
    fun emergencyStopPreemptsStalledWriteAndSendsSecondFrameAfter40ms() {
        val dispatched = mutableListOf<ByteArray>()
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var now = 0L

        val queue = BleWriteQueue(
            dispatchChunk = { chunk -> dispatched.add(chunk.copyOf()); true },
            scheduleAt = { delay, action -> scheduled.add(delay to action) },
            nowMs = { now },
        )
        queue.setMtu(247)

        val normal = byteArrayOf(1, 2, 3)
        val stop = byteArrayOf(0x55, 0x15, 0x04)

        queue.enqueue(normal, BleTransport.COALESCE_SPEED)
        queue.enqueue(byteArrayOf(9, 9, 9), BleTransport.COALESCE_SPEED)
        assertEquals(1, dispatched.size)

        // Advance past 200 ms stall threshold.
        now = 210L
        queue.enqueueEmergencyStop(stop)

        // Frame 1 dispatched immediately, queued normal frame cleared.
        assertEquals(2, dispatched.size)
        assertEquals(0x55.toByte(), dispatched[1][0])
        assertEquals(0, queue.pendingFrameCount())

        // Simulate frame 1 ack and fire the 40 ms scheduled second STOP frame.
        queue.onWriteComplete(true)
        val secondStopTask = scheduled.first { it.first == BleWriteQueue.STOP_SECOND_FRAME_MS }
        secondStopTask.second.invoke()

        assertEquals(3, dispatched.size)
        assertEquals(0x55.toByte(), dispatched[2][0])
    }

    @Test
    fun clearCancelsScheduledSecondStopFrame() {
        val dispatched = mutableListOf<ByteArray>()
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val queue = BleWriteQueue(
            dispatchChunk = { chunk -> dispatched.add(chunk.copyOf()); true },
            scheduleAt = { delay, action -> scheduled.add(delay to action) },
            nowMs = { 0L },
        )
        queue.setMtu(247)
        queue.enqueueEmergencyStop(byteArrayOf(0x55, 0x15, 0x04))
        assertEquals(1, dispatched.size)

        // Disconnect clears queue before 40 ms callback fires -> stale 2nd STOP must be skipped.
        queue.clear()
        scheduled.filter { it.first == BleWriteQueue.STOP_SECOND_FRAME_MS }.forEach { it.second.invoke() }
        assertEquals(1, dispatched.size)
        assertEquals(0L, queue.writeFailures)
    }

    @Test
    fun watchdogTimeoutFailedDispatchAndNonCoalescedFifoHandledCleanly() {
        val dispatched = mutableListOf<ByteArray>()
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var failNext = false
        val queue = BleWriteQueue(
            dispatchChunk = { chunk ->
                if (failNext) {
                    failNext = false
                    false
                } else {
                    dispatched.add(chunk.copyOf())
                    true
                }
            },
            scheduleAt = { delay, action -> scheduled.add(delay to action) },
            nowMs = { 0L },
        )
        queue.setMtu(23) // 20-byte chunks

        // Non-coalesced FIFO frames stay ordered.
        queue.enqueue(byteArrayOf(1, 2), coalesceKey = null)
        queue.enqueue(byteArrayOf(3, 4), coalesceKey = null)
        assertEquals(1, dispatched.size)
        assertEquals(1.toByte(), dispatched[0][0])

        // Simulate 250 ms in-flight watchdog timeout -> increments writeFailures and advances.
        scheduled.last { it.first == BleWriteQueue.IN_FLIGHT_WATCHDOG_MS }.second.invoke()
        assertEquals(1L, queue.writeFailures)
        assertEquals(2, dispatched.size)
        assertEquals(3.toByte(), dispatched[1][0])

        // onWriteComplete(false) increments writeFailures and releases inFlight.
        queue.onWriteComplete(false)
        assertEquals(2L, queue.writeFailures)
        assertFalse(queue.isInFlight())

        // Failed first chunk of a 21-byte frame drops its 1-byte tail (no torn frame) and moves to next frame.
        val txBefore = queue.txFrames
        failNext = true
        val bigFrame = ByteArray(21) { 0xE0.toByte() }.also { it[20] = 0xEE.toByte() }
        val nextFrame = byteArrayOf(0x77, 0x88.toByte())
        queue.enqueue(bigFrame, coalesceKey = null)
        // bigFrame failed chunk 1 -> dropped tail, writeFailures++, txFrames unchanged
        assertEquals(3L, queue.writeFailures)
        assertEquals(txBefore, queue.txFrames)
        assertFalse(queue.isInFlight())

        queue.enqueue(nextFrame, coalesceKey = null)
        assertEquals(3, dispatched.size)
        assertEquals(0x77.toByte(), dispatched[2][0])
        assertEquals(txBefore + 1, queue.txFrames)
    }

    @Test
    fun reconnectPolicyCovers30s60sStepsResetAndCooldownBlockedScan() {
        val policy = ReconnectPolicy()
        var now = 0L
        val delays = mutableListOf<Long>()
        repeat(7) {
            val d = policy.nextAttempt(now)
            assertTrue(d.shouldRetry)
            delays.add(d.delayMs)
            now += d.delayMs
        }
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 5_000L, 10_000L, 30_000L, 60_000L), delays)

        // Reset restarts backoff at 1 s.
        policy.reset()
        val afterReset = policy.nextAttempt(now)
        assertEquals(1_000L, afterReset.delayMs)
        assertEquals(1, afterReset.attempt)

        // Advance to 10 s step while scan cooldown was just recorded in the future window.
        policy.reset()
        repeat(4) { policy.nextAttempt(0L) }
        policy.recordScanStart(10_000L) // nextAttempt at 0 + delay 10_000 => delta 0 < 7_000 cooldown
        val blocked = policy.nextAttempt(0L)
        assertEquals(10_000L, blocked.delayMs)
        assertFalse("Cooldown should suppress scan even at >= 10s delay", blocked.useScan)
    }

    @Test
    fun selfDisconnectTrackerSuppressesLingeringAclWithoutMaskingRealThirdParty() {
        val addr = "AA:BB:CC:11:22:33"
        val tracker = SelfDisconnectTracker(graceMs = 10_000L)

        // 1. Cold connect with rawShared=true (and now=0L sentinel safety) -> real third-party detected.
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 0L))

        // 2. Clean self-disconnect from active OS link -> reconnect after 2.5 s suppresses false positive.
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = true, wasSharedWithOtherApp = false, nowElapsedMs = 5_000L)
        assertFalse(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 7_500L))
        // Case-insensitive address match works too.
        assertFalse(tracker.isSharedWithOtherApp(addr.lowercase(), rawShared = true, nowElapsedMs = 14_999L))

        // 3. Different device address within grace window -> NOT suppressed.
        assertTrue(tracker.isSharedWithOtherApp("11:22:33:44:55:66", rawShared = true, nowElapsedMs = 7_500L))

        // 4. Grace window expired (>= 10 s) -> reported as shared again.
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 15_000L))

        // 5. Prior session already flagged sharedWithOtherApp=true clears grace and does not suppress.
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = true, wasSharedWithOtherApp = false, nowElapsedMs = 20_000L)
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = true, wasSharedWithOtherApp = true, nowElapsedMs = 21_000L)
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 22_000L))

        // 6. Disconnect while never connected on OS level (hadActiveOsLink=false, e.g. CONNECTING timeout) does not suppress.
        tracker.clear()
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = false, wasSharedWithOtherApp = false, nowElapsedMs = 30_000L)
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 32_000L))

        // 7. Once OS confirms rawShared=false, stale grace is cleared so a subsequent third-party grab is detected.
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = true, wasSharedWithOtherApp = false, nowElapsedMs = 40_000L)
        assertFalse(tracker.isSharedWithOtherApp(addr, rawShared = false, nowElapsedMs = 41_000L))
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 42_000L))

        // 8. Forget (clear) clears self-disconnect grace immediately.
        tracker.recordSelfDisconnect(addr, hadActiveOsLink = true, wasSharedWithOtherApp = false, nowElapsedMs = 50_000L)
        tracker.clear()
        assertTrue(tracker.isSharedWithOtherApp(addr, rawShared = true, nowElapsedMs = 52_000L))
    }
}
