package com.a0soft.gphone.om7ctl.om7

import android.content.Context
import android.os.Build
import com.a0soft.gphone.om7ctl.om7.ble.BlePermissionHelper
import com.a0soft.gphone.om7ctl.om7.ble.BleTransport
import com.a0soft.gphone.om7ctl.om7.ble.Om7BleClient
import com.a0soft.gphone.om7ctl.om7.control.Attitude
import com.a0soft.gphone.om7ctl.om7.control.AxisSpeed
import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.GimbalAxis
import com.a0soft.gphone.om7ctl.om7.control.GimbalController
import com.a0soft.gphone.om7ctl.om7.control.GimbalNotice
import com.a0soft.gphone.om7ctl.om7.control.GimbalPose
import com.a0soft.gphone.om7ctl.om7.control.HandleEvent
import com.a0soft.gphone.om7ctl.om7.control.HandleState
import com.a0soft.gphone.om7ctl.om7.control.LinkDiagnostics
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.OperationState
import com.a0soft.gphone.om7ctl.om7.control.PingResult
import com.a0soft.gphone.om7ctl.om7.control.ProbeResult
import com.a0soft.gphone.om7ctl.om7.control.SafetyCapabilities
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import com.a0soft.gphone.om7ctl.om7.protocol.GimbalSafetyGate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.util.concurrent.Executors

