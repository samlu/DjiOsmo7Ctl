package com.a0soft.gphone.om7ctl.om7.ble

import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin BLE state helpers so write coalescing, chunk safety under MTU = 23,
 * reconnect backoff, scan-throttle guard, and epoch/discovery guards are JVM unit-tested.
 */

/**
 * Single-in-flight BLE write queue operating on whole DUML frames BEFORE chunking.
 *
 * Guarantees:
 * - At most one chunk is in flight at any moment.
 * - Latest-wins coalescing replaces only *unstarted* queued frames sharing [coalesceKey],
 *   so an in-flight multi-chunk frame (e.g. 21-byte 04/0C at MTU=23) always finishes
 *   atomically before the next frame starts.
 * - Emergency STOP clears all queued non-STOP frames, preempts a stalled write after
 *   [STOP_PREEMPT_MS], dispatches frame 1 immediately, and schedules frame 2 [STOP_SECOND_FRAME_MS]
 *   later (neither coalesced).
 */
class BleWriteQueue(
    private val dispatchChunk: (ByteArray) -> Boolean,
    private val scheduleAt: (delayMs: Long, action: () -> Unit) -> Unit,
    private val nowMs: () -> Long,
) {
    private data class QueuedFrame(
        val bytes: ByteArray,
        val coalesceKey: String?,
        val exemptFromClear: Boolean = false,
    )

    private val lock = Any()
    private val pending = ArrayDeque<QueuedFrame>()

    private var activeFrame: QueuedFrame? = null
    private var activeOffset: Int = 0
    private var inFlight: Boolean = false
    private var inFlightStartedAtMs: Long = 0L
    private var inFlightSeq: Long = 0L
    private var clearEpoch: Long = 0L
    private var currentMtu: Int = DEFAULT_MTU

    @Volatile
    var txFrames: Long = 0L
        private set
    @Volatile
    var writeFailures: Long = 0L
        private set

    private data class NextChunk(
        val bytes: ByteArray,
        val seq: Long,
        val finalChunkOfFrame: Boolean,
    )

    fun setMtu(mtu: Int) {
        synchronized(lock) {
            currentMtu = mtu.coerceAtLeast(DEFAULT_MTU)
        }
    }

    fun chunkSize(): Int = synchronized(lock) { (currentMtu - ATT_HEADER_BYTES).coerceAtLeast(MIN_CHUNK_BYTES) }

    fun pendingFrameCount(): Int = synchronized(lock) { pending.size }

    fun isInFlight(): Boolean = synchronized(lock) { inFlight }

    fun clear() {
        synchronized(lock) {
            pending.clear()
            activeFrame = null
            activeOffset = 0
            inFlight = false
            inFlightSeq++
            clearEpoch++
        }
    }

    fun enqueue(frame: ByteArray, coalesceKey: String? = null) {
        val next: NextChunk?
        synchronized(lock) {
            if (coalesceKey != null) {
                val idx = pending.indexOfFirst { it.coalesceKey == coalesceKey && !it.exemptFromClear }
                if (idx >= 0) {
                    // Replace unstarted whole frame in-place (latest-wins).
                    pending[idx] = QueuedFrame(frame.copyOf(), coalesceKey)
                } else {
                    pending.addLast(QueuedFrame(frame.copyOf(), coalesceKey))
                }
            } else {
                pending.addLast(QueuedFrame(frame.copyOf(), null))
            }
            next = nextChunkLocked()
        }
        if (next != null) {
            dispatchWithWatchdog(next)
        }
    }

    fun enqueueEmergencyStop(stopFrame: ByteArray) {
        val copy = stopFrame.copyOf()
        val first: NextChunk?
        val stopEpoch: Long
        synchronized(lock) {
            // Clear all non-exempt pending frames.
            pending.clear()
            stopEpoch = clearEpoch
            val stopQueued = QueuedFrame(copy, coalesceKey = null, exemptFromClear = true)

            val stalled = inFlight && (nowMs() - inFlightStartedAtMs) >= STOP_PREEMPT_MS
            if (stalled || !inFlight) {
                // Preempt stalled write or start immediately.
                inFlight = false
                inFlightSeq++
                activeFrame = null
                activeOffset = 0
                pending.addFirst(stopQueued)
            } else {
                // Active chunk finishes quickly; place STOP right behind it.
                pending.addFirst(stopQueued)
            }

            first = nextChunkLocked()
        }
        if (first != null) {
            dispatchWithWatchdog(first)
        }

        // Schedule second STOP frame 40 ms later, exempt from coalescing, cancelled if clear() ran since.
        scheduleAt(STOP_SECOND_FRAME_MS) {
            val next: NextChunk?
            synchronized(lock) {
                if (clearEpoch != stopEpoch) return@scheduleAt
                pending.addLast(QueuedFrame(copy.copyOf(), coalesceKey = null, exemptFromClear = true))
                next = nextChunkLocked()
            }
            if (next != null) {
                dispatchWithWatchdog(next)
            }
        }
    }

    /** Called from GATT onCharacteristicWrite callback. */
    fun onWriteComplete(success: Boolean) {
        val next: NextChunk?
        synchronized(lock) {
            if (!inFlight) return
            if (!success) {
                writeFailures++
            }
            inFlight = false
            inFlightSeq++
            next = nextChunkLocked()
        }
        if (next != null) {
            dispatchWithWatchdog(next)
        }
    }

    private fun nextChunkLocked(): NextChunk? {
        if (inFlight) return null
        var frame = activeFrame
        if (frame == null) {
            frame = pending.removeFirstOrNull() ?: return null
            activeFrame = frame
            activeOffset = 0
        }
        val maxChunk = (currentMtu - ATT_HEADER_BYTES).coerceAtLeast(MIN_CHUNK_BYTES)
        val end = (activeOffset + maxChunk).coerceAtMost(frame.bytes.size)
        val chunk = frame.bytes.copyOfRange(activeOffset, end)
        activeOffset = end
        val isFinal = activeOffset >= frame.bytes.size
        if (isFinal) {
            activeFrame = null
            activeOffset = 0
        }
        inFlight = true
        inFlightStartedAtMs = nowMs()
        inFlightSeq++
        return NextChunk(chunk, inFlightSeq, isFinal)
    }

    private fun dispatchWithWatchdog(initial: NextChunk) {
        var current: NextChunk? = initial
        while (current != null) {
            val cur = current
            val started = dispatchChunk(cur.bytes)
            if (!started) {
                current = synchronized(lock) {
                    if (inFlight && inFlightSeq == cur.seq) {
                        writeFailures++
                        // Drop any remaining chunks of a broken multi-chunk frame to avoid sending a torn tail.
                        activeFrame = null
                        activeOffset = 0
                        inFlight = false
                        inFlightSeq++
                    }
                    nextChunkLocked()
                }
                continue
            }

            if (cur.finalChunkOfFrame) {
                synchronized(lock) {
                    txFrames++
                }
            }

            scheduleAt(IN_FLIGHT_WATCHDOG_MS) {
                val next: NextChunk?
                synchronized(lock) {
                    if (!inFlight || inFlightSeq != cur.seq) return@scheduleAt
                    writeFailures++
                    inFlight = false
                    inFlightSeq++
                    next = nextChunkLocked()
                }
                if (next != null) {
                    dispatchWithWatchdog(next)
                }
            }
            return
        }
    }

    companion object {
        const val DEFAULT_MTU = 23
        const val ATT_HEADER_BYTES = 3
        const val MIN_CHUNK_BYTES = 20
        const val IN_FLIGHT_WATCHDOG_MS = 250L
        const val STOP_PREEMPT_MS = 200L
        const val STOP_SECOND_FRAME_MS = 40L
    }
}

