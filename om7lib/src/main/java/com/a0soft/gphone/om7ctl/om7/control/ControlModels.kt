package com.a0soft.gphone.om7ctl.om7.control

/** Controlled gimbal axes using the canonical coordinate convention. */
enum class GimbalAxis {
    YAW,
    PITCH,
    ROLL,
}

/** High-level BLE connection lifecycle state. */
enum class ConnectionState {
    IDLE,
    SCANNING,
    CONNECTING,
    SETTING_UP,
    CONNECTED,
    DISCONNECTED,
    ERROR,
}

/** Speed presets offered by the controller. */
enum class SpeedPreset(val dps: Float) {
    SLOW(15f),
    MEDIUM(40f),
    FAST(80f),
}

/** Mount orientation reported by 04/27 (with standby checked before portrait bit). */
enum class MountState {
    UNKNOWN,
    PORTRAIT,
    LANDSCAPE,
    STANDBY,
}

/**
 * Current BLE link information exposed by [com.a0soft.gphone.om7ctl.om7.Om7Gimbal].
 *
 * Note: [sharedWithOtherApp] is a best-effort heuristic based on system-wide
 * `BluetoothManager.getConnectedDevices(GATT)` (Android does not expose the owning client UID),
 * filtered against recent self-initiated disconnects to avoid false positives during ACL teardown.
 */
data class ConnectionInfo(
    val state: ConnectionState = ConnectionState.IDLE,
    val address: String? = null,
    val name: String? = null,
    val mtu: Int = 23,
    val message: String? = null,
    val bonded: Boolean = false,
    val sharedWithOtherApp: Boolean = false,
    val bluetoothOff: Boolean = false,
    val refusingConnections: Boolean = false,
    val quietPaused: Boolean = false,
    val reconnectAttempt: Int = 0,
) {
    val isConnected: Boolean get() = state == ConnectionState.CONNECTED
}

/** BLE scan result ranked by gimbal likelihood (FFF0 / name match) then RSSI. */
data class ScannedDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val hasGimbalService: Boolean,
    val likelyGimbal: Boolean,
)

/** Authoritative 3-axis gimbal attitude decoded from 04/05. */
data class Attitude(
    val yawDeg: Float,
    val pitchDeg: Float,
    val rollDeg: Float,
    val fromQuaternion: Boolean,
    val quaternion: FloatArray?,
    val modeByte: Int?,
    val panMotorDeg: Float?,
    val limitFlags: Int?,
    val tiltMotorDeg: Float?,
    val gimbalLockRegion: Boolean,
    val payloadSize: Int,
    val timestampMs: Long,
) {
    val isAsleepOrFolded: Boolean
        get() = ((limitFlags ?: 0) and 0x80) != 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Attitude) return false
        return yawDeg == other.yawDeg &&
            pitchDeg == other.pitchDeg &&
            rollDeg == other.rollDeg &&
            fromQuaternion == other.fromQuaternion &&
            (quaternion contentEquals other.quaternion) &&
            modeByte == other.modeByte &&
            panMotorDeg == other.panMotorDeg &&
            limitFlags == other.limitFlags &&
            tiltMotorDeg == other.tiltMotorDeg &&
            gimbalLockRegion == other.gimbalLockRegion &&
            payloadSize == other.payloadSize &&
            timestampMs == other.timestampMs
    }

    override fun hashCode(): Int {
        var result = yawDeg.hashCode()
        result = 31 * result + pitchDeg.hashCode()
        result = 31 * result + rollDeg.hashCode()
        result = 31 * result + fromQuaternion.hashCode()
        result = 31 * result + (quaternion?.contentHashCode() ?: 0)
        result = 31 * result + (modeByte ?: 0)
        result = 31 * result + (panMotorDeg?.hashCode() ?: 0)
        result = 31 * result + (limitFlags ?: 0)
        result = 31 * result + (tiltMotorDeg?.hashCode() ?: 0)
        result = 31 * result + gimbalLockRegion.hashCode()
        result = 31 * result + payloadSize
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

/** Physical handle joystick and button state decoded from 04/57 (~18.4 Hz). */
data class HandleState(
    val joyX: Int = 0,
    val joyY: Int = 0,
    val triggerClick: Boolean = false,
    val triggerDoubleOrHold: Boolean = false,
    val switchPressed: Boolean = false,
    val zoomUpHold: Boolean = false,
    val zoomUpClick: Boolean = false,
    val zoomDownHold: Boolean = false,
    val zoomDownClick: Boolean = false,
    val recordPressed: Boolean = false,
    val rawFlags: ByteArray = ByteArray(0),
    val timestampMs: Long = 0L,
) {
    val normX: Float get() = (joyX / 660f).coerceIn(-1f, 1f)
    val normY: Float get() = (joyY / 660f).coerceIn(-1f, 1f)
    val isStickDeflected: Boolean
        get() = kotlin.math.abs(joyX) > STICK_DEADZONE || kotlin.math.abs(joyY) > STICK_DEADZONE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HandleState) return false
        return joyX == other.joyX &&
            joyY == other.joyY &&
            triggerClick == other.triggerClick &&
            triggerDoubleOrHold == other.triggerDoubleOrHold &&
            switchPressed == other.switchPressed &&
            zoomUpHold == other.zoomUpHold &&
            zoomUpClick == other.zoomUpClick &&
            zoomDownHold == other.zoomDownHold &&
            zoomDownClick == other.zoomDownClick &&
            recordPressed == other.recordPressed &&
            rawFlags.contentEquals(other.rawFlags) &&
            timestampMs == other.timestampMs
    }

    override fun hashCode(): Int {
        var result = joyX
        result = 31 * result + joyY
        result = 31 * result + triggerClick.hashCode()
        result = 31 * result + triggerDoubleOrHold.hashCode()
        result = 31 * result + switchPressed.hashCode()
        result = 31 * result + zoomUpHold.hashCode()
        result = 31 * result + zoomUpClick.hashCode()
        result = 31 * result + zoomDownHold.hashCode()
        result = 31 * result + zoomDownClick.hashCode()
        result = 31 * result + recordPressed.hashCode()
        result = 31 * result + rawFlags.contentHashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }

    companion object {
        const val STICK_DEADZONE = 30
    }
}