/**
 * Single-class, UI-independent facade encapsulating all DJI Osmo Mobile 7 (OM7)
 * BLE, DUML v1 protocol, safety-gate, telemetry, and 3-axis control APIs for easy
 * reuse across different Android projects.
 *
 * ### Dependencies & Isolation
 * Pure Android SDK + `androidx.core:core-ktx` + Kotlin Coroutines only (`minSdk 28`). Zero dependency on Jetpack Compose,
 * Views, `R`, generated build-config classes, preferences, or any `Activity`/`Application` subclass. Consume directly via
 * the standalone `:om7lib` Gradle library module (or Maven artifact `io.github.samlu:om7lib`).
 *
 * ### Legal Notices & Disclaimers
 * - **Trademark Disclaimer:** DJI, OSMO, and OSMO Mobile are trademarks or registered trademarks of
 *   SZ DJI Technology Co., Ltd. and its affiliates. This library is not affiliated with, endorsed by,
 *   or sponsored by DJI.
 * - **Disclaimer of Liability:** Provided "AS IS" without warranty of any kind. You assume full
 *   responsibility for safe operation, any damage to the gimbal or mounted devices, and any voiding
 *   of the manufacturer's warranty resulting from the use of this library; the authors and contributors
 *   accept no liability.
 *
 * ### Required Permissions
 * Declare these in your `AndroidManifest.xml` (no `INTERNET`, `CAMERA`, or `RECORD_AUDIO` needed):
 * ```xml
 * <!-- Android 12+ (API 31+) -->
 * <uses-permission
 *     android:name="android.permission.BLUETOOTH_SCAN"
 *     android:usesPermissionFlags="neverForLocation" />
 * <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
 *
 * <!-- Android 9–11 (API 28–30) -->
 * <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
 * <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
 * <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30" />
 *
 * <uses-feature android:name="android.hardware.bluetooth_le" android:required="true" />
 * ```
 * At runtime, check [hasRequiredPermissions] and request [missingPermissions] before calling
 * [startScan] or [connect].
 *
 * ### Hardware & Protocol Notes
 * - **Unbonded BLE:** Works over unbonded GATT (`FFF0` / `FFF4` / `FFF5`). OS bonding is not
 *   required and may interfere with control/reconnection ([ConnectionInfo.bonded] warns if true).
 * - **Single Controller:** Only one app can control the OM7 at a time; if DJI Mimo holds a GATT
 *   link, [ConnectionInfo.sharedWithOtherApp] is `true` — prompt the user to force-stop Mimo.
 * - **Safety Gate:** Every outgoing DUML frame passes [GimbalSafetyGate] (no bypass path).
 *   Dangerous commands (`04/08`, `04/0D`, `04/11`, `04/13`, `04/39`, `04/4C`) are unconditionally
 *   rejected. Unverified opcodes (currently `04/14` angle move) require
 *   [setExperimentalCommandsEnabled] `(true)`.
 * - **Watchdog Safety:** Every continuous speed frame (`04/0C`) carries a `0.2 s` watchdog
 *   duration so the gimbal halts automatically if BLE stalls or the host process dies.
 *
 * ### Canonical Coordinate & Sign Conventions (Rear-Camera View, Facing Away)
 * | Axis | Positive (`+`) direction | Telemetry field | Resting target |
 * |---|---|---|---|
 * | [GimbalAxis.YAW] (Pan) | Pan **Right** | `panMotorDeg` (handle ref, `0°` = forward) / `yawDeg` (power-on ref) | `panMotorDeg = 0°` |
 * | [GimbalAxis.PITCH] (Tilt) | Tilt **Up** | `pitchDeg` | `0°` (level horizon) |
 * | [GimbalAxis.ROLL] (Roll) | Roll **CW** (top tilts right) | `rollDeg` | `-180°` (Landscape) / `-90°` (Portrait) |
 *
 * Hardware sign multipliers (`SIGN_YAW = -1`, `SIGN_PITCH = -1`, `SIGN_ROLL = -1`,
 * `SIGN_PAN_MOTOR = +1`) are already applied internally so callers always use the canonical
 * camera-view signs above.
 *
 * ### End-to-End Quick Start
 * ```kotlin
 * // 1. Create an Application-scoped instance so rotation does not drop BLE.
 * val om7 = Om7Gimbal.create(applicationContext, logger = myOm7Logger)
 *
 * // 2. Check runtime BLE permissions before scanning/connecting.
 * if (!Om7Gimbal.hasRequiredPermissions(activity)) {
 *     val toRequest = Om7Gimbal.missingPermissions(activity)
 *     // request via ActivityResultContracts.RequestMultiplePermissions()
 * }
 *
 * // 3. Scan & connect.
 * om7.startScan()      // call when opening your connect UI (auto-stops after 12 s)
 * om7.stopScan()       // call early if the user closes the scanner sheet before timeout
 * // Observe om7.scannedDevices (pre-sorted with FFF0 / OM7* matches first), then:
 * om7.connect(macAddress, displayName = "OM7")  // call when user picks a device (or on auto-reconnect)
 *
 * // 4. Read live 3-axis position (1 Hz authoritative 04/05 telemetry).
 * lifecycleScope.launch {
 *     om7.attitude.collect { att ->
 *         if (att != null) {
 *             val panWorld = att.yawDeg       // drifting power-on heading (-180..+180°]
 *             val panHandle = att.panMotorDeg // relative to handle (0° = straight ahead)
 *             val tilt = att.pitchDeg         // (-180..+180°]
 *             val roll = att.rollDeg          // Landscape ≈ -180°, Portrait ≈ -90°
 *         }
 *     }
 * }
 *
 * // 5. Pan / Pitch / Roll control (pick any of these styles):
 * //    a) Directional buttons (hold or short tap >= 250 ms nudge)
 * om7.pressAxisButton(GimbalAxis.YAW, +1)    // call on pointer/button DOWN to pan right (PITCH +1 = up, ROLL -1 = CCW)
 * om7.releaseAxisButton(GimbalAxis.YAW, +1)  // call on pointer/button UP (stops after 250 ms min nudge if short tap)
 * om7.cancelAxisButton(GimbalAxis.YAW)       // call on pointer CANCEL, focus loss, or view disposal (stops immediately)
 *
 * //    b) Virtual joystick (-1f..+1f, 8% deadzone, quadratic curve)
 * om7.setJoystickYawPitch(yawNorm = 0.5f, pitchNorm = -0.25f) // call on every drag/move update of the 2D thumbstick
 * om7.releaseJoystickYawPitch()  // call on finger UP, pointer CANCEL, or when the joystick view is disposed/hidden
 * om7.setJoystickRoll(rollNorm = 0.4f) // call on every drag/move update of the Roll slider/rocker
 * om7.releaseJoystickRoll()      // call on finger UP, pointer CANCEL, or when the Roll control is disposed/hidden
 *
 * //    c) Direct angular velocity in °/s (for custom PID / automation)
 * //       Call repeatedly while tracking/automating; higher priority wins per axis (manual = 100, recenter = 50).
 * om7.setSpeedSource(sourceId = "tracker", priority = 100, yawDps = 15f, pitchDps = 0f, rollDps = 0f)
 * om7.clearSpeedSource("tracker") // call when tracking stops, loses its target, pauses, or is destroyed
 *
 * //    d) One-shot actions & Emergency STOP
 * om7.recenter()              // call when user taps Re-center (closed-loop to Handle Pan 0°, Tilt 0°, Roll level)
 * om7.cancelOperation()       // call if you want to abort Re-center / orientation change / roll-90 without STOP
 * om7.toggleOrientation()     // call when user taps Portrait/Landscape toggle (sends 04/3A)
 * om7.cancelManualMotion()    // call when switching tabs/screens to zero any active button holds or joystick input
 * om7.emergencyStop()         // call on STOP button press (or Vol-Down / quit): clears queue + sends 2x zero-speed frames
 *
 * // 6. Forward Activity lifecycle (NEVER call onHostBackground during screen rotation!).
 * // onStart():  om7.onHostForeground()                            // cancels 5 s pause timer or auto-reconnects
 * // onStop():   if (!isChangingConfigurations) om7.onHostBackground() // stops motion & disconnects after 5 s grace
 *
 * // 7. Disconnect cleanly on quit / teardown.
 * om7.disconnect(forget = false)      // call on user Disconnect button or Back quit (async; keeps saved MAC)
 * om7.disconnectSync(forget = false)  // call in finishing onDestroy() / onTaskRemoved() (blocks until GATT closes)
 * om7.close()                         // call once when the owning Application/test scope is permanently destroyed
 * ```
 */
