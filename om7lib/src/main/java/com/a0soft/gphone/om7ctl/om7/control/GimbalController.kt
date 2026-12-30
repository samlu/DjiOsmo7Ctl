package com.a0soft.gphone.om7ctl.om7.control

import com.a0soft.gphone.om7ctl.om7.Om7Logger
import com.a0soft.gphone.om7ctl.om7.ble.BleTransport
import com.a0soft.gphone.om7ctl.om7.protocol.DumlCodec
import com.a0soft.gphone.om7ctl.om7.protocol.DumlFrame
import com.a0soft.gphone.om7ctl.om7.protocol.DumlParser
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalCommands
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalSafetyGate
import com.a0soft.gphone.om7ctl.om7.protocol.TelemetryDecoder
import com.a0soft.gphone.om7ctl.om7.protocol.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Core UI-independent OM7 controller:
 * - Parses FFF4 DUML telemetry (raw, unconflated 04/57 for immediate cancel/suppression).
 * - Runs a 25 Hz (40 ms) per-axis priority arbiter with MotionShaper smoothing.
 * - Routes every single outgoing frame through [GimbalSafetyGate] with NO bypass path.
 * - Implements button hold + 250 ms minimum nudge (cancellable immediately),
 *   3-axis virtual joystick, closed-loop per-axis Re-center, 04/3A orientation toggle
 *   with fallback, physical stick suppression with 300 ms release / 500 ms staleness
 *   timeout, and Emergency STOP (2 frames, 40 ms apart, neither coalesced).
 */
