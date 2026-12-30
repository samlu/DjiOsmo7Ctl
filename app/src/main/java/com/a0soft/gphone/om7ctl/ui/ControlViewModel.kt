package com.a0soft.gphone.om7ctl.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.a0soft.gphone.om7ctl.log.AppLogger
import com.a0soft.gphone.om7ctl.log.DeviceInfoCollector
import com.a0soft.gphone.om7ctl.log.LogEntry
import com.a0soft.gphone.om7ctl.log.LogLevel
import com.a0soft.gphone.om7ctl.log.LogSubsystem
import com.a0soft.gphone.om7ctl.om7.Om7Gimbal
import com.a0soft.gphone.om7ctl.om7.control.Attitude
import com.a0soft.gphone.om7ctl.om7.control.AxisSpeed
import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.GimbalAxis
import com.a0soft.gphone.om7ctl.om7.control.GimbalNotice
import com.a0soft.gphone.om7ctl.om7.control.GimbalPose
import com.a0soft.gphone.om7ctl.om7.control.HandleState
import com.a0soft.gphone.om7ctl.om7.control.LinkDiagnostics
import com.a0soft.gphone.om7ctl.om7.control.MountState
import com.a0soft.gphone.om7ctl.om7.control.OperationState
import com.a0soft.gphone.om7ctl.om7.control.PingResult
import com.a0soft.gphone.om7ctl.om7.control.ProbeResult
import com.a0soft.gphone.om7ctl.om7.control.SafetyCapabilities
import com.a0soft.gphone.om7ctl.om7.control.ScannedDevice
import com.a0soft.gphone.om7ctl.om7.control.SpeedPreset
import com.a0soft.gphone.om7ctl.prefs.AppPreferences
import com.a0soft.gphone.om7ctl.prefs.UserSettings
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

enum class ControlTab { BUTTONS, JOYSTICK }

enum class LogSeverityFilter { ALL, INFO, WARN, ERROR }

data class ExportEmailPayload(
    val zipFile: File,
    val subject: String,
    val body: String,
)

data class ControlUiState(
    val connectionInfo: ConnectionInfo = ConnectionInfo(),
    val scannedDevices: List<ScannedDevice> = emptyList(),
    val attitude: Attitude? = null,
    val mountState: MountState = MountState.UNKNOWN,
    val handleState: HandleState = HandleState(),
    val battery: BatteryState? = null,
    val telemetryRateHz: Float = 0f,
    val isAsleep: Boolean = false,
    val isPhysicalStickActive: Boolean = false,
    val commandedSpeed: AxisSpeed = AxisSpeed.ZERO,
    val operationState: OperationState = OperationState.Idle,
    val safetyCapabilities: SafetyCapabilities = SafetyCapabilities(
        rollVerified = false,
        angleMoveVerified = false,
        orientationVerified = false,
        experimentalEnabled = false,
    ),
    val lastNotice: GimbalNotice? = null,
    val settings: UserSettings = UserSettings(),
    val activeTab: ControlTab = ControlTab.BUTTONS,
    val pingResult: PingResult? = null,
    val isPinging: Boolean = false,
    val probeResults: List<ProbeResult> = emptyList(),
    val isProbing: Boolean = false,
    val diagnostics: LinkDiagnostics = LinkDiagnostics(),
    val logSeverityFilter: LogSeverityFilter = LogSeverityFilter.ALL,
    val logSubsystemFilters: Set<LogSubsystem> = LogSubsystem.entries.toSet(),
) {
    val controlsEnabled: Boolean get() = connectionInfo.isConnected && !isAsleep
    val rollControlsEnabled: Boolean get() = controlsEnabled && safetyCapabilities.rollEnabled
    val orientationControlsEnabled: Boolean get() = controlsEnabled && safetyCapabilities.orientationEnabled
    val isActiveOperation: Boolean
        get() = operationState is OperationState.Recentering ||
            operationState is OperationState.MovingToPose ||
            operationState is OperationState.ChangingOrientation
    val stopEnabled: Boolean
        get() = controlsEnabled && (!commandedSpeed.isZero || isActiveOperation)
}