/** Discrete physical handle events emitted on transitions. */
sealed class HandleEvent {
    data class StickMoveEnded(val durationMs: Long, val peakNormX: Float, val peakNormY: Float) : HandleEvent()
    data class FlagsChanged(val rawHex: String, val description: String) : HandleEvent()
}

/** Gimbal battery telemetry decoded from 05/06. */
data class BatteryState(
    val percent: Int,
    val cellMv: Int?,
    val charging: Boolean,
    val timestampMs: Long,
)

/** Commanded 3-axis angular velocity in degrees per second. */
data class AxisSpeed(
    val yawDps: Float = 0f,
    val pitchDps: Float = 0f,
    val rollDps: Float = 0f,
) {
    val isZero: Boolean get() = yawDps == 0f && pitchDps == 0f && rollDps == 0f

    companion object {
        val ZERO = AxisSpeed()
    }
}

/**
 * Handle-relative 3-axis target pose used for custom Home / preset moves.
 * Uses [panMotorDeg] (handle-relative, NOT drifting power-on quaternion yaw) plus
 * [pitchDeg], [rollDeg], and the [mountState] active when captured.
 */
data class GimbalPose(
    val panMotorDeg: Float,
    val pitchDeg: Float,
    val rollDeg: Float,
    val mountState: MountState = MountState.UNKNOWN,
)

/** Status of autonomous operations (re-center, move-to-pose, orientation toggle, STOP). */
sealed class OperationState {
    data object Idle : OperationState()
    data class Recentering(val pass: Int, val maxPasses: Int) : OperationState()
    data object Centered : OperationState()
    data class RecenterFailed(val reason: String) : OperationState()
    data class MovingToPose(val pass: Int, val maxPasses: Int) : OperationState()
    data object AtTargetPose : OperationState()
    data class MoveToPoseFailed(val reason: String) : OperationState()
    data class ChangingOrientation(val targetPortrait: Boolean) : OperationState()
    data object Stopped : OperationState()
    data object Cancelled : OperationState()
}

/** Snapshot of BLE/DUML transport diagnostics for UI & log export. */
data class LinkDiagnostics(
    val connectionInfo: ConnectionInfo = ConnectionInfo(),
    val rxFrames: Long = 0L,
    val txFrames: Long = 0L,
    val crcErrors: Long = 0L,
    val writeFailures: Long = 0L,
    val hardwareVersion: String? = null,
    val modelId: Int? = null,
    val battery: BatteryState? = null,
    val attitude: Attitude? = null,
    val mountState: MountState = MountState.UNKNOWN,
    val telemetryRateHz: Float = 0f,
)

/** Effective safety gate capability state reflecting verified flags + experimental toggle. */
data class SafetyCapabilities(
    val rollVerified: Boolean,
    val angleMoveVerified: Boolean,
    val orientationVerified: Boolean,
    val experimentalEnabled: Boolean,
) {
    val rollEnabled: Boolean get() = rollVerified || experimentalEnabled
    val angleMoveEnabled: Boolean get() = angleMoveVerified || experimentalEnabled
    val orientationEnabled: Boolean get() = orientationVerified || experimentalEnabled
}

/** Read-only 00/01 version query result. */
data class PingResult(
    val ok: Boolean,
    val version: String?,
    val rttMs: Long,
    val rawHex: String? = null,
    val error: String? = null,
)

/** Result of a single debug bring-up probe. */
data class ProbeResult(
    val name: String,
    val sent: Boolean,
    val acked: Boolean,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

/** Non-intrusive status/warning notice from the controller. */
enum class NoticeKind {
    INFO,
    WARNING,
    ORIENTATION_FALLBACK,
    STOPPED,
    ERROR,
}

data class GimbalNotice(
    val kind: NoticeKind,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

/** Weighted per-axis speed contribution used by the controller arbiter. */
internal data class SpeedContribution(
    val sourceId: String,
    val priority: Int,
    val yawDps: Float = 0f,
    val pitchDps: Float = 0f,
    val rollDps: Float = 0f,
    val applyUserInvert: Boolean = false,
) {
    companion object {
        const val PRIORITY_RECENTER = 50
        const val PRIORITY_MANUAL = 100
    }
}