/**
 * Bounded auto-reconnect backoff policy with Android BLE scan-throttle protection.
 *
 * Schedule: 1 s -> 2 s -> 3 s -> 5 s -> 10 s -> 30 s -> 60 s (repeating up to 10 min total).
 * - Delays < 10 s use direct `connectGatt(savedMac)` without starting a BLE scan.
 * - Delays >= 10 s may run a brief scan while enforcing a strict >= 7 s cooldown between scans.
 */
class ReconnectPolicy {
    data class Decision(
        val shouldRetry: Boolean,
        val delayMs: Long,
        val useScan: Boolean,
        val attempt: Int,
        val refusingLikely: Boolean,
    )

    private var attempt = 0
    private var startedAtMs: Long? = null
    private var lastScanStartMs: Long = Long.MIN_VALUE / 2

    fun reset() {
        attempt = 0
        startedAtMs = null
    }

    fun nextAttempt(nowMs: Long): Decision {
        if (startedAtMs == null) startedAtMs = nowMs
        val elapsed = nowMs - (startedAtMs ?: nowMs)
        if (elapsed >= MAX_TOTAL_DURATION_MS) {
            return Decision(
                shouldRetry = false,
                delayMs = 0L,
                useScan = false,
                attempt = attempt,
                refusingLikely = true,
            )
        }
        val delay = BACKOFF_STEPS_MS[attempt.coerceAtMost(BACKOFF_STEPS_MS.lastIndex)]
        val currentAttempt = ++attempt
        val canScanByDelay = delay >= SCAN_BACKOFF_THRESHOLD_MS
        val scanCooldownElapsed = (nowMs + delay - lastScanStartMs) >= SCAN_COOLDOWN_MS
        val useScan = canScanByDelay && scanCooldownElapsed
        return Decision(
            shouldRetry = true,
            delayMs = delay,
            useScan = useScan,
            attempt = currentAttempt,
            refusingLikely = currentAttempt >= 2,
        )
    }