class ControlViewModel(
    private val gimbal: Om7Gimbal,
    private val preferences: AppPreferences,
    private val appInfo: DeviceInfoCollector.AppInfo,
    private val logsSource: StateFlow<List<LogEntry>> = AppLogger.logsFlow,
    private val deviceMetaProvider: () -> DeviceInfoCollector.DeviceMeta = { DeviceInfoCollector.currentDeviceMeta() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(ControlUiState())
    val uiState: StateFlow<ControlUiState> = _uiState.asStateFlow()

    private val _exportEvents = MutableSharedFlow<ExportEmailPayload?>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val exportEvents: SharedFlow<ExportEmailPayload?> = _exportEvents.asSharedFlow()

    private val _severityFilter = MutableStateFlow(LogSeverityFilter.ALL)
    private val _subsystemFilters = MutableStateFlow(LogSubsystem.entries.toSet())

    val filteredLogs: StateFlow<List<LogEntry>> = combine(
        logsSource,
        _severityFilter,
        _subsystemFilters,
    ) { entries, severity, subsystems ->
        entries.filter { entry ->
            val levelOk = when (severity) {
                LogSeverityFilter.ALL -> true
                LogSeverityFilter.INFO -> entry.level.ordinal >= LogLevel.INFO.ordinal
                LogSeverityFilter.WARN -> entry.level.ordinal >= LogLevel.WARN.ordinal
                LogSeverityFilter.ERROR -> entry.level == LogLevel.ERROR
            }
            levelOk && entry.subsystem in subsystems
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    init {
        viewModelScope.launch {
            gimbal.connectionInfo.collect { info ->
                _uiState.update { it.copy(connectionInfo = info, diagnostics = gimbal.diagnostics()) }
            }
        }
        viewModelScope.launch {
            gimbal.scannedDevices.collect { devices ->
                _uiState.update { it.copy(scannedDevices = devices) }
            }
        }
        viewModelScope.launch {
            gimbal.attitude.collect { att ->
                _uiState.update { it.copy(attitude = att, diagnostics = gimbal.diagnostics()) }
            }
        }
        viewModelScope.launch {
            gimbal.mountState.collect { mount ->
                _uiState.update { it.copy(mountState = mount) }
            }
        }
        viewModelScope.launch {
            // Suppress idle 18.4 Hz timestamp-only churn so Compose does not recompose 18x/s at rest.
            gimbal.handleState
                .distinctUntilChanged { a, b ->
                    a.joyX == b.joyX &&
                        a.joyY == b.joyY &&
                        a.rawFlags.contentEquals(b.rawFlags)
                }
                .collect { handle ->
                    _uiState.update { it.copy(handleState = handle) }
                }
        }
        viewModelScope.launch {
            gimbal.battery.collect { batt ->
                _uiState.update { it.copy(battery = batt) }
            }
        }
        viewModelScope.launch {
            gimbal.telemetryRateHz.collect { hz ->
                _uiState.update { it.copy(telemetryRateHz = hz) }
            }
        }
        viewModelScope.launch {
            gimbal.isGimbalAsleep.collect { asleep ->
                _uiState.update { it.copy(isAsleep = asleep) }
            }
        }
        viewModelScope.launch {
            gimbal.isPhysicalStickActive.collect { active ->
                _uiState.update { it.copy(isPhysicalStickActive = active) }
            }
        }
        viewModelScope.launch {
            gimbal.commandedSpeed.collect { speed ->
                _uiState.update { it.copy(commandedSpeed = speed) }
            }
        }
        viewModelScope.launch {
            gimbal.operationState.collect { op ->
                _uiState.update { it.copy(operationState = op) }
            }
        }
        viewModelScope.launch {
            gimbal.safetyCapabilities.collect { caps ->
                _uiState.update { it.copy(safetyCapabilities = caps) }
            }
        }
        viewModelScope.launch {
            gimbal.lastNotice.collect { notice ->
                _uiState.update { it.copy(lastNotice = notice) }
            }
        }
        viewModelScope.launch {
            var prevMaxSpeed: Float? = null
            var prevInvert: Triple<Boolean, Boolean, Boolean>? = null
            var prevAutoReconnect: Boolean? = null
            preferences.settingsFlow.collect { s ->
                if (prevMaxSpeed != s.maxSpeedDps) {
                    prevMaxSpeed = s.maxSpeedDps
                    gimbal.setMaxSpeedDps(s.maxSpeedDps)
                }
                val inv = Triple(s.invertYaw, s.invertPitch, s.invertRoll)
                if (prevInvert != inv) {
                    prevInvert = inv
                    gimbal.setAxisInvert(s.invertYaw, s.invertPitch, s.invertRoll)
                }
                if (prevAutoReconnect != s.autoReconnect) {
                    prevAutoReconnect = s.autoReconnect
                    gimbal.setAutoReconnect(s.autoReconnect)
                }
                val restoredTab = ControlTab.entries.firstOrNull { it.name == s.activeControlTab }
                    ?: ControlTab.BUTTONS
                _uiState.update { it.copy(settings = s, activeTab = restoredTab) }
            }
        }
    }

    // ------------------------------------------------------------------ BLE actions

    fun startScan() = gimbal.startScan()
    fun stopScan() = gimbal.stopScan()

    fun connect(address: String, name: String?) {
        gimbal.connect(address, name)
        viewModelScope.launch { preferences.saveLastDevice(address, name) }
    }

    fun disconnect() = gimbal.disconnect(forget = false)

    fun forgetDevice() {
        gimbal.disconnect(forget = true)
        viewModelScope.launch { preferences.saveLastDevice(null, null) }
    }

    fun pingVersion() {
        if (_uiState.value.isPinging) return
        _uiState.update { it.copy(isPinging = true, pingResult = null) }
        viewModelScope.launch {
            val res = gimbal.pingVersion()
            _uiState.update { it.copy(isPinging = false, pingResult = res, diagnostics = gimbal.diagnostics()) }
        }
    }

    // ------------------------------------------------------------------ control actions

    fun selectControlTab(tab: ControlTab) {
        if (_uiState.value.activeTab != tab) {
            // Switching tabs immediately cancels any active manual hold/nudge or joystick input.
            gimbal.cancelManualMotion()
            _uiState.update { it.copy(activeTab = tab) }
            viewModelScope.launch { preferences.setActiveControlTab(tab.name) }
        }
    }

    fun pressAxisButton(axis: GimbalAxis, direction: Int) = gimbal.pressAxisButton(axis, direction)
    fun releaseAxisButton(axis: GimbalAxis, direction: Int) = gimbal.releaseAxisButton(axis, direction)
    fun cancelAxisButton(axis: GimbalAxis) = gimbal.cancelAxisButton(axis)
    fun setJoystickYawPitch(yawNorm: Float, pitchNorm: Float) = gimbal.setJoystickYawPitch(yawNorm, pitchNorm)
    fun releaseJoystickYawPitch() = gimbal.releaseJoystickYawPitch()
    fun setJoystickRoll(rollNorm: Float) = gimbal.setJoystickRoll(rollNorm)
    fun releaseJoystickRoll() = gimbal.releaseJoystickRoll()
    fun cancelManualMotion() = gimbal.cancelManualMotion()

    fun recenter() = gimbal.recenter()

    /** Captures and persists the current handle-relative pose as Home. Returns null if unavailable. */
    fun setHome(): GimbalPose? {
        val pose = gimbal.capturePose() ?: return null
        AppLogger.i(
            "CONTROL",
            String.format(
                Locale.US,
                "Home pose saved: pan=%.1f pitch=%.1f roll=%.1f mount=%s",
                pose.panMotorDeg,
                pose.pitchDeg,
                pose.rollDeg,
                pose.mountState,
            ),
        )
        viewModelScope.launch { preferences.saveHomePose(pose) }
        return pose
    }

    /** Moves closed-loop to the saved Home pose (no-op if none saved). */
    fun goHome() {
        val pose = _uiState.value.settings.homePose ?: return
        gimbal.moveToPose(pose)
    }

    fun clearHome() {
        viewModelScope.launch { preferences.clearHomePose() }
    }

    fun toggleOrientation() = gimbal.toggleOrientation()
    fun rotateRoll90(clockwise: Boolean) = gimbal.rotateRoll90(clockwise)
    fun emergencyStop() = gimbal.emergencyStop()
    fun dismissNotice() = gimbal.clearNotice()

    // ------------------------------------------------------------------ settings

    fun setSpeedPreset(preset: SpeedPreset) {
        gimbal.setMaxSpeedDps(preset.dps)
        viewModelScope.launch { preferences.setSpeedPreset(preset) }
    }

    fun setMaxSpeedDps(dps: Float) {
        gimbal.setMaxSpeedDps(dps)
        viewModelScope.launch { preferences.setMaxSpeedDps(dps) }
    }

    fun setInvertYaw(invert: Boolean) {
        viewModelScope.launch { preferences.setInvertYaw(invert) }
    }

    fun setInvertPitch(invert: Boolean) {
        viewModelScope.launch { preferences.setInvertPitch(invert) }
    }

    fun setInvertRoll(invert: Boolean) {
        viewModelScope.launch { preferences.setInvertRoll(invert) }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoReconnect(enabled) }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch { preferences.setKeepScreenOn(enabled) }
    }

    fun setVolumeDownStop(enabled: Boolean) {
        viewModelScope.launch { preferences.setVolumeDownStop(enabled) }
    }

    fun setExperimentalCommands(enabled: Boolean) {
        gimbal.setExperimentalCommandsEnabled(enabled)
    }

    // ------------------------------------------------------------------ bring-up probes

    fun probeRoll(dps: Float, durationMs: Long) = runProbe { gimbal.probeRoll(dps, durationMs) }
    fun probeOrientation(portrait: Boolean) = runProbe { gimbal.probeOrientation(portrait) }
    fun probeAngleMove(yawDeg: Float, rollDeg: Float, pitchDeg: Float, relative: Boolean, durationS: Float) =
        runProbe { gimbal.probeAngleMove(yawDeg, rollDeg, pitchDeg, relative, durationS) }

    private fun runProbe(block: suspend () -> ProbeResult) {
        if (_uiState.value.isProbing) return
        _uiState.update { it.copy(isProbing = true) }
        viewModelScope.launch {
            val res = block()
            _uiState.update {
                it.copy(isProbing = false, probeResults = listOf(res) + it.probeResults)
            }
        }
    }

    // ------------------------------------------------------------------ logs

    fun setLogSeverityFilter(filter: LogSeverityFilter) {
        _severityFilter.value = filter
        _uiState.update { it.copy(logSeverityFilter = filter) }
    }

    fun toggleLogSubsystemFilter(subsystem: LogSubsystem) {
        val current = _subsystemFilters.value
        val updated = if (subsystem in current) {
            if (current.size == 1) current else current - subsystem
        } else {
            current + subsystem
        }
        _subsystemFilters.value = updated
        _uiState.update { it.copy(logSubsystemFilters = updated) }
    }

    fun setVerboseLogging(enabled: Boolean) {
        AppLogger.setVerbose(enabled)
    }

    fun clearLogs() {
        viewModelScope.launch { AppLogger.clearLogs() }
    }

    fun exportLogsForEmail(
        bluetoothEnabled: Boolean,
        includeFullMac: Boolean,
        onReady: ((ExportEmailPayload?) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val diag = gimbal.diagnostics()
            val meta = deviceMetaProvider()
            val infoText = DeviceInfoCollector.buildDeviceInfoText(
                app = appInfo,
                device = meta,
                bluetoothEnabled = bluetoothEnabled,
                diagnostics = diag,
                includeFullMac = includeFullMac,
            )
            val zip = AppLogger.exportLogZip(
                deviceInfoText = infoText,
                includeFullMac = includeFullMac,
            )
            val payload = if (zip == null) {
                null
            } else {
                ExportEmailPayload(
                    zipFile = zip,
                    subject = DeviceInfoCollector.buildEmailSubject(appInfo, meta),
                    body = DeviceInfoCollector.buildEmailBodySummary(
                        app = appInfo,
                        device = meta,
                        bluetoothEnabled = bluetoothEnabled,
                        diagnostics = diag,
                        includeFullMac = includeFullMac,
                    ),
                )
            }
            if (onReady != null) {
                onReady(payload)
            } else {
                _exportEvents.tryEmit(payload)
            }
        }
    }

    companion object {
        /**
         * Pure check determining whether reopening/launching the Activity should auto-reconnect
         * to the saved OM7 (covers cold launch, warm reopen, and reopening after background
         * notification Disconnect, while skipping config-change rotations).
         */
        fun shouldAutoReconnectOnOpen(
            savedInstanceStatePresent: Boolean,
            autoReconnect: Boolean,
            lastAddress: String?,
            state: com.a0soft.gphone.om7ctl.om7.control.ConnectionState,
            hasPermissions: Boolean,
        ): Boolean {
            if (savedInstanceStatePresent || !autoReconnect || !hasPermissions) return false
            if (lastAddress.isNullOrBlank()) return false
            return state != com.a0soft.gphone.om7ctl.om7.control.ConnectionState.CONNECTED &&
                state != com.a0soft.gphone.om7ctl.om7.control.ConnectionState.CONNECTING &&
                state != com.a0soft.gphone.om7ctl.om7.control.ConnectionState.SETTING_UP
        }

        /**
         * Pure check determining whether [MainActivity.onDestroy] should tear down BLE.
         * Only a genuine Activity finish (never a config-change rotation or non-finishing
         * system recreate) disconnects BLE.
         */
        fun shouldDisconnectOnDestroy(
            isChangingConfigurations: Boolean,
            isFinishing: Boolean,
        ): Boolean = !isChangingConfigurations && isFinishing

        fun factory(
            gimbal: Om7Gimbal,
            preferences: AppPreferences,
            appInfo: DeviceInfoCollector.AppInfo,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ControlViewModel(gimbal, preferences, appInfo) as T
            }
        }
    }
}