class Om7Gimbal private constructor(
    private val transport: BleTransport,
    private val controller: GimbalController,
    private val ownedDispatcher: ExecutorCoroutineDispatcher? = null,
) : Closeable {

    // ------------------------------------------------------------------ reactive state

    /**
     * Current BLE link state (`IDLE`, `SCANNING`, `CONNECTING`, `SETTING_UP`, `CONNECTED`,
     * `DISCONNECTED`, `ERROR`), target MAC/name, negotiated MTU, conflict flags (`bonded`,
     * `sharedWithOtherApp`), adapter-off flag, and reconnect attempt counter.
     */
    val connectionInfo: StateFlow<ConnectionInfo> get() = controller.connectionInfo

    /**
     * Deduplicated BLE scan results ranked with `FFF0` service / `OM7*` name matches first,
     * then strongest RSSI (`dBm`). Updated continuously while [startScan] is active.
     */
    val scannedDevices: StateFlow<List<ScannedDevice>> get() = controller.scannedDevices

    /**
     * Authoritative 3-axis gimbal attitude decoded from `04/05` (**~1.0 Hz**), or `null` before
     * the first valid packet arrives:
     * - [Attitude.yawDeg]: power-on heading reference in `(-180, +180]` (may drift over time).
     * - [Attitude.panMotorDeg]: pan joint angle relative to the handle (`0°` = straight ahead);
     *   prefer this for centering/heading relative to the grip.
     * - [Attitude.pitchDeg]: tilt angle in `(-180, +180]`.
     * - [Attitude.rollDeg]: roll angle in `(-180, +180]` (Landscape `≈ ±180°`, Portrait `≈ -90°`).
     * - [Attitude.isAsleepOrFolded]: `true` when `limitFlags & 0x80 != 0`.
     * - [Attitude.gimbalLockRegion]: `true` when `|pitch| >= 89°` (yaw/roll held at last good).
     */
    val attitude: StateFlow<Attitude?> get() = controller.attitude

    /**
     * Fast mount orientation decoded from `04/27` (**~10 Hz**): `PORTRAIT`, `LANDSCAPE`,
     * `STANDBY` (exact signatures `00 00 11 00 01` legacy and `00 84 00 00 21` observed on OM7 `0x6A`), or `UNKNOWN`.
     */
    val mountState: StateFlow<MountState> get() = controller.mountState

    /**
     * Live physical OM7 handle thumbstick & button state decoded from `04/57` (**~18.4 Hz**).
     * Use [HandleState.normX] / [HandleState.normY] (`-1f..+1f`) and [HandleState.isStickDeflected]
     * for instant UI feedback while numeric degrees stay anchored to the `1 Hz` [attitude] flow.
     */
    val handleState: StateFlow<HandleState> get() = controller.handleState

    /**
     * Discrete edge events from the physical handle (`StickMoveEnded` summary with duration and
     * peak deflection, and `FlagsChanged` for button/zoom/record transitions).
     */
    val handleEvents: SharedFlow<HandleEvent> get() = controller.handleEvents

    /** Battery percentage (`0..100`), cell voltage (`mV`), and charging flag from `05/06` (~1.8 Hz). */
    val battery: StateFlow<BatteryState?> get() = controller.battery

    /** Hardware model ID byte from `04/1C` (`0x6A` = OM7, `0x47` = OM6), or `null` if unseen. */
    val modelId: StateFlow<Int?> get() = controller.modelId

    /** ASCII hardware version string returned by [pingVersion] (e.g., `"GB98W"`), or `null`. */
    val hardwareVersion: StateFlow<String?> get() = controller.hardwareVersion

    /** Measured incoming `04/05` attitude packet rate in Hz (typically `~1.0f` on OM7). */
    val telemetryRateHz: StateFlow<Float> get() = controller.telemetryRateHz

    /** `true` when folded/asleep (`04/05` `limitFlags & 0x80`) or in `STANDBY` (`04/27`). Motion commands are ignored while `true`. */
    val isGimbalAsleep: StateFlow<Boolean> get() = controller.isGimbalAsleep

    /**
     * `true` while the user is deflecting the physical OM7 handle joystick (`|joyX| > 30 || |joyY| > 30`),
     * plus a `300 ms` release hold (auto-clears after `500 ms` if `04/57` stops arriving).
     * While `true`, app-driven Yaw and Pitch commands are suppressed so software never fights the user.
     */
    val isPhysicalStickActive: StateFlow<Boolean> get() = controller.isPhysicalStickActive

    /** Latest smoothed 3-axis angular velocity actually sent by the 25 Hz control loop (°/s). */
    val commandedSpeed: StateFlow<AxisSpeed> get() = controller.commandedSpeed

    /** Current state of autonomous operations (`Idle`, `Recentering`, `Centered`, `RecenterFailed`, `MovingToPose`, `AtTargetPose`, `MoveToPoseFailed`, `ChangingOrientation`, `Stopped`, `Cancelled`). */
    val operationState: StateFlow<OperationState> get() = controller.operationState

    /** Whether unverified/experimental DUML opcodes (e.g., `04/14`) are currently allowed by [GimbalSafetyGate]. Always defaults to `false` on launch. */
    val experimentalCommandsEnabled: StateFlow<Boolean> get() = controller.experimentalEnabled

    /** Current allow-list verification flags combined with [experimentalCommandsEnabled] so UI can enable/disable gated controls cleanly. */
    val safetyCapabilities: StateFlow<SafetyCapabilities> get() = controller.safetyCapabilities

    /** Most recent controller warning/status notice (e.g., `ORIENTATION_FALLBACK`), or `null`. Dismiss via [clearNotice]. */
    val lastNotice: StateFlow<GimbalNotice?> get() = controller.lastNotice

    /** Returns a point-in-time snapshot of BLE/DUML counters (rx/tx/CRC/write failures), MTU, firmware/model ID, battery, and attitude for diagnostics or export. */
    fun diagnostics(): LinkDiagnostics = controller.diagnosticsSnapshot()

    // ------------------------------------------------------------------ BLE & lifecycle

    /**
     * Starts a low-latency BLE scan for up to [durationMs] (default `12 s`).
     * Requires [hasRequiredPermissions] to be `true` and the Bluetooth adapter to be enabled.
     * Results stream into [scannedDevices], ranked with `FFF0` / `OM7*` devices first.
     */
    fun startScan(durationMs: Long = BleTransport.DEFAULT_SCAN_DURATION_MS) =
        transport.startScan(durationMs)

    /**
     * Stops an active BLE scan early. Call when the user dismisses your scanner UI before the
     * timeout expires or right before starting a different action. Safe to call when not scanning.
     */
    fun stopScan() = transport.stopScan()

    /**
     * Connects to the OM7 at BLE MAC [address] over unbonded GATT (`FFF0`/`FFF4`/`FFF5`).
     * Stops any active scan, requests `MTU = 247` (with `2 s` fallback to `MTU = 23`),
     * discovers services once, and subscribes to `FFF4` notifications.
     *
     * Check [connectionInfo] for `ConnectionState.CONNECTED` (and warnings if another app
     * such as DJI Mimo already holds the link, or if the device is OS-bonded).
     *
     * @param address Bluetooth LE MAC address (e.g. `"AA:BB:CC:11:22:33"`).
     * @param name Optional friendly display name fallback shown in [ConnectionInfo.name].
     */
    fun connect(address: String, name: String? = null) = transport.connect(address, name)

    /**
     * Asynchronously cancels active operations/manual motion, sends a zero-speed `04/0C` frame
     * if connected, and cleanly closes the GATT link. Stops auto-reconnect until the next
     * explicit [connect] call (because user-initiated disconnect sets `userDisconnected = true`).
     *
     * @param forget If `true`, also clears the remembered target address/name in the transport.
     *   If `false`, retains them for quick reconnect later.
     */
    fun disconnect(forget: Boolean = false) {
        controller.prepareDisconnect()
        transport.disconnect(forget)
    }

    /**
     * Blocking variant of [disconnect] for process teardown paths (`Activity.onDestroy()` when
     * `isFinishing && !isChangingConfigurations`, or `Service.onTaskRemoved()`).
     * Sends a zero-speed `04/0C` frame if connected, then waits up to [timeoutMs] for GATT
     * `disconnect()` + `close()` to finish on the BLE thread before returning.
     *
     * @param forget If `true`, clears the remembered target address/name.
     * @param timeoutMs Maximum wait time in milliseconds (default `500 ms`).
     */
    fun disconnectSync(forget: Boolean = false, timeoutMs: Long = 500L) {
        controller.prepareDisconnect()
        transport.disconnectSync(forget, timeoutMs)
    }

    /**
     * Notifies the gimbal manager that the host UI returned to the foreground (call from
     * `Activity.onStart()`). Cancels any pending `5 s` background disconnect timer so quick
     * switches stay live, or auto-reconnects to the remembered OM7 if previously paused/closed.
     */
    fun onHostForeground() = controller.onHostForeground()

    /**
     * Notifies the gimbal manager that the host UI moved to the background.
     * **Call from `Activity.onStop()` ONLY when `!isChangingConfigurations`** — screen rotation
     * while clamped in the OM7 must NOT cancel Re-center/Orientation jobs or drop BLE.
     *
     * Immediately stops motor motion and cancels autonomous operations, then waits a `5 s`
     * grace period before cleanly disconnecting GATT (retaining the saved MAC for auto-reconnect
     * when [onHostForeground] is called again).
     */
    fun onHostBackground() = controller.onHostBackground()

    /**
     * Forwards Android `BluetoothAdapter.ACTION_STATE_CHANGED` updates.
     * When [enabled] is `false`, cancels motion/operations and treats the adapter off as link loss.
     * When `true`, resumes auto-reconnect if previously connected and not user-disconnected.
     */
    fun onBluetoothStateChanged(enabled: Boolean) {
        if (!enabled) {
            controller.cancelOperation()
            controller.cancelManualMotion()
        }
        transport.onBluetoothStateChanged(enabled)
    }

    /**
     * Call when required runtime BLE permissions are denied or revoked.
     * Cancels motion/operations, closes GATT, and sets `ConnectionState.ERROR`.
     */
    fun onPermissionsRevoked() {
        controller.cancelOperation()
        controller.cancelManualMotion()
        transport.onPermissionsRevoked()
    }

    // ------------------------------------------------------------------ diagnostics & bring-up

    /**
     * Sends a read-only `00/01` version query (ACK requested, `1 s` timeout) and returns
     * the hardware ID string (e.g., `"GB98W"`) and round-trip latency in [PingResult].
     * Also updates [hardwareVersion] on success.
     */
    suspend fun pingVersion(): PingResult = controller.pingVersion()

    /**
     * Debug bring-up probe for Roll (`04/0C` bytes 2–3). Clamped to safe limits
     * (`<= 10°/s`, `<= 600 ms`) and gated by [GimbalSafetyGate].
     */
    suspend fun probeRoll(dps: Float, durationMs: Long): ProbeResult =
        controller.probeRoll(dps, durationMs)

    /**
     * Debug bring-up probe for Portrait/Landscape orientation (`04/3A`: `900` = Portrait,
     * `0` = Landscape). Sends with ACK (`1 s` timeout) and returns raw reply bytes.
     */
    suspend fun probeOrientation(portrait: Boolean): ProbeResult =
        controller.probeOrientation(portrait)

    /**
     * Debug bring-up probe for `04/14` angle move.
     * **Note:** Unverified/experimental on OM7 (`GB98W` returns no ACK and ignores it);
     * requires [setExperimentalCommandsEnabled] `(true)` unless `angleMoveVerified` is set.
     *
     * @param yawDeg Target yaw delta/angle in degrees (`-180..+180`).
     * @param rollDeg Target roll delta/angle in degrees (`-180..+180`).
     * @param pitchDeg Target pitch delta/angle in degrees (`-180..+180`).
     * @param relative `true` for mode `0x04` (relative), `false` for mode `0x05` (absolute).
     * @param durationS Move duration in seconds (default `0.6 s`).
     */
    suspend fun probeAngleMove(
        yawDeg: Float,
        rollDeg: Float,
        pitchDeg: Float,
        relative: Boolean = true,
        durationS: Float = 0.6f,
    ): ProbeResult = controller.probeAngleMove(yawDeg, rollDeg, pitchDeg, relative, durationS)

    // ------------------------------------------------------------------ 3-axis control

    /**
     * Starts moving [axis] in [direction] at the configured max speed ([setMaxSpeedDps]),
     * smoothed through the 25 Hz accel/jerk-limited `MotionShaper` (`04/0C` with `0.2 s` watchdog).
     * Cancels any running autonomous operation ([recenter], [setOrientation]).
     *
     * Typical mapping (rear-camera view, before any [setAxisInvert] toggles):
     * - `pressAxisButton(GimbalAxis.YAW, -1)` → Pan **Left**; `+1` → Pan **Right**
     * - `pressAxisButton(GimbalAxis.PITCH, -1)` → Tilt **Down**; `+1` → Tilt **Up**
     * - `pressAxisButton(GimbalAxis.ROLL, -1)` → Roll **CCW**; `+1` → Roll **CW**
     *
     * Pair with [releaseAxisButton] on pointer up and [cancelAxisButton] on pointer cancel /
     * widget disposal so motion can never get stuck.
     *
     * @param axis Target gimbal axis ([GimbalAxis.YAW], [GimbalAxis.PITCH], or [GimbalAxis.ROLL]).
     * @param direction Sign only (`< 0` = negative, `> 0` = positive, `0` = no-op).
     */
    fun pressAxisButton(axis: GimbalAxis, direction: Int) =
        controller.pressAxisButton(axis, direction)

    /**
     * Releases a button hold started by [pressAxisButton].
     * If the press lasted `< 250 ms` (short tap), motion continues until `250 ms` after press
     * to deliver a predictable minimum step nudge, then ramps smoothly to zero. That continuation
     * is immediately cancelled on [cancelAxisButton], opposite-direction press, joystick input,
     * physical handle stick deflection, [cancelManualMotion], disconnect, or [emergencyStop].
     */
    fun releaseAxisButton(axis: GimbalAxis, direction: Int) =
        controller.releaseAxisButton(axis, direction)

    /**
     * Immediately zeroes [axis] button motion, bypassing the `250 ms` minimum-nudge window.
     * Always call this on pointer cancel, focus loss, or composable/view disposal.
     */
    fun cancelAxisButton(axis: GimbalAxis) = controller.cancelAxisButton(axis)

    /**
     * Commands continuous Pan (`yaw`) and Tilt (`pitch`) velocity from a 2D virtual thumbstick.
     * Applies an `8%` deadzone and quadratic response curve (`sign(v) * v²`), scaled by
     * [setMaxSpeedDps] (canonical signs: `+yawNorm` = Right, `+pitchNorm` = Up).
     * Cancels autonomous operations and any active button minimum-nudge continuation.
     *
     * Always call [releaseJoystickYawPitch] on pointer up/cancel or disposal.
     *
     * @param yawNorm Normalized horizontal input clamped to `-1f..+1f`.
     * @param pitchNorm Normalized vertical input clamped to `-1f..+1f`.
     */
    fun setJoystickYawPitch(yawNorm: Float, pitchNorm: Float) =
        controller.setJoystickYawPitch(yawNorm, pitchNorm)

    /**
     * Commands continuous Roll velocity from a 1D spring-return rocker/slider.
     * Applies the same `8%` deadzone and quadratic curve scaled by [setMaxSpeedDps]
     * (`-1f` = CCW, `+1f` = CW). Can run simultaneously with [setJoystickYawPitch].
     *
     * Always call [releaseJoystickRoll] on pointer up/cancel or disposal.
     *
     * @param rollNorm Normalized roll input clamped to `-1f..+1f`.
     */
    fun setJoystickRoll(rollNorm: Float) = controller.setJoystickRoll(rollNorm)

    /**
     * Immediately zeroes the virtual Yaw/Pitch joystick speed source.
     * Call on finger UP, pointer CANCEL, focus loss, or when the thumbstick widget leaves
     * composition/screen so the gimbal does not keep spinning after touch ends.
     */
    fun releaseJoystickYawPitch() = controller.releaseJoystickYawPitch()

    /**
     * Immediately zeroes the virtual Roll rocker speed source.
     * Call on finger UP, pointer CANCEL, focus loss, or when the Roll slider/rocker leaves
     * composition/screen so the gimbal does not keep rolling after touch ends.
     */
    fun releaseJoystickRoll() = controller.releaseJoystickRoll()

    /**
     * Registers or updates a custom per-axis speed source in the 25 Hz priority arbiter.
     * Arbitration is per axis independently: the highest-priority non-zero source wins, and
     * equal-priority sources on the same axis are summed then clamped to [setMaxSpeedDps]
     * (and hard-clamped to `±120°/s` in `GimbalCommands` / [GimbalSafetyGate]).
     *
     * Built-in priority tiers:
     * - Manual controls (buttons / virtual joystick): `100`
     * - Autonomous [recenter] / [rotateRoll90]: `50`
     *
     * Passing `0f` for all three axes removes [sourceId]. Always call [clearSpeedSource] when done.
     *
     * @param sourceId Unique identifier for your speed source (e.g. `"my_tracker"`).
     * @param priority Arbitration priority (higher wins per axis).
     * @param yawDps Desired pan speed in °/s (`+` = Right).
     * @param pitchDps Desired tilt speed in °/s (`+` = Up).
     * @param rollDps Desired roll speed in °/s (`+` = CW).
     */
    fun setSpeedSource(sourceId: String, priority: Int, yawDps: Float, pitchDps: Float, rollDps: Float) =
        controller.setSpeedSource(sourceId, priority, yawDps, pitchDps, rollDps)

    /**
     * Removes a custom speed source previously registered with [setSpeedSource].
     * Call when your tracker/automation pauses, loses its target, finishes, or is destroyed
     * so stale velocity is never left active in the 25 Hz arbiter.
     */
    fun clearSpeedSource(sourceId: String) = controller.clearSpeedSource(sourceId)

    /**
     * Immediately zeroes all manual button holds/nudges and virtual joystick velocity.
     * Safe to call on tab switches, screen navigation, or pointer-cancel cleanup.
     */
    fun cancelManualMotion() = controller.cancelManualMotion()

    /**
     * Runs closed-loop per-axis Re-center over `04/0C` (since OM7 ignores `04/14` angle move).
     *
     * Target 3-axis position (convergence tolerance `±2.0°` per axis):
     * - **Pan (Yaw):** `panMotorDeg = 0.0°` (straight ahead of the handle; falls back to
     *   `yawDeg = 0°` only if `panMotorDeg` is unavailable).
     * - **Tilt (Pitch):** `pitchDeg = 0.0°` (level horizon).
     * - **Roll:** `-180.0°` in Landscape or `-90.0°` in Portrait (selected from [mountState] so
     *   it levels without flipping orientation).
     *
     * Drives up to `6` passes (`20 s` overall timeout) with independent per-axis stop times and
     * proportional speed (`8..40°/s`). Aborts immediately on [emergencyStop], manual input,
     * physical handle stick deflection, [cancelOperation], or [onHostBackground].
     * Observe progress in [operationState].
     */
    fun recenter() = controller.recenter()

    /**
     * Captures the current handle-relative 3-axis position (`panMotorDeg`, `pitchDeg`,
     * `rollDeg`, `mountState`) for saving as a custom Home or preset target.
     * Call when the user taps **Set Home** (or a Save Preset button). Returns `null` if
     * `04/05` attitude or `panMotorDeg` has not been received yet.
     */
    fun capturePose(): GimbalPose? = controller.capturePose()

    /**
     * Runs closed-loop per-axis control over `04/0C` toward a saved handle-relative [pose]
     * (reusing the same `±2.0°`, `6`-pass, `20 s` loop as [recenter]).
     * Call when the user taps **Go Home** (or recalls a saved preset). If saved and current mount
     * orientations differ (Portrait vs Landscape), automatically switches orientation via `04/3A`
     * first (surviving phone rotation when this instance is Application-scoped), waits to settle,
     * and then moves to the target angles; if `04/3A` is ignored/unavailable, aborts cleanly and
     * posts `NoticeKind.ORIENTATION_FALLBACK` to [lastNotice].
     * Aborts immediately on [emergencyStop], manual input, physical handle stick deflection,
     * [cancelOperation], or [onHostBackground]. Observe progress in [operationState].
     */
    fun moveToPose(pose: GimbalPose) = controller.moveToPose(pose)

    /**
     * Cancels any active autonomous operation ([recenter], [moveToPose], [setOrientation],
     * [rotateRoll90]) without clearing manual inputs or triggering the `STOP` state banner.
     * Call when the user presses a Cancel button or your workflow needs to abort an auto move.
     */
    fun cancelOperation() = controller.cancelOperation()

    /**
     * Toggles between Portrait and Landscape via `04/3A` based on current [mountState]
     * (falls back to checking [attitude] roll if mount state is unknown).
     * Keep BLE alive across the resulting phone screen rotation by ignoring
     * `isChangingConfigurations == true` in `Activity.onStop()`.
     */
    fun toggleOrientation() = controller.toggleOrientation()

    /**
     * Requests an explicit mount orientation via `04/3A` (`900` = Portrait, `0` = Landscape)
     * with ACK (`1 s` timeout), then monitors `04/27` / `04/05` roll for `2 s`.
     * If the gimbal ignores `04/3A`, posts `NoticeKind.ORIENTATION_FALLBACK` to [lastNotice].
     */
    fun setOrientation(portrait: Boolean) = controller.setOrientation(portrait)

    /**
     * Software fallback that drives Roll at `±30°/s` for `3 s` (`≈ 90°`) when `04/3A` is
     * unavailable or ignored.
     *
     * @param clockwise `true` for CW (`+30°/s`), `false` for CCW (`-30°/s`).
     */
    fun rotateRoll90(clockwise: Boolean) = controller.rotateRoll90(clockwise)

    /**
     * Highest-priority emergency stop. Cancels all autonomous jobs, clears all manual/custom
     * speed sources, resets motion shapers, clears pending BLE writes, and dispatches **two**
     * ordinary zero-speed `04/0C` watchdog frames (`duration = 0.2 s`) `40 ms` apart (neither
     * coalesced; preempts any stalled write after `200 ms`). Passes through [GimbalSafetyGate]
     * with no bypass path.
     */
    fun emergencyStop() = controller.emergencyStop()

    /**
     * Clears the current [lastNotice] banner/alert.
     * Call when the user taps Dismiss/Close on the notice UI (or after showing a one-shot toast).
     */
    fun clearNotice() = controller.clearNotice()

    // ------------------------------------------------------------------ runtime config

    /**
     * Sets the user speed cap in degrees/second applied to buttons, virtual joystick, and
     * arbiter output. Clamped internally to `5°/s .. 120°/s` (default `40°/s`, matching
     * `SpeedPreset.MEDIUM`). Hardware hard limit in [GimbalSafetyGate] is always `±120°/s`.
     */
    fun setMaxSpeedDps(dps: Float) = controller.setMaxSpeedDps(dps)

    /**
     * Configures per-axis direction inversion for user-facing controls (e.g., when mounting the
     * phone facing yourself for vlogging instead of facing away).
     */
    fun setAxisInvert(yaw: Boolean, pitch: Boolean, roll: Boolean) =
        controller.setAxisInvert(yaw, pitch, roll)

    /**
     * Enables or disables automatic backoff reconnection (`1 s → 2 s → 3 s → 5 s → 10 s → 30 s → 60 s`,
     * capped at `10 min`) on unexpected link drops.
     */
    fun setAutoReconnect(enabled: Boolean) = transport.setAutoReconnect(enabled)

    /**
     * Enables or disables unverified/experimental allow-list entries (currently `04/14` angle move)
     * in [GimbalSafetyGate]. Never unblocks explicitly forbidden opcodes (`04/08`, `04/0D`,
     * `04/11`, `04/13`, `04/39`, `04/4C`). Default is `false` on every launch.
     */
    fun setExperimentalCommandsEnabled(enabled: Boolean) =
        controller.setExperimentalCommandsEnabled(enabled)

    /**
     * Permanently closes the controller, BLE transport, and owned tick executor thread.
     * Call only when the owning scope (e.g., `Application` or test) is finished with this instance.
     */
    override fun close() {
        controller.close()
        transport.close()
        ownedDispatcher?.close()
    }

    companion object {
        /**
         * Returns the runtime Android BLE permissions required for [sdkInt]:
         * - API 31+ (Android 12+): `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`
         * - API 28–30 (Android 9–11): `ACCESS_FINE_LOCATION`
         */
        fun requiredPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
            BlePermissionHelper.requiredPermissions(sdkInt)

        /** Returns the subset of [requiredPermissions] not yet granted to [context]. */
        fun missingPermissions(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
            BlePermissionHelper.missingPermissions(context, sdkInt)

        /** Returns `true` if all [requiredPermissions] are currently granted to [context]. */
        fun hasRequiredPermissions(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
            BlePermissionHelper.hasRequiredPermissions(context, sdkInt)

        /**
         * Deduplicates [devices] by MAC address and sorts with `FFF0` service matches and
         * `OM7*` / `Osmo*` / `DJI*` names first, then strongest RSSI (`dBm`).
         */
        fun rankScanResults(devices: List<ScannedDevice>): List<ScannedDevice> =
            BlePermissionHelper.rankScanResults(devices)

        /**
         * Production factory creating an Android BLE-backed [Om7Gimbal] with its own
         * daemon `"om7-tick"` executor and dedicated `"om7-ble"` `HandlerThread`.
         *
         * @param context Any context (`applicationContext` is retained internally to avoid leaks).
         * @param logger Optional pluggable logging sink (defaults to [Om7Logger.NO_OP]).
         * @param safetyGate Optional custom [GimbalSafetyGate] (defaults to verified OM7 allow-list).
         */
        fun create(
            context: Context,
            logger: Om7Logger = Om7Logger.NO_OP,
            safetyGate: GimbalSafetyGate = GimbalSafetyGate(),
        ): Om7Gimbal {
            val transport = Om7BleClient(context.applicationContext, logger)
            val dispatcher = Executors.newSingleThreadExecutor { r ->
                Thread(r, "om7-tick").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            val controller = GimbalController(
                transport = transport,
                safetyGate = safetyGate,
                logger = logger,
                tickDispatcher = dispatcher,
            )
            return Om7Gimbal(transport, controller, ownedDispatcher = dispatcher)
        }

        /**
         * Test / custom-transport factory for deterministic JVM verification using a fake
         * [BleTransport], coroutine [tickDispatcher], and controllable clock [nowMs].
         */
        fun createForTransport(
            transport: BleTransport,
            tickDispatcher: CoroutineDispatcher,
            logger: Om7Logger = Om7Logger.NO_OP,
            safetyGate: GimbalSafetyGate = GimbalSafetyGate(),
            nowMs: () -> Long = { System.currentTimeMillis() },
        ): Om7Gimbal {
            val controller = GimbalController(
                transport = transport,
                safetyGate = safetyGate,
                logger = logger,
                tickDispatcher = tickDispatcher,
                nowMs = nowMs,
            )
            return Om7Gimbal(transport, controller, ownedDispatcher = null)
        }
    }
}