    fun canStartScanNow(nowMs: Long): Boolean = (nowMs - lastScanStartMs) >= SCAN_COOLDOWN_MS

    fun recordScanStart(nowMs: Long) {
        lastScanStartMs = nowMs
    }

    companion object {
        val BACKOFF_STEPS_MS = longArrayOf(1_000L, 2_000L, 3_000L, 5_000L, 10_000L, 30_000L, 60_000L)
        const val SCAN_BACKOFF_THRESHOLD_MS = 10_000L
        const val SCAN_COOLDOWN_MS = 7_000L
        const val MAX_TOTAL_DURATION_MS = 10L * 60L * 1_000L
    }
}

/**
 * Guards stale GATT callbacks across rapid reconnects via monotonic epochs and
 * guarantees `discoverServices()` runs at most once per connection epoch
 * (even when `onMtuChanged` fires twice or races with the 2 s MTU fallback timer).
 */
class BleSessionGuard {
    private val epochCounter = AtomicLong(0L)
    @Volatile
    private var discoveredEpoch: Long = -1L

    fun currentEpoch(): Long = epochCounter.get()

    @Synchronized
    fun nextEpoch(): Long {
        val next = epochCounter.incrementAndGet()
        discoveredEpoch = -1L
        return next
    }

    fun isCurrent(epoch: Long): Boolean = epochCounter.get() == epoch

    /** Returns true exactly once per epoch so duplicate onMtuChanged/timeout never double-discovers. */
    @Synchronized
    fun claimServiceDiscovery(epoch: Long): Boolean {
        if (!isCurrent(epoch)) return false
        if (discoveredEpoch == epoch) return false
        discoveredEpoch = epoch
        return true
    }

    companion object {
        const val MTU_TIMEOUT_MS = 2_000L
        const val CONNECT_TIMEOUT_MS = 15_000L
    }
}

/**
 * Tracks recent clean self-initiated GATT closes so Android's lingering OS-level LE ACL
 * teardown (~2–6 s) does not trigger false-positive `sharedWithOtherApp` ("DJI Mimo") warnings
 * when reconnecting shortly after our own disconnect or background pause.
 */
internal class SelfDisconnectTracker(
    private val graceMs: Long = DEFAULT_GRACE_MS,
) {
    private var lastAddress: String? = null
    private var lastElapsedMs: Long = Long.MIN_VALUE

    /**
     * Records a self-initiated GATT teardown when our session held a clean (non-shared) OS link.
     * Sessions already flagged [wasSharedWithOtherApp] clear any prior grace entry; sessions that
     * never reached `SETTING_UP`/`CONNECTED` are ignored so real third-party conflicts stay visible.
     */
    fun recordSelfDisconnect(
        address: String?,
        hadActiveOsLink: Boolean,
        wasSharedWithOtherApp: Boolean,
        nowElapsedMs: Long,
    ) {
        if (wasSharedWithOtherApp) {
            clear()
            return
        }
        if (address != null && hadActiveOsLink) {
            lastAddress = address
            lastElapsedMs = nowElapsedMs
        }
    }

    fun clear() {
        lastAddress = null
        lastElapsedMs = Long.MIN_VALUE
    }

    /**
     * Evaluates whether [rawShared] from `BluetoothManager.getConnectedDevices(GATT)` indicates
     * a third-party app (`true`) or our own lingering ACL teardown (`false`).
     */
    fun isSharedWithOtherApp(address: String, rawShared: Boolean, nowElapsedMs: Long): Boolean {
        if (!rawShared) {
            // OS confirmed no lingering ACL exists for this device; clear any stale grace window.
            if (lastAddress != null && lastAddress.equals(address, ignoreCase = true)) {
                clear()
            }
            return false
        }
        val prevAddr = lastAddress
        val prevMs = lastElapsedMs
        if (prevAddr != null &&
            prevAddr.equals(address, ignoreCase = true) &&
            prevMs != Long.MIN_VALUE
        ) {
            val elapsed = nowElapsedMs - prevMs
            if (elapsed in 0L until graceMs) {
                return false
            }
        }
        return true
    }

    companion object {
        const val DEFAULT_GRACE_MS = 10_000L
    }
}