class GimbalController(
    private val transport: BleTransport,
    val safetyGate: GimbalSafetyGate = GimbalSafetyGate(),
    private val logger: Om7Logger = Om7Logger.NO_OP,
    private val tickDispatcher: CoroutineDispatcher,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val scope = CoroutineScope(SupervisorJob() + tickDispatcher)
    private val parser = DumlParser()
    private val telemetryDecoder = TelemetryDecoder()

    private val seqCounter = AtomicInteger(0)
    private val ackWaiters = ConcurrentHashMap<Int, CompletableDeferred<DumlFrame>>()
    private val seenMessageKeys = ConcurrentHashMap.newKeySet<Long>()
    private val rxFrameCount = AtomicLong(0L)
    private val attitudeTimestamps = ArrayDeque<Long>()

    private val yawShaper = MotionShaper()
    private val pitchShaper = MotionShaper()
    private val rollShaper = MotionShaper()

    // Serializes MotionShaper stepping + 04/0C enqueue against STOP / background / disconnect / asleep resets.
    private val tickLock = Any()

    // Active speed contributions by sourceId
    private val sourcesLock = Any()
    private val speedSources = LinkedHashMap<String, SpeedContribution>()

    // Button hold / minimum-nudge tracking per axis
    private data class ActiveButton(
        val direction: Int, // -1 or +1
        val pressedAtMs: Long,
        var released: Boolean = false,
        var releaseAtMs: Long = 0L,
    )
    private val activeButtons = EnumMap<GimbalAxis, ActiveButton>(GimbalAxis::class.java)

    // Physical stick suppression state
    @Volatile private var lastPhysicalStickPacketMs: Long = 0L
    @Volatile private var lastPhysicalStickDeflectedMs: Long = 0L
    @Volatile private var stickSessionStartMs: Long = 0L
    @Volatile private var stickPeakX: Float = 0f
    @Volatile private var stickPeakY: Float = 0f
    @Volatile private var stickActiveForLog: Boolean = false
    @Volatile private var lastHandleFlagsHex: String = ""

    // Last unknown 04/66 & 04/27 raw bytes for change detection
    @Volatile private var last0466Hex: String = ""
    @Volatile private var last0427Hex: String = ""
    @Volatile private var lastBatteryPercent: Int = -1
    @Volatile private var lastAsleepState: Boolean? = null
    @Volatile private var lastBatteryLogAtMs: Long = 0L
    @Volatile private var lastMotionSentNonZero: Boolean = false
    @Volatile private var activeMotionStartMs: Long = 0L
    @Volatile private var activeMotionFrameCount: Int = 0
    @Volatile private var activeMotionPeakYaw: Float = 0f
    @Volatile private var activeMotionPeakPitch: Float = 0f
    @Volatile private var activeMotionPeakRoll: Float = 0f
    @Volatile private var activeMotionStartAttitude: Attitude? = null

    // Runtime settings
    @Volatile private var maxSpeedDps: Float = SpeedPreset.MEDIUM.dps
    @Volatile private var invertYaw: Boolean = false
    @Volatile private var invertPitch: Boolean = false
    @Volatile private var invertRoll: Boolean = false

    // Autonomous job guarded by operationLock + monotonic token so stale finally blocks never clear newer ops.
    private val operationLock = Any()
    private var operationJob: Job? = null
    private var operationToken: Long = 0L
    private var tickJob: Job? = null
    private var collectBytesJob: Job? = null
    private var collectConnJob: Job? = null

    // Public StateFlows
    val connectionInfo: StateFlow<ConnectionInfo> = transport.connectionInfo
    val scannedDevices: StateFlow<List<ScannedDevice>> = transport.scannedDevices

    private val _attitude = MutableStateFlow<Attitude?>(null)
    val attitude: StateFlow<Attitude?> = _attitude.asStateFlow()

    private val _mountState = MutableStateFlow(MountState.UNKNOWN)
    val mountState: StateFlow<MountState> = _mountState.asStateFlow()

    private val _handleState = MutableStateFlow(HandleState())
    val handleState: StateFlow<HandleState> = _handleState.asStateFlow()

    private val _handleEvents = MutableSharedFlow<HandleEvent>(extraBufferCapacity = 16)
    val handleEvents: SharedFlow<HandleEvent> = _handleEvents.asSharedFlow()

    private val _battery = MutableStateFlow<BatteryState?>(null)
    val battery: StateFlow<BatteryState?> = _battery.asStateFlow()

    private val _modelId = MutableStateFlow<Int?>(null)
    val modelId: StateFlow<Int?> = _modelId.asStateFlow()

    private val _hardwareVersion = MutableStateFlow<String?>(null)
    val hardwareVersion: StateFlow<String?> = _hardwareVersion.asStateFlow()

    private val _telemetryRateHz = MutableStateFlow(0f)
    val telemetryRateHz: StateFlow<Float> = _telemetryRateHz.asStateFlow()

    private val _isGimbalAsleep = MutableStateFlow(false)
    val isGimbalAsleep: StateFlow<Boolean> = _isGimbalAsleep.asStateFlow()

    private val _isPhysicalStickActive = MutableStateFlow(false)
    val isPhysicalStickActive: StateFlow<Boolean> = _isPhysicalStickActive.asStateFlow()

    private val _commandedSpeed = MutableStateFlow(AxisSpeed.ZERO)
    val commandedSpeed: StateFlow<AxisSpeed> = _commandedSpeed.asStateFlow()

    private val _operationState = MutableStateFlow<OperationState>(OperationState.Idle)
    val operationState: StateFlow<OperationState> = _operationState.asStateFlow()

    private val _experimentalEnabled = MutableStateFlow(safetyGate.experimentalEnabled)
    val experimentalEnabled: StateFlow<Boolean> = _experimentalEnabled.asStateFlow()

    private val _safetyCapabilities = MutableStateFlow(safetyGate.capabilities())
    val safetyCapabilities: StateFlow<SafetyCapabilities> = _safetyCapabilities.asStateFlow()

    private val _lastNotice = MutableStateFlow<GimbalNotice?>(null)
    val lastNotice: StateFlow<GimbalNotice?> = _lastNotice.asStateFlow()

    init {
        startLoops()
    }

    private fun startLoops() {
        collectBytesJob = scope.launch {
            transport.incomingBytes.collect { bytes -> handleIncomingBytes(bytes) }
        }
        collectConnJob = scope.launch {
            var prevConnected = false
            transport.connectionInfo.collect { info ->
                if (prevConnected && !info.isConnected) {
                    logger.w(Om7Logger.SUB_CONTROL, "Link lost — cancelling manual motion and autonomous jobs")
                    onLinkLostInternal()
                } else if (!prevConnected && info.isConnected && _operationState.value == OperationState.Stopped) {
                    // Clear stale Stopped pill left over from a prior quit/disconnect STOP.
                    _operationState.value = OperationState.Idle
                }
                prevConnected = info.isConnected
            }
        }
        tickJob = scope.launch {
            while (isActive) {
                runControlTick()
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    // ------------------------------------------------------------------ configuration

    fun setMaxSpeedDps(dps: Float) {
        if (!dps.isFinite()) {
            logger.w(Om7Logger.SUB_CONTROL, "Ignored non-finite max speed: $dps")
            return
        }
        maxSpeedDps = dps.coerceIn(MIN_SPEED_DPS, GimbalCommands.HARD_MAX_SPEED_DPS)
        logger.i(Om7Logger.SUB_CONTROL, "Max speed set to ${maxSpeedDps}°/s")
    }

    fun getMaxSpeedDps(): Float = maxSpeedDps

    fun setAxisInvert(yaw: Boolean, pitch: Boolean, roll: Boolean) {
        invertYaw = yaw
        invertPitch = pitch
        invertRoll = roll
        logger.i(Om7Logger.SUB_CONTROL, "Axis invert updated: yaw=$yaw pitch=$pitch roll=$roll")
    }

    fun setExperimentalCommandsEnabled(enabled: Boolean) {
        safetyGate.experimentalEnabled = enabled
        _experimentalEnabled.value = enabled
        _safetyCapabilities.value = safetyGate.capabilities()
        if (enabled) {
            logger.w(Om7Logger.SUB_CONTROL, "Experimental commands ENABLED by user (resets OFF on launch)")
        } else {
            logger.i(Om7Logger.SUB_CONTROL, "Experimental commands disabled")
        }
    }

    fun clearNotice() {
        _lastNotice.value = null
    }

    fun diagnosticsSnapshot(): LinkDiagnostics = LinkDiagnostics(
        connectionInfo = transport.connectionInfo.value,
        rxFrames = rxFrameCount.get(),
        txFrames = transport.txFrameCount,
        crcErrors = parser.crcErrors,
        writeFailures = transport.writeFailureCount,
        hardwareVersion = _hardwareVersion.value,
        modelId = _modelId.value,
        battery = _battery.value,
        attitude = _attitude.value,
        mountState = _mountState.value,
        telemetryRateHz = _telemetryRateHz.value,
    )

    // ------------------------------------------------------------------ safety-gated frame send

    private fun nextSeq(): Int = seqCounter.incrementAndGet() and 0xFFFF

    private fun sendChecked(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        flags: Int = DumlCodec.FLAG_NO_ACK,
        coalesceKey: String? = null,
    ): Int? {
        val decision = safetyGate.check(cmdSet, cmdId, payload)
        if (!decision.allowed) {
            logger.w(Om7Logger.SUB_DUML, String.format(Locale.US, "SafetyGate rejected %02X/%02X: %s", cmdSet, cmdId, decision.reason))
            return null
        }
        val seq = nextSeq()
        val frame = DumlCodec.build(cmdSet, cmdId, payload, seq = seq, flags = flags)
        val ok = transport.enqueueFrame(frame, coalesceKey = coalesceKey)
        return if (ok) seq else null
    }

    private suspend fun sendWithAck(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        timeoutMs: Long = ACK_TIMEOUT_MS,
    ): Pair<Boolean, DumlFrame?> {
        val decision = safetyGate.check(cmdSet, cmdId, payload)
        if (!decision.allowed) {
            logger.w(Om7Logger.SUB_DUML, String.format(Locale.US, "SafetyGate rejected ACK %02X/%02X: %s", cmdSet, cmdId, decision.reason))
            return false to null
        }
        val seq = nextSeq()
        val waiter = CompletableDeferred<DumlFrame>()
        ackWaiters[seq] = waiter
        val frame = DumlCodec.build(cmdSet, cmdId, payload, seq = seq, flags = DumlCodec.FLAG_ACK_REQUEST)
        val queued = transport.enqueueFrame(frame, coalesceKey = null)
        if (!queued) {
            ackWaiters.remove(seq)
            return false to null
        }
        val reply = withTimeoutOrNull(timeoutMs) { waiter.await() }
        ackWaiters.remove(seq)
        if (reply == null) {
            logger.w(Om7Logger.SUB_DUML, String.format(Locale.US, "No ACK for %02X/%02X seq=%d after %dms", cmdSet, cmdId, seq, timeoutMs))
        }
        return true to reply
    }

    // ------------------------------------------------------------------ diagnostics / bring-up

    suspend fun pingVersion(): PingResult {
        val start = nowMs()
        val (sent, reply) = sendWithAck(
            cmdSet = GimbalCommands.CMD_SET_GENERAL,
            cmdId = GimbalCommands.CMD_VERSION,
            payload = GimbalCommands.versionQuery(),
        )
        val rtt = (nowMs() - start).coerceAtLeast(0L)
        if (!sent || reply == null) {
            return PingResult(ok = false, version = null, rttMs = rtt, error = "no-ACK")
        }
        val ascii = reply.payload
            .dropWhile { it == 0.toByte() }
            .filter { it in 32..126 }
            .toByteArray()
            .toString(Charsets.US_ASCII)
            .trim()
            .ifEmpty { reply.payload.toHex() }
        _hardwareVersion.value = ascii
        logger.i(Om7Logger.SUB_DUML, "00/01 version reply: '$ascii' (${rtt}ms) [${reply.payload.toHex()}]")
        return PingResult(ok = true, version = ascii, rttMs = rtt, rawHex = reply.payload.toHex())
    }

    suspend fun probeRoll(dps: Float, durationMs: Long): ProbeResult {
        val safeDps = if (dps.isFinite()) dps.coerceIn(-10f, 10f) else 0f
        val safeDuration = durationMs.coerceIn(100L, 600L)
        if (!canAcceptMotion()) {
            return ProbeResult("Roll ${safeDps}°/s ${safeDuration}ms", sent = false, acked = false, detail = "Gimbal not connected or asleep")
        }
        val before = _attitude.value
        val payload = GimbalCommands.speed(
            yawDps = 0f,
            rollDps = safeDps,
            pitchDps = 0f,
            durationS = GimbalCommands.DEFAULT_WATCHDOG_DURATION_S,
            maxSpeedDps = 10f,
        )
        val decision = safetyGate.check(GimbalCommands.CMD_SET_GIMBAL, GimbalCommands.CMD_SPEED, payload)
        if (!decision.allowed) {
            return ProbeResult("Roll ${safeDps}°/s ${safeDuration}ms", sent = false, acked = false, detail = decision.reason)
        }
        var sentAny = false
        try {
            val start = nowMs()
            while (nowMs() - start < safeDuration) {
                val seq = sendChecked(
                    GimbalCommands.CMD_SET_GIMBAL,
                    GimbalCommands.CMD_SPEED,
                    payload,
                    coalesceKey = BleTransport.COALESCE_SPEED,
                )
                if (seq != null) sentAny = true
                delay(TICK_INTERVAL_MS)
            }
        } finally {
            sendChecked(
                GimbalCommands.CMD_SET_GIMBAL,
                GimbalCommands.CMD_SPEED,
                GimbalCommands.zeroSpeed(),
                coalesceKey = BleTransport.COALESCE_SPEED,
            )
        }
        if (!sentAny) {
            return ProbeResult("Roll ${safeDps}°/s ${safeDuration}ms", sent = false, acked = false, detail = "Transport rejected frame")
        }
        delay(1_100L)
        val after = _attitude.value
        val delta = if (before != null && after != null) {
            TelemetryDecoder.shortestDelta(after.rollDeg, before.rollDeg)
        } else null
        val detail = "roll before=${before?.rollDeg} after=${after?.rollDeg} delta=${delta ?: "n/a"}"
        logger.i(Om7Logger.SUB_CONTROL, "Probe roll done: $detail")
        return ProbeResult("Roll ${safeDps}°/s ${safeDuration}ms", sent = true, acked = false, detail = detail)
    }

    suspend fun probeOrientation(portrait: Boolean): ProbeResult {
        val beforeMount = _mountState.value
        val beforeRoll = _attitude.value?.rollDeg
        val payload = GimbalCommands.orientation(portrait)
        val (sent, reply) = sendWithAck(GimbalCommands.CMD_SET_GIMBAL, GimbalCommands.CMD_ORIENTATION, payload)
        if (!sent) {
            return ProbeResult("04/3A ${if (portrait) "Portrait" else "Landscape"}", sent = false, acked = false, detail = "Blocked by safety gate")
        }
        delay(1_200L)
        val afterMount = _mountState.value
        val afterRoll = _attitude.value?.rollDeg
        val detail = "ack=${reply != null} raw=[${reply?.payload?.toHex() ?: ""}] mount $beforeMount→$afterMount roll $beforeRoll→$afterRoll"
        logger.i(Om7Logger.SUB_CONTROL, "Probe 04/3A done: $detail")
        return ProbeResult("04/3A ${if (portrait) "Portrait" else "Landscape"}", sent = true, acked = reply != null, detail = detail)
    }

    suspend fun probeAngleMove(
        yawDeg: Float,
        rollDeg: Float,
        pitchDeg: Float,
        relative: Boolean,
        durationS: Float,
    ): ProbeResult {
        val before = _attitude.value
        val safeDuration = durationS.coerceIn(0.2f, 0.6f)
        val payload = GimbalCommands.angle(yawDeg, rollDeg, pitchDeg, relative, safeDuration)
        val (sent, reply) = sendWithAck(GimbalCommands.CMD_SET_GIMBAL, GimbalCommands.CMD_ANGLE, payload)
        if (!sent) {
            return ProbeResult("04/14 Probe", sent = false, acked = false, detail = "Blocked by safety gate")
        }
        delay(1_200L)
        val after = _attitude.value
        val detail = "ack=${reply != null} raw=[${reply?.payload?.toHex() ?: ""}] " +
            "yaw ${before?.yawDeg}→${after?.yawDeg} pitch ${before?.pitchDeg}→${after?.pitchDeg} roll ${before?.rollDeg}→${after?.rollDeg}"
        logger.i(Om7Logger.SUB_CONTROL, "Probe 04/14 done: $detail")
        return ProbeResult("04/14 Probe", sent = true, acked = reply != null, detail = detail)
    }

    // ------------------------------------------------------------------ manual controls

    fun pressAxisButton(axis: GimbalAxis, direction: Int) {
        val dir = direction.sign
        if (dir == 0) return
        if (!canAcceptMotion()) return

        cancelOperation()
        synchronized(sourcesLock) {
            val existing = activeButtons[axis]
            if (existing != null && existing.direction != dir) {
                // Opposite-direction press immediately cancels any minimum-nudge continuation.
                activeButtons.remove(axis)
                speedSources.remove(buttonSourceId(axis))
            }
            activeButtons[axis] = ActiveButton(direction = dir, pressedAtMs = nowMs())
            applyButtonContributionLocked(axis, dir)
        }
        logger.d(Om7Logger.SUB_CONTROL, "Button press $axis dir=$dir")
    }

    fun releaseAxisButton(axis: GimbalAxis, direction: Int) {
        val dir = direction.sign
        synchronized(sourcesLock) {
            val btn = activeButtons[axis] ?: return
            if (btn.direction != dir) return
            val elapsed = nowMs() - btn.pressedAtMs
            if (elapsed >= MIN_NUDGE_MS) {
                activeButtons.remove(axis)
                speedSources.remove(buttonSourceId(axis))
            } else {
                // Continue until MIN_NUDGE_MS has elapsed (cancellable immediately by any cancel event).
                btn.released = true
                btn.releaseAtMs = btn.pressedAtMs + MIN_NUDGE_MS
            }
        }
        logger.d(Om7Logger.SUB_CONTROL, "Button release $axis dir=$dir")
    }

    fun cancelAxisButton(axis: GimbalAxis) {
        synchronized(sourcesLock) {
            activeButtons.remove(axis)
            speedSources.remove(buttonSourceId(axis))
        }
    }

    fun setJoystickYawPitch(yawNorm: Float, pitchNorm: Float) {
        if (!canAcceptMotion()) {
            releaseJoystickYawPitch()
            return
        }
        cancelOperation()
        val yCurve = responseCurve(yawNorm)
        val pCurve = responseCurve(pitchNorm)
        synchronized(sourcesLock) {
            // Touching joystick cancels any active button minimum-nudge continuation.
            cancelReleasedNudgesLocked()
            val yawDps = yCurve * maxSpeedDps
            val pitchDps = pCurve * maxSpeedDps
            if (yawDps == 0f && pitchDps == 0f) {
                speedSources.remove(SRC_JOY_YP)
            } else {
                speedSources[SRC_JOY_YP] = SpeedContribution(
                    sourceId = SRC_JOY_YP,
                    priority = SpeedContribution.PRIORITY_MANUAL,
                    yawDps = yawDps,
                    pitchDps = pitchDps,
                    applyUserInvert = true,
                )
            }
        }
    }

    fun releaseJoystickYawPitch() {
        synchronized(sourcesLock) {
            speedSources.remove(SRC_JOY_YP)
        }
    }

    fun setJoystickRoll(rollNorm: Float) {
        if (!canAcceptMotion()) {
            releaseJoystickRoll()
            return
        }
        cancelOperation()
        val rCurve = responseCurve(rollNorm)
        synchronized(sourcesLock) {
            cancelReleasedNudgesLocked()
            val rollDps = rCurve * maxSpeedDps
            if (rollDps == 0f) {
                speedSources.remove(SRC_JOY_ROLL)
            } else {
                speedSources[SRC_JOY_ROLL] = SpeedContribution(
                    sourceId = SRC_JOY_ROLL,
                    priority = SpeedContribution.PRIORITY_MANUAL,
                    rollDps = rollDps,
                    applyUserInvert = true,
                )
            }
        }
    }

    fun releaseJoystickRoll() {
        synchronized(sourcesLock) {
            speedSources.remove(SRC_JOY_ROLL)
        }
    }

    fun setSpeedSource(sourceId: String, priority: Int, yawDps: Float, pitchDps: Float, rollDps: Float) {
        synchronized(sourcesLock) {
            if (yawDps == 0f && pitchDps == 0f && rollDps == 0f) {
                speedSources.remove(sourceId)
            } else {
                speedSources[sourceId] = SpeedContribution(sourceId, priority, yawDps, pitchDps, rollDps)
            }
        }
    }

    fun clearSpeedSource(sourceId: String) {
        synchronized(sourcesLock) {
            speedSources.remove(sourceId)
        }
    }

    /** Immediately zeroes all manual button holds/nudges and joystick velocity (e.g. tab switch or pointer cancel). */
    fun cancelManualMotion() {
        synchronized(sourcesLock) {
            activeButtons.clear()
            speedSources.remove(buttonSourceId(GimbalAxis.YAW))
            speedSources.remove(buttonSourceId(GimbalAxis.PITCH))
            speedSources.remove(buttonSourceId(GimbalAxis.ROLL))
            speedSources.remove(SRC_JOY_YP)
            speedSources.remove(SRC_JOY_ROLL)
        }
    }

    // ------------------------------------------------------------------ autonomous ops

    private fun isCurrentOperation(token: Long): Boolean = synchronized(operationLock) {
        operationToken == token
    }

    private fun launchOperation(block: suspend CoroutineScope.(token: Long) -> Unit) {
        val prev: Job?
        val token: Long
        synchronized(operationLock) {
            prev = operationJob
            operationToken++
            token = operationToken
            clearSpeedSource(SRC_RECENTER)
            operationJob = scope.launch {
                block(token)
            }
        }
        prev?.cancel()
    }

    fun cancelOperation() {
        val wasActive: Boolean
        val job: Job?
        synchronized(operationLock) {
            job = operationJob
            operationJob = null
            operationToken++
            wasActive = job != null && job.isActive
            if (wasActive) {
                clearSpeedSource(SRC_RECENTER)
            }
        }
        if (wasActive) {
            job?.cancel()
            _operationState.value = OperationState.Cancelled
            logger.i(Om7Logger.SUB_CONTROL, "Autonomous operation cancelled")
        }
    }

    /**
     * Captures the current handle-relative 3-axis pose for custom Home / preset recall.
     * Returns `null` if attitude or handle-relative `panMotorDeg` has not arrived yet.
     */
    fun capturePose(): GimbalPose? {
        val att = _attitude.value ?: return null
        val pan = att.panMotorDeg ?: return null
        return GimbalPose(
            panMotorDeg = pan,
            pitchDeg = att.pitchDeg,
            rollDeg = att.rollDeg,
            mountState = _mountState.value,
        )
    }

    fun recenter() {
        if (!canAcceptMotion()) return
        launchOperation { token ->
            runMoveToPoseLoop(
                token = token,
                targetPanMotorDeg = 0f,
                targetPitchDeg = 0f,
                fixedTargetRollDeg = null,
                isRecenter = true,
            )
        }
    }

    /**
     * Closed-loop move to a saved handle-relative [pose] (e.g., custom Home).
     * If current and saved mount orientations differ (Landscape vs Portrait), switches
     * orientation via `04/3A` first within the same cancellable operation job, waits for
     * confirmation + settle, then runs the closed-loop `04/0C` move.
     */
    fun moveToPose(pose: GimbalPose) {
        if (!canAcceptMotion()) return
        val currentMount = _mountState.value
        val mismatch = (pose.mountState == MountState.PORTRAIT && currentMount == MountState.LANDSCAPE) ||
            (pose.mountState == MountState.LANDSCAPE && currentMount == MountState.PORTRAIT)
        launchOperation { token ->
            if (mismatch) {
                val targetPortrait = pose.mountState == MountState.PORTRAIT
                logger.i(
                    Om7Logger.SUB_CONTROL,
                    "Go Home: switching orientation first (current=$currentMount -> target=${pose.mountState})",
                )
                val oriented = runOrientationToggle(targetPortrait)
                if (!oriented) {
                    logger.w(Om7Logger.SUB_CONTROL, "Go Home aborted: orientation switch to ${pose.mountState} failed")
                    return@launchOperation
                }
                delay(ORIENTATION_SETTLE_MS)
            }
            runMoveToPoseLoop(
                token = token,
                targetPanMotorDeg = pose.panMotorDeg,
                targetPitchDeg = pose.pitchDeg,
                fixedTargetRollDeg = pose.rollDeg,
                isRecenter = false,
                waitFreshAttitude = mismatch,
            )
        }
    }

    fun toggleOrientation() {
        val current = _mountState.value
        val targetPortrait = when (current) {
            MountState.PORTRAIT -> false
            MountState.LANDSCAPE -> true
            else -> {
                val roll = _attitude.value?.rollDeg ?: GimbalCommands.LANDSCAPE_ROLL_DEG
                abs(TelemetryDecoder.shortestDelta(roll, GimbalCommands.PORTRAIT_ROLL_DEG)) > 45f
            }
        }
        setOrientation(targetPortrait)
    }

    fun setOrientation(portrait: Boolean) {
        if (!canAcceptMotion()) return
        launchOperation {
            runOrientationToggle(portrait)
        }
    }

    fun rotateRoll90(clockwise: Boolean) {
        if (!canAcceptMotion()) return
        if (!safetyGate.capabilities().rollEnabled) {
            _lastNotice.value = GimbalNotice(NoticeKind.WARNING, "Roll requires Experimental mode until verified")
            return
        }
        launchOperation { token ->
            val speed = if (clockwise) 30f else -30f
            val start = nowMs()
            logger.i(Om7Logger.SUB_CONTROL, "Software ±90° roll fallback started (${speed}°/s)")
            try {
                while (isActive && nowMs() - start < 3_000L) {
                    setSpeedSource(SRC_RECENTER, SpeedContribution.PRIORITY_RECENTER, 0f, 0f, speed)
                    delay(TICK_INTERVAL_MS)
                }
            } finally {
                if (isCurrentOperation(token)) {
                    clearSpeedSource(SRC_RECENTER)
                }
            }
            if (isCurrentOperation(token)) {
                _operationState.value = OperationState.Idle
            }
        }
    }

    fun emergencyStop() {
        logger.w(Om7Logger.SUB_CONTROL, "EMERGENCY STOP triggered")
        val job: Job?
        synchronized(operationLock) {
            job = operationJob
            operationJob = null
            operationToken++
        }
        job?.cancel()

        synchronized(sourcesLock) {
            activeButtons.clear()
            speedSources.clear()
        }
        synchronized(tickLock) {
            yawShaper.reset()
            pitchShaper.reset()
            rollShaper.reset()
            _commandedSpeed.value = AxisSpeed.ZERO
            lastMotionSentNonZero = false
            _operationState.value = OperationState.Stopped

            val stopPayload = GimbalCommands.zeroSpeed()
            val decision = safetyGate.check(GimbalCommands.CMD_SET_GIMBAL, GimbalCommands.CMD_SPEED, stopPayload)
            if (decision.allowed) {
                val frame = DumlCodec.build(
                    cmdSet = GimbalCommands.CMD_SET_GIMBAL,
                    cmdId = GimbalCommands.CMD_SPEED,
                    payload = stopPayload,
                    seq = nextSeq(),
                    flags = DumlCodec.FLAG_NO_ACK,
                )
                transport.enqueueEmergencyStop(frame)
            } else {
                logger.e(Om7Logger.SUB_DUML, "STOP rejected by safety gate: ${decision.reason}")
            }
        }
    }

    /**
     * Cancels active operations/manual inputs and dispatches a single zero-speed `04/0C` frame
     * through [GimbalSafetyGate] right before closing GATT so disconnect does not rely solely
     * on the 0.2 s hardware watchdog.
     */
    fun prepareDisconnect() {
        cancelOperation()
        cancelManualMotion()
        synchronized(tickLock) {
            yawShaper.reset()
            pitchShaper.reset()
            rollShaper.reset()
            _commandedSpeed.value = AxisSpeed.ZERO
            lastMotionSentNonZero = false
            if (transport.connectionInfo.value.isConnected) {
                sendChecked(
                    cmdSet = GimbalCommands.CMD_SET_GIMBAL,
                    cmdId = GimbalCommands.CMD_SPEED,
                    payload = GimbalCommands.zeroSpeed(),
                    flags = DumlCodec.FLAG_NO_ACK,
                    coalesceKey = null,
                )
            }
        }
    }

    fun onHostBackground() {
        logger.i(Om7Logger.SUB_CONTROL, "Host entered background — stopping motion & cancelling jobs")
        cancelOperation()
        cancelManualMotion()
        synchronized(tickLock) {
            yawShaper.reset()
            pitchShaper.reset()
            rollShaper.reset()
            _commandedSpeed.value = AxisSpeed.ZERO
            lastMotionSentNonZero = false

            val stopPayload = GimbalCommands.zeroSpeed()
            if (safetyGate.check(GimbalCommands.CMD_SET_GIMBAL, GimbalCommands.CMD_SPEED, stopPayload).allowed) {
                val frame = DumlCodec.build(
                    GimbalCommands.CMD_SET_GIMBAL,
                    GimbalCommands.CMD_SPEED,
                    stopPayload,
                    seq = nextSeq(),
                )
                transport.enqueueEmergencyStop(frame)
            }
        }
        transport.pauseQuiet()
    }

    fun onHostForeground() {
        logger.i(Om7Logger.SUB_CONTROL, "Host returned to foreground — resuming BLE")
        if (!transport.connectionInfo.value.isConnected && _operationState.value == OperationState.Stopped) {
            _operationState.value = OperationState.Idle
        }
        transport.resumeQuiet()
    }

    fun close() {
        cancelOperation()
        cancelManualMotion()
        collectBytesJob?.cancel()
        collectConnJob?.cancel()
        tickJob?.cancel()
        scope.cancel()
    }

    // ------------------------------------------------------------------ closed-loop Recenter / Move-to-Pose

    private data class PoseErrors(val errYaw: Float, val errPitch: Float, val errRoll: Float, val rollActive: Boolean) {
        val converged: Boolean
            get() = abs(errYaw) <= RECENTER_TOLERANCE_DEG &&
                abs(errPitch) <= RECENTER_TOLERANCE_DEG &&
                (!rollActive || abs(errRoll) <= RECENTER_TOLERANCE_DEG)
    }

    private fun computePoseErrors(
        settled: Attitude,
        targetPanMotorDeg: Float,
        targetPitchDeg: Float,
        fixedTargetRollDeg: Float?,
        isRecenter: Boolean,
    ): PoseErrors? {
        val targetRoll = fixedTargetRollDeg ?: if (_mountState.value == MountState.PORTRAIT) {
            GimbalCommands.PORTRAIT_ROLL_DEG
        } else {
            GimbalCommands.LANDSCAPE_ROLL_DEG
        }
        val rollActive = safetyGate.capabilities().rollEnabled

        // Map telemetry errors into canonical command signs (GimbalCommands multiplies by SIGN_* for wire).
        // On OM7: canonical +yaw (wire -yaw) increases panMotor (SIGN_PAN_MOTOR = +1);
        // canonical +pitch (wire -pitch) tilts up / decreases pitchDeg (SIGN_PITCH = -1);
        // canonical +roll (wire -roll) rolls CW / decreases rollDeg (SIGN_ROLL = -1).
        val errYaw = if (settled.panMotorDeg != null) {
            GimbalCommands.SIGN_PAN_MOTOR * TelemetryDecoder.shortestDelta(targetPanMotorDeg, settled.panMotorDeg)
        } else if (isRecenter) {
            GimbalCommands.SIGN_YAW * TelemetryDecoder.shortestDelta(0f, settled.yawDeg)
        } else {
            return null
        }
        val errPitch = GimbalCommands.SIGN_PITCH * TelemetryDecoder.shortestDelta(targetPitchDeg, settled.pitchDeg)
        val errRoll = if (rollActive) {
            GimbalCommands.SIGN_ROLL * TelemetryDecoder.shortestDelta(targetRoll, settled.rollDeg)
        } else {
            0f
        }
        return PoseErrors(errYaw, errPitch, errRoll, rollActive)
    }

    private suspend fun runMoveToPoseLoop(
        token: Long,
        targetPanMotorDeg: Float,
        targetPitchDeg: Float,
        fixedTargetRollDeg: Float?,
        isRecenter: Boolean,
        waitFreshAttitude: Boolean = false,
    ) {
        val label = if (isRecenter) "Re-center" else "Go Home"
        val startedAt = nowMs()
        val deadlineMs = startedAt + RECENTER_TIMEOUT_MS
        var lastMotionStoppedMs = if (waitFreshAttitude) startedAt else startedAt - RECENTER_SETTLE_MS
        logger.i(
            Om7Logger.SUB_CONTROL,
            String.format(
                Locale.US,
                "%s started (targetPan=%.1f targetPitch=%.1f targetRoll=%s maxPasses=%d, timeout=%dms)",
                label,
                targetPanMotorDeg,
                targetPitchDeg,
                fixedTargetRollDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "level",
                RECENTER_MAX_PASSES,
                RECENTER_TIMEOUT_MS,
            ),
        )

        try {
            for (pass in 1..RECENTER_MAX_PASSES) {
                if (nowMs() >= deadlineMs) {
                    logger.w(Om7Logger.SUB_CONTROL, "$label timed out before pass $pass")
                    _operationState.value = if (isRecenter) {
                        OperationState.RecenterFailed("timeout")
                    } else {
                        OperationState.MoveToPoseFailed("timeout")
                    }
                    return
                }
                _operationState.value = if (isRecenter) {
                    OperationState.Recentering(pass, RECENTER_MAX_PASSES)
                } else {
                    OperationState.MovingToPose(pass, RECENTER_MAX_PASSES)
                }

                val settled = waitForSettledAttitude(lastMotionStoppedMs + RECENTER_SETTLE_MS, deadlineMs)
                if (settled == null) {
                    logger.w(Om7Logger.SUB_CONTROL, "$label timed out waiting for settled 04/05")
                    _operationState.value = if (isRecenter) {
                        OperationState.RecenterFailed("no-attitude")
                    } else {
                        OperationState.MoveToPoseFailed("no-attitude")
                    }
                    return
                }

                val errors = computePoseErrors(settled, targetPanMotorDeg, targetPitchDeg, fixedTargetRollDeg, isRecenter)
                if (errors == null) {
                    logger.w(Om7Logger.SUB_CONTROL, "$label aborted: panMotorDeg unavailable")
                    _operationState.value = OperationState.MoveToPoseFailed("no-pan-motor")
                    return
                }

                if (errors.converged) {
                    logger.i(
                        Om7Logger.SUB_CONTROL,
                        String.format(
                            Locale.US,
                            "%s converged on pass %d (errY=%.1f errP=%.1f errR=%.1f)",
                            label, pass, errors.errYaw, errors.errPitch, errors.errRoll,
                        ),
                    )
                    _operationState.value = if (isRecenter) OperationState.Centered else OperationState.AtTargetPose
                    return
                }

                val yawPlan = computeAxisPulse(errors.errYaw)
                val pitchPlan = computeAxisPulse(errors.errPitch)
                val rollPlan = if (errors.rollActive) computeAxisPulse(errors.errRoll) else AxisPulse.ZERO

                logger.i(
                    Om7Logger.SUB_CONTROL,
                    String.format(
                        Locale.US,
                        "%s pass %d: err=(%.1f, %.1f, %.1f) v=(%.1f, %.1f, %.1f) t=(%.2f, %.2f, %.2f)s",
                        label, pass,
                        errors.errYaw, errors.errPitch, errors.errRoll,
                        yawPlan.speedDps, pitchPlan.speedDps, rollPlan.speedDps,
                        yawPlan.durationS, pitchPlan.durationS, rollPlan.durationS,
                    ),
                )

                val maxDurMs = (maxOf(yawPlan.durationS, pitchPlan.durationS, rollPlan.durationS) * 1000f).toLong()
                val passStart = nowMs()
                while (nowMs() - passStart < maxDurMs && nowMs() < deadlineMs) {
                    val elapsedS = (nowMs() - passStart) / 1000f
                    val yCmd = if (elapsedS < yawPlan.durationS) yawPlan.speedDps else 0f
                    val pCmd = if (elapsedS < pitchPlan.durationS) pitchPlan.speedDps else 0f
                    val rCmd = if (elapsedS < rollPlan.durationS) rollPlan.speedDps else 0f
                    setSpeedSource(SRC_RECENTER, SpeedContribution.PRIORITY_RECENTER, yCmd, pCmd, rCmd)
                    delay(TICK_INTERVAL_MS)
                }
                clearSpeedSource(SRC_RECENTER)
                if (nowMs() >= deadlineMs) {
                    logger.w(Om7Logger.SUB_CONTROL, "$label timed out during pass $pass")
                    _operationState.value = if (isRecenter) {
                        OperationState.RecenterFailed("timeout")
                    } else {
                        OperationState.MoveToPoseFailed("timeout")
                    }
                    return
                }
                // Allow shaper ramp-down to complete before marking motion stopped.
                delay(RECENTER_RAMPDOWN_MS)
                lastMotionStoppedMs = nowMs()
            }

            // Final convergence check after the last pass settles so a successful pass 6 is recognized.
            val finalSettled = waitForSettledAttitude(lastMotionStoppedMs + RECENTER_SETTLE_MS, deadlineMs)
            val finalErrors = finalSettled?.let {
                computePoseErrors(it, targetPanMotorDeg, targetPitchDeg, fixedTargetRollDeg, isRecenter)
            }
            if (finalErrors != null && finalErrors.converged) {
                logger.i(
                    Om7Logger.SUB_CONTROL,
                    String.format(
                        Locale.US,
                        "%s converged after pass %d (errY=%.1f errP=%.1f errR=%.1f)",
                        label, RECENTER_MAX_PASSES, finalErrors.errYaw, finalErrors.errPitch, finalErrors.errRoll,
                    ),
                )
                _operationState.value = if (isRecenter) OperationState.Centered else OperationState.AtTargetPose
                return
            }

            logger.w(Om7Logger.SUB_CONTROL, "$label failed to converge within $RECENTER_MAX_PASSES passes")
            _operationState.value = if (isRecenter) {
                OperationState.RecenterFailed("did-not-converge")
            } else {
                OperationState.MoveToPoseFailed("did-not-converge")
            }
        } finally {
            if (isCurrentOperation(token)) {
                clearSpeedSource(SRC_RECENTER)
            }
        }
    }

    private suspend fun waitForSettledAttitude(minTimestampMs: Long, deadlineMs: Long): Attitude? {
        while (nowMs() < deadlineMs) {
            val att = _attitude.value
            if (att != null && att.timestampMs >= minTimestampMs) {
                return att
            }
            delay(40L)
        }
        return null
    }

    // ------------------------------------------------------------------ orientation toggle

    private suspend fun runOrientationToggle(targetPortrait: Boolean): Boolean {
        val beforeMount = _mountState.value
        val alreadyMatched = (targetPortrait && beforeMount == MountState.PORTRAIT) ||
            (!targetPortrait && beforeMount == MountState.LANDSCAPE)
        if (alreadyMatched) {
            logger.i(
                Om7Logger.SUB_CONTROL,
                "Orientation already ${if (targetPortrait) "Portrait" else "Landscape"} — skipping 04/3A",
            )
            _operationState.value = OperationState.Idle
            return true
        }

        _operationState.value = OperationState.ChangingOrientation(targetPortrait)
        val beforeRoll = _attitude.value?.rollDeg

        val (sent, reply) = sendWithAck(
            cmdSet = GimbalCommands.CMD_SET_GIMBAL,
            cmdId = GimbalCommands.CMD_ORIENTATION,
            payload = GimbalCommands.orientation(targetPortrait),
        )
        if (!sent) {
            _operationState.value = OperationState.Idle
            _lastNotice.value = GimbalNotice(
                NoticeKind.ORIENTATION_FALLBACK,
                "04/3A unavailable — enable Experimental in Settings or double-press Switch button",
            )
            return false
        }

        val monitorStart = nowMs()
        var confirmed = false
        while (nowMs() - monitorStart < ORIENTATION_VERIFY_MS) {
            val mount = _mountState.value
            val roll = _attitude.value?.rollDeg
            val mountMatched = (targetPortrait && mount == MountState.PORTRAIT) ||
                (!targetPortrait && mount == MountState.LANDSCAPE)
            val rollMoved = beforeRoll != null && roll != null &&
                abs(TelemetryDecoder.shortestDelta(roll, beforeRoll)) > 45f
            if (mountMatched && mount != beforeMount || rollMoved) {
                confirmed = true
                break
            }
            delay(50L)
        }

        if (confirmed) {
            logger.i(Om7Logger.SUB_CONTROL, "Orientation changed to ${if (targetPortrait) "Portrait" else "Landscape"} (ack=${reply != null})")
            _operationState.value = OperationState.Idle
            return true
        } else {
            logger.w(
                Om7Logger.SUB_CONTROL,
                "OM7 ignored 04/3A (ack=${reply != null}, raw=[${reply?.payload?.toHex() ?: ""}]) — surfacing fallback notice",
            )
            _operationState.value = OperationState.Idle
            _lastNotice.value = GimbalNotice(
                NoticeKind.ORIENTATION_FALLBACK,
                "OM7 ignored 04/3A — double-press Switch button or use ±90° Roll",
            )
            return false
        }
    }

    // ------------------------------------------------------------------ 25 Hz tick & arbitration

    /** Exposed internal for deterministic unit testing with virtual/manual stepping. */
    internal fun runControlTick() {
        val now = nowMs()
        updatePhysicalStickState(now)

        val target = synchronized(sourcesLock) {
            pruneExpiredNudgesLocked(now)
            arbitrateLocked()
        }

        val suppressYawPitch = _isPhysicalStickActive.value
        val effTargetYaw = if (suppressYawPitch) 0f else target.yawDps
        val effTargetPitch = if (suppressYawPitch) 0f else target.pitchDps
        val effTargetRoll = target.rollDps

        synchronized(tickLock) {
            if (!transport.connectionInfo.value.isConnected || _isGimbalAsleep.value) {
                yawShaper.reset()
                pitchShaper.reset()
                rollShaper.reset()
                _commandedSpeed.value = AxisSpeed.ZERO
                lastMotionSentNonZero = false
                return
            }

            val dtS = TICK_INTERVAL_MS / 1000f
            val shapedYaw = yawShaper.step(effTargetYaw, dtS)
            val shapedPitch = pitchShaper.step(effTargetPitch, dtS)
            // With Experimental OFF and roll unverified, zero roll BEFORE building 04/0C so yaw/pitch still send.
            val rollAllowed = safetyGate.capabilities().rollEnabled
            val shapedRoll = if (rollAllowed) rollShaper.step(effTargetRoll, dtS) else {
                rollShaper.reset()
                0f
            }

            val cmd = AxisSpeed(shapedYaw, shapedPitch, shapedRoll)
            _commandedSpeed.value = cmd

            val shouldSend = !cmd.isZero || lastMotionSentNonZero
            if (!shouldSend) return

            // Manual inputs are already clamped to maxSpeedDps in arbitrateAxis; autonomous sources
            // (Re-center / Go Home / Roll-90) are clamped to HARD_MAX_SPEED_DPS so Slow preset never breaks them.
            val payload = GimbalCommands.speed(
                yawDps = shapedYaw,
                rollDps = shapedRoll,
                pitchDps = shapedPitch,
                durationS = GimbalCommands.DEFAULT_WATCHDOG_DURATION_S,
                maxSpeedDps = GimbalCommands.HARD_MAX_SPEED_DPS,
            )
            sendChecked(
                cmdSet = GimbalCommands.CMD_SET_GIMBAL,
                cmdId = GimbalCommands.CMD_SPEED,
                payload = payload,
                flags = DumlCodec.FLAG_NO_ACK,
                coalesceKey = BleTransport.COALESCE_SPEED,
            )

            if (!cmd.isZero) {
                if (!lastMotionSentNonZero) {
                    activeMotionStartMs = now
                    activeMotionFrameCount = 0
                    activeMotionPeakYaw = 0f
                    activeMotionPeakPitch = 0f
                    activeMotionPeakRoll = 0f
                    activeMotionStartAttitude = _attitude.value
                }
                activeMotionFrameCount++
                if (abs(shapedYaw) > abs(activeMotionPeakYaw)) activeMotionPeakYaw = shapedYaw
                if (abs(shapedPitch) > abs(activeMotionPeakPitch)) activeMotionPeakPitch = shapedPitch
                if (abs(shapedRoll) > abs(activeMotionPeakRoll)) activeMotionPeakRoll = shapedRoll
                logger.d(
                    Om7Logger.SUB_CONTROL,
                    String.format(Locale.US, "Tick 04/0C y=%.1f p=%.1f r=%.1f", shapedYaw, shapedPitch, shapedRoll),
                )
            } else if (lastMotionSentNonZero) {
                val durMs = now - activeMotionStartMs
                val startAtt = activeMotionStartAttitude
                val endAtt = _attitude.value
                val dYaw = if (startAtt != null && endAtt != null) TelemetryDecoder.shortestDelta(endAtt.yawDeg, startAtt.yawDeg) else null
                val dPitch = if (startAtt != null && endAtt != null) TelemetryDecoder.shortestDelta(endAtt.pitchDeg, startAtt.pitchDeg) else null
                val dRoll = if (startAtt != null && endAtt != null) TelemetryDecoder.shortestDelta(endAtt.rollDeg, startAtt.rollDeg) else null
                val dPan = if (startAtt?.panMotorDeg != null && endAtt?.panMotorDeg != null) {
                    TelemetryDecoder.shortestDelta(endAtt.panMotorDeg, startAtt.panMotorDeg)
                } else {
                    null
                }
                logger.i(
                    Om7Logger.SUB_CONTROL,
                    String.format(
                        Locale.US,
                        "Motion summary: dur=%dms frames=%d peak=(%.1f, %.1f, %.1f)°/s delta=(%s, %s, %s)° panDelta=%s°",
                        durMs,
                        activeMotionFrameCount,
                        activeMotionPeakYaw,
                        activeMotionPeakPitch,
                        activeMotionPeakRoll,
                        dYaw?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                        dPitch?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                        dRoll?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                        dPan?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                    ),
                )
            }
            lastMotionSentNonZero = !cmd.isZero
        }
    }

    private fun updatePhysicalStickState(now: Long) {
        val prevActive = _isPhysicalStickActive.value
        val active = if (lastPhysicalStickDeflectedMs == 0L || lastPhysicalStickPacketMs == 0L) {
            false
        } else {
            val sincePacket = now - lastPhysicalStickPacketMs
            val sinceDeflected = now - lastPhysicalStickDeflectedMs
            sincePacket < STICK_STALENESS_TIMEOUT_MS && sinceDeflected < STICK_RELEASE_HOLD_MS
        }
        if (active != prevActive) {
            _isPhysicalStickActive.value = active
            if (!active && stickActiveForLog) {
                stickActiveForLog = false
                val dur = now - stickSessionStartMs
                logger.i(
                    Om7Logger.SUB_HANDLE,
                    String.format(Locale.US, "Physical stick move ended: dur=%dms peak=(%.0f%%, %.0f%%)", dur, stickPeakX * 100f, stickPeakY * 100f),
                )
                _handleEvents.tryEmit(HandleEvent.StickMoveEnded(dur, stickPeakX, stickPeakY))
            }
        }
    }

    private fun applyButtonContributionLocked(axis: GimbalAxis, direction: Int) {
        val speed = direction * maxSpeedDps
        speedSources[buttonSourceId(axis)] = when (axis) {
            GimbalAxis.YAW -> SpeedContribution(buttonSourceId(axis), SpeedContribution.PRIORITY_MANUAL, yawDps = speed, applyUserInvert = true)
            GimbalAxis.PITCH -> SpeedContribution(buttonSourceId(axis), SpeedContribution.PRIORITY_MANUAL, pitchDps = speed, applyUserInvert = true)
            GimbalAxis.ROLL -> SpeedContribution(buttonSourceId(axis), SpeedContribution.PRIORITY_MANUAL, rollDps = speed, applyUserInvert = true)
        }
    }

    private fun pruneExpiredNudgesLocked(now: Long) {
        for ((axis, btn) in activeButtons.entries.toList()) {
            if (btn.released && now >= btn.releaseAtMs) {
                activeButtons.remove(axis)
                speedSources.remove(buttonSourceId(axis))
            } else if (!btn.released) {
                // Keep live button speed updated if preset changed while held.
                applyButtonContributionLocked(axis, btn.direction)
            }
        }
    }

    private fun cancelReleasedNudgesLocked() {
        for ((axis, btn) in activeButtons.entries.toList()) {
            if (btn.released) {
                activeButtons.remove(axis)
                speedSources.remove(buttonSourceId(axis))
            }
        }
    }

    /** Per-axis priority arbitration: highest priority non-zero wins; equal priorities summed & clamped. */
    private fun arbitrateLocked(): AxisSpeed {
        if (speedSources.isEmpty()) return AxisSpeed.ZERO
        val values = speedSources.values
        val yaw = arbitrateAxis(values, invertYaw) { it.yawDps }
        val pitch = arbitrateAxis(values, invertPitch) { it.pitchDps }
        val roll = arbitrateAxis(values, invertRoll) { it.rollDps }
        return AxisSpeed(yaw, pitch, roll)
    }

    private inline fun arbitrateAxis(
        contributions: Collection<SpeedContribution>,
        invertManual: Boolean,
        selector: (SpeedContribution) -> Float,
    ): Float {
        var bestPriority = Int.MIN_VALUE
        var sum = 0f
        var manualTier = false
        for (c in contributions) {
            val raw = selector(c)
            if (raw == 0f) continue
            val v = if (c.applyUserInvert && invertManual) -raw else raw
            if (c.priority > bestPriority) {
                bestPriority = c.priority
                sum = v
                manualTier = c.priority == SpeedContribution.PRIORITY_MANUAL
            } else if (c.priority == bestPriority) {
                sum += v
            }
        }
        if (bestPriority == Int.MIN_VALUE) return 0f
        val limit = if (manualTier) maxSpeedDps else GimbalCommands.HARD_MAX_SPEED_DPS
        return sum.coerceIn(-limit, limit)
    }

    // ------------------------------------------------------------------ incoming DUML telemetry

    internal fun handleIncomingBytes(bytes: ByteArray) {
        val frames = parser.feed(bytes)
        val now = nowMs()
        for (frame in frames) {
            rxFrameCount.incrementAndGet()
            if (seenMessageKeys.add(frame.key)) {
                logger.i(Om7Logger.SUB_DUML, "First sighting: $frame")
            }

            if (frame.isReply) {
                ackWaiters[frame.seq]?.complete(frame)
            }

            when (frame.cmdSet) {
                GimbalCommands.CMD_SET_GIMBAL -> when (frame.cmdId) {
                    GimbalCommands.CMD_PUSH_ATTITUDE -> handleAttitudeFrame(frame, now)
                    GimbalCommands.CMD_MOUNT_STATE -> handleMountFrame(frame)
                    GimbalCommands.CMD_HANDLE_STATE -> handlePhysicalHandleFrame(frame, now)
                    GimbalCommands.CMD_MODEL_ID -> {
                        val id = TelemetryDecoder.decodeModelId(frame.payload)
                        if (id != null && _modelId.value != id) {
                            _modelId.value = id
                            logger.i(Om7Logger.SUB_TELEMETRY, String.format(Locale.US, "Model ID detected: 0x%02X", id))
                        }
                    }
                    GimbalCommands.CMD_HIGH_RATE_UNKNOWN -> {
                        val hex = frame.payload.toHex()
                        if (hex != last0466Hex) {
                            last0466Hex = hex
                            logger.d(Om7Logger.SUB_TELEMETRY, "04/66 raw changed: [$hex]")
                        }
                    }
                    GimbalCommands.CMD_ATTITUDE_SECONDARY -> {
                        logger.d(Om7Logger.SUB_TELEMETRY, "04/71 len=${frame.payload.size}")
                    }
                }
                GimbalCommands.CMD_SET_BATTERY -> if (frame.cmdId == GimbalCommands.CMD_BATTERY) {
                    val batt = TelemetryDecoder.decodeBattery(frame.payload, now)
                    if (batt != null) {
                        _battery.value = batt
                        if (batt.percent != lastBatteryPercent) {
                            lastBatteryPercent = batt.percent
                            logger.i(
                                Om7Logger.SUB_TELEMETRY,
                                "Battery: ${batt.percent}% (${batt.cellMv ?: "-"}mV, charging=${batt.charging})",
                            )
                        } else if (now - lastBatteryLogAtMs >= 15_000L) {
                            lastBatteryLogAtMs = now
                            logger.d(Om7Logger.SUB_TELEMETRY, "Battery snapshot: ${batt.percent}%")
                        }
                    }
                }
            }
        }
    }

    private fun handleAttitudeFrame(frame: DumlFrame, now: Long) {
        val firstLock = _attitude.value == null
        val decoded = telemetryDecoder.decodeAttitude(frame.payload, now) { warnMsg ->
            logger.w(Om7Logger.SUB_TELEMETRY, warnMsg)
        } ?: return

        _attitude.value = decoded
        if (firstLock) {
            logger.i(
                Om7Logger.SUB_TELEMETRY,
                String.format(
                    Locale.US,
                    "First attitude lock: yaw=%.1f pitch=%.1f roll=%.1f (quat=%s)",
                    decoded.yawDeg, decoded.pitchDeg, decoded.rollDeg, decoded.fromQuaternion,
                ),
            )
        }

        // Update 04/05 rate estimate over a 3 s rolling window.
        synchronized(attitudeTimestamps) {
            attitudeTimestamps.addLast(now)
            while (attitudeTimestamps.isNotEmpty() && now - attitudeTimestamps.first() > 3_000L) {
                attitudeTimestamps.removeFirst()
            }
            val hz = if (attitudeTimestamps.size >= 2) {
                val spanS = (attitudeTimestamps.last() - attitudeTimestamps.first()) / 1000f
                if (spanS > 0.1f) (attitudeTimestamps.size - 1) / spanS else 0f
            } else {
                0f
            }
            _telemetryRateHz.value = hz
        }

        updateAsleepState()
    }

    private fun handleMountFrame(frame: DumlFrame) {
        val hex = frame.payload.toHex()
        val prev = _mountState.value
        val state = TelemetryDecoder.decodeMountState(frame.payload)
        if (state != prev) {
            _mountState.value = state
            last0427Hex = hex
            logger.i(Om7Logger.SUB_TELEMETRY, "Mount state changed: $prev → $state [$hex]")
        } else if (hex != last0427Hex) {
            last0427Hex = hex
            logger.i(Om7Logger.SUB_TELEMETRY, "04/27 raw changed: [$hex] (mount=$state)")
        }
        updateAsleepState()
    }

    private fun handlePhysicalHandleFrame(frame: DumlFrame, now: Long) {
        val state = TelemetryDecoder.decodeHandleState(frame.payload, now) ?: return
        lastPhysicalStickPacketMs = now
        _handleState.value = state

        if (state.isStickDeflected) {
            lastPhysicalStickDeflectedMs = now
            if (!stickActiveForLog) {
                stickActiveForLog = true
                stickSessionStartMs = now
                stickPeakX = state.normX
                stickPeakY = state.normY
            } else {
                if (abs(state.normX) > abs(stickPeakX)) stickPeakX = state.normX
                if (abs(state.normY) > abs(stickPeakY)) stickPeakY = state.normY
            }
            _isPhysicalStickActive.value = true
            // Immediately cancel Recenter and any released minimum-nudge continuation.
            cancelOperation()
            synchronized(sourcesLock) { cancelReleasedNudgesLocked() }
            logger.d(Om7Logger.SUB_HANDLE, "Physical stick raw x=${state.joyX} y=${state.joyY}")
        }

        val flagsHex = state.rawFlags.toHex()
        if (flagsHex != lastHandleFlagsHex) {
            lastHandleFlagsHex = flagsHex
            if (flagsHex != "01 00 00" && flagsHex.isNotEmpty()) {
                val desc = describeFlags(state)
                logger.i(Om7Logger.SUB_HANDLE, "Handle flags [$flagsHex] $desc")
                _handleEvents.tryEmit(HandleEvent.FlagsChanged(flagsHex, desc))
            }
        }
    }

    private fun describeFlags(s: HandleState): String = buildList {
        if (s.triggerClick) add("trigger1x")
        if (s.triggerDoubleOrHold) add("trigger2x/hold")
        if (s.switchPressed) add("switch")
        if (s.zoomUpHold) add("zoomUpHold")
        if (s.zoomUpClick) add("zoomUpClick")
        if (s.zoomDownHold) add("zoomDownHold")
        if (s.zoomDownClick) add("zoomDownClick")
        if (s.recordPressed) add("record")
    }.joinToString(",")

    private fun updateAsleepState() {
        val asleep = (_attitude.value?.isAsleepOrFolded == true) || (_mountState.value == MountState.STANDBY)
        if (asleep != lastAsleepState) {
            lastAsleepState = asleep
            _isGimbalAsleep.value = asleep
            logger.i(Om7Logger.SUB_TELEMETRY, "Gimbal asleep/standby state: $asleep")
            if (asleep) {
                cancelOperation()
                cancelManualMotion()
                synchronized(tickLock) {
                    yawShaper.reset()
                    pitchShaper.reset()
                    rollShaper.reset()
                    _commandedSpeed.value = AxisSpeed.ZERO
                    lastMotionSentNonZero = false
                }
            }
        }
    }

    private fun canAcceptMotion(): Boolean =
        transport.connectionInfo.value.isConnected && !_isGimbalAsleep.value

    private fun onLinkLostInternal() {
        cancelOperation()
        cancelManualMotion()
        synchronized(tickLock) {
            yawShaper.reset()
            pitchShaper.reset()
            rollShaper.reset()
            _commandedSpeed.value = AxisSpeed.ZERO
            lastMotionSentNonZero = false
        }
        if (_operationState.value == OperationState.Stopped || _operationState.value == OperationState.Cancelled) {
            _operationState.value = OperationState.Idle
        }
        _isGimbalAsleep.value = false
        lastAsleepState = null
        _isPhysicalStickActive.value = false
        stickActiveForLog = false
        lastPhysicalStickDeflectedMs = 0L
        lastPhysicalStickPacketMs = 0L
        _handleState.value = HandleState()
        synchronized(attitudeTimestamps) {
            attitudeTimestamps.clear()
        }
        _telemetryRateHz.value = 0f
        ackWaiters.values.forEach { it.cancel() }
        ackWaiters.clear()
        parser.reset()
        telemetryDecoder.reset()
    }

    companion object {
        const val TICK_INTERVAL_MS = 40L // 25 Hz
        const val MIN_NUDGE_MS = 250L
        const val MIN_SPEED_DPS = 5f
        const val JOYSTICK_DEADZONE = 0.08f
        const val STICK_RELEASE_HOLD_MS = 300L
        const val STICK_STALENESS_TIMEOUT_MS = 500L
        const val ACK_TIMEOUT_MS = 1_000L

        const val RECENTER_MAX_PASSES = 6
        const val RECENTER_TIMEOUT_MS = 20_000L
        const val RECENTER_SETTLE_MS = 100L
        const val RECENTER_RAMPDOWN_MS = 250L
        const val RECENTER_TOLERANCE_DEG = 2.0f
        const val ORIENTATION_VERIFY_MS = 2_000L
        const val ORIENTATION_SETTLE_MS = 400L

        const val SRC_JOY_YP = "joy_yp"
        const val SRC_JOY_ROLL = "joy_roll"
        const val SRC_RECENTER = "recenter"

        private fun buttonSourceId(axis: GimbalAxis): String = "btn_${axis.name.lowercase()}"

        /** Normalized joystick curve with 8% deadzone and quadratic response feel. */
        fun responseCurve(rawNorm: Float): Float {
            val clamped = rawNorm.coerceIn(-1f, 1f)
            val absV = abs(clamped)
            if (absV <= JOYSTICK_DEADZONE) return 0f
            val rescaled = (absV - JOYSTICK_DEADZONE) / (1f - JOYSTICK_DEADZONE)
            return sign(clamped) * rescaled * rescaled
        }

        data class AxisPulse(val speedDps: Float, val durationS: Float) {
            companion object {
                val ZERO = AxisPulse(0f, 0f)
            }
        }

        /**
         * Computes closed-loop per-axis velocity & independent stop time for Re-center (§4.5).
         * Handles both trapezoidal (`|e| >= d_tri`) and small-error triangular (`|e| < d_tri`)
         * cases without stalling at zero duration.
         */
        fun computeAxisPulse(
            errorDeg: Float,
            maxAccelDps2: Float = MotionShaper.DEFAULT_MAX_ACCEL,
        ): AxisPulse {
            val absErr = abs(errorDeg)
            if (absErr <= RECENTER_TOLERANCE_DEG) return AxisPulse.ZERO
            val vMag = absErr.coerceIn(8.0f, 40.0f)
            val tRamp = vMag / maxAccelDps2
            val dTri = vMag * tRamp
            val durationS = if (absErr >= dTri) {
                (absErr / vMag).coerceIn(0.08f, 4.5f)
            } else {
                sqrt(absErr / maxAccelDps2).coerceIn(0.08f, tRamp.coerceAtLeast(0.08f))
            }
            return AxisPulse(speedDps = sign(errorDeg) * vMag, durationS = durationS)
        }
    }
}
