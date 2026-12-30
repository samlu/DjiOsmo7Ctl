package com.a0soft.gphone.om7ctl.ui

import com.a0soft.gphone.om7ctl.log.DeviceInfoCollector
import com.a0soft.gphone.om7ctl.log.LogEntry
import com.a0soft.gphone.om7ctl.log.LogLevel
import com.a0soft.gphone.om7ctl.log.LogSubsystem
import com.a0soft.gphone.om7ctl.om7.Om7Gimbal
import com.a0soft.gphone.om7ctl.om7.control.SpeedPreset
import com.a0soft.gphone.om7ctl.om7.fakes.FakeGimbal
import com.a0soft.gphone.om7ctl.prefs.AppPreferences
import com.a0soft.gphone.om7ctl.prefs.InMemoryPreferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControlViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun stateTransitionsDisabledStatesAndLogFilters() = runTest(mainDispatcher) {
        val fake = FakeGimbal()
        val om7 = Om7Gimbal.createForTransport(
            fake,
            tickDispatcher = mainDispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            val prefs = AppPreferences(InMemoryPreferencesDataStore())
            val logsFlow = MutableStateFlow(
                listOf(
                    LogEntry(1L, 0L, LogLevel.INFO, "BLE", "t", "ble-info"),
                    LogEntry(2L, 1L, LogLevel.WARN, "DUML", "t", "duml-warn"),
                    LogEntry(3L, 2L, LogLevel.ERROR, "CONTROL", "t", "ctrl-err"),
                ),
            )

            val vm = ControlViewModel(
                gimbal = om7,
                preferences = prefs,
                appInfo = DeviceInfoCollector.AppInfo("Om7Ctl", "0.0.1", 199, "debug"),
                logsSource = logsFlow,
            )
            runCurrent()

            // Disconnected => controls disabled.
            assertFalse(vm.uiState.value.controlsEnabled)

            vm.connect("AA:BB:CC:11:22:33", "OM7-VM")
            runCurrent()
            assertTrue(vm.uiState.value.controlsEnabled)
            // Roll (04/0C) & Orientation (04/3A) are verified on OM7 hardware and enabled by default.
            assertTrue(vm.uiState.value.rollControlsEnabled)
            assertTrue(vm.uiState.value.orientationControlsEnabled)
            assertFalse(vm.uiState.value.safetyCapabilities.angleMoveEnabled)

            // Enabling Experimental unlocks unverified 04/14 angle move.
            vm.setExperimentalCommands(true)
            runCurrent()
            assertTrue(vm.uiState.value.safetyCapabilities.angleMoveEnabled)

            // Tab switch & speed preset.
            vm.selectControlTab(ControlTab.JOYSTICK)
            vm.setSpeedPreset(SpeedPreset.FAST)
            runCurrent()
            assertEquals(ControlTab.JOYSTICK, vm.uiState.value.activeTab)
            assertEquals("JOYSTICK", prefs.settingsFlow.first().activeControlTab)
            assertEquals(SpeedPreset.FAST, vm.uiState.value.settings.speedPreset)

            // Subscribe to filteredLogs (WhileSubscribed) so StateFlow stays active.
            val logsJob = backgroundScope.launch { vm.filteredLogs.collect {} }

            // Severity filter.
            vm.setLogSeverityFilter(LogSeverityFilter.WARN)
            runCurrent()
            assertEquals(2, vm.filteredLogs.value.size)

            // Subsystem filter toggle.
            vm.toggleLogSubsystemFilter(LogSubsystem.DUML)
            runCurrent()
            assertEquals(1, vm.filteredLogs.value.size)
            assertEquals("ctrl-err", vm.filteredLogs.value.first().message)
            logsJob.cancel()
        } finally {
            om7.close()
        }
    }

    @Test
    fun shouldAutoReconnectOnOpenHandlesAllLifecycleCases() {
        val disconnected = com.a0soft.gphone.om7ctl.om7.control.ConnectionState.DISCONNECTED
        val connected = com.a0soft.gphone.om7ctl.om7.control.ConnectionState.CONNECTED
        val connecting = com.a0soft.gphone.om7ctl.om7.control.ConnectionState.CONNECTING
        val idle = com.a0soft.gphone.om7ctl.om7.control.ConnectionState.IDLE

        // Cold launch & warm reopen after notification Disconnect -> reconnect.
        assertTrue(ControlViewModel.shouldAutoReconnectOnOpen(false, true, "AA:BB", idle, true))
        assertTrue(ControlViewModel.shouldAutoReconnectOnOpen(false, true, "AA:BB", disconnected, true))

        // Rotation, auto-reconnect off, missing MAC, missing permissions, already active -> skip.
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(true, true, "AA:BB", disconnected, true))
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(false, false, "AA:BB", disconnected, true))
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(false, true, null, disconnected, true))
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(false, true, "AA:BB", disconnected, false))
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(false, true, "AA:BB", connected, true))
        assertFalse(ControlViewModel.shouldAutoReconnectOnOpen(false, true, "AA:BB", connecting, true))
    }

    @Test
    fun shouldDisconnectOnDestroyOnlyOnGenuineFinish() {
        assertFalse(ControlViewModel.shouldDisconnectOnDestroy(isChangingConfigurations = true, isFinishing = true))
        assertFalse(ControlViewModel.shouldDisconnectOnDestroy(isChangingConfigurations = true, isFinishing = false))
        assertFalse(ControlViewModel.shouldDisconnectOnDestroy(isChangingConfigurations = false, isFinishing = false))
        assertTrue(ControlViewModel.shouldDisconnectOnDestroy(isChangingConfigurations = false, isFinishing = true))
    }

    @Test
    fun setHomeAndGoHomePersistAndInvokeController() = runTest(mainDispatcher) {
        val fake = FakeGimbal()
        val om7 = Om7Gimbal.createForTransport(
            fake,
            tickDispatcher = mainDispatcher,
            nowMs = { testScheduler.currentTime },
        )
        try {
            val prefs = AppPreferences(InMemoryPreferencesDataStore())
            val vm = ControlViewModel(
                gimbal = om7,
                preferences = prefs,
                appInfo = DeviceInfoCollector.AppInfo("Om7Ctl", "0.0.1", 199, "debug"),
            )
            vm.connect("AA:BB:CC:11:22:33", "OM7-VM")
            runCurrent()

            // No attitude yet -> setHome returns null and leaves homePose empty.
            assertEquals(null, vm.setHome())
            assertEquals(null, vm.uiState.value.settings.homePose)

            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x00))
            fake.emitAttitudeQuat(yawDeg = 10f, pitchDeg = 6f, rollDeg = -179f, panMotorDeg = 15f)
            runCurrent()

            val saved = vm.setHome()
            runCurrent()
            assertEquals(15f, saved!!.panMotorDeg, 0.2f)
            assertEquals(saved, vm.uiState.value.settings.homePose)

            vm.goHome()
            runCurrent()
            vm.clearHome()
            runCurrent()
            assertEquals(null, vm.uiState.value.settings.homePose)
        } finally {
            om7.close()
        }
    }

    @Test
    fun stopEnabledOnlyWhenMovingOrRunningOperation() {
        val disconnected = ControlUiState()
        assertFalse(disconnected.stopEnabled)

        val connectedIdle = ControlUiState(
            connectionInfo = com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo(
                state = com.a0soft.gphone.om7ctl.om7.control.ConnectionState.CONNECTED,
            ),
        )
        assertFalse(connectedIdle.stopEnabled)

        val moving = connectedIdle.copy(
            commandedSpeed = com.a0soft.gphone.om7ctl.om7.control.AxisSpeed(yawDps = 12f),
        )
        assertTrue(moving.stopEnabled)

        val recentering = connectedIdle.copy(
            operationState = com.a0soft.gphone.om7ctl.om7.control.OperationState.Recentering(1, 6),
        )
        assertTrue(recentering.stopEnabled)

        val movingHome = connectedIdle.copy(
            operationState = com.a0soft.gphone.om7ctl.om7.control.OperationState.MovingToPose(1, 6),
        )
        assertTrue(movingHome.stopEnabled)

        val orienting = connectedIdle.copy(
            operationState = com.a0soft.gphone.om7ctl.om7.control.OperationState.ChangingOrientation(true),
        )
        assertTrue(orienting.stopEnabled)

        val asleepMoving = moving.copy(isAsleep = true)
        assertFalse(asleepMoving.controlsEnabled)
        assertFalse(asleepMoving.stopEnabled)
    }

    @Test
    fun disconnectForgetTelemetryPropagationUnverifiedGatePingAndLastSubsystemGuard() = runTest(mainDispatcher) {
        val fake = FakeGimbal()
        val unverifiedGate = com.a0soft.gphone.om7ctl.om7.protocol.GimbalSafetyGate(
            rollVerified = false,
            angleMoveVerified = false,
            orientationVerified = false,
            experimentalEnabled = false,
        )
        val om7 = Om7Gimbal.createForTransport(
            fake,
            tickDispatcher = mainDispatcher,
            safetyGate = unverifiedGate,
            nowMs = { testScheduler.currentTime },
        )
        try {
            val prefs = AppPreferences(InMemoryPreferencesDataStore())
            val logsFlow = MutableStateFlow(
                LogSubsystem.entries.mapIndexed { idx, sub ->
                    LogEntry(idx.toLong() + 1L, idx.toLong(), LogLevel.INFO, sub.tag, "t", "msg-${sub.tag}")
                },
            )
            val vm = ControlViewModel(
                gimbal = om7,
                preferences = prefs,
                appInfo = DeviceInfoCollector.AppInfo("Om7Ctl", "0.0.1", 199, "debug"),
                logsSource = logsFlow,
            )
            vm.connect("AA:BB:CC:11:22:33", "OM7-VM")
            runCurrent()

            // Unverified gate disables roll & orientation until Experimental is ON.
            assertFalse(vm.uiState.value.rollControlsEnabled)
            assertFalse(vm.uiState.value.orientationControlsEnabled)
            vm.setExperimentalCommands(true)
            runCurrent()
            assertTrue(vm.uiState.value.rollControlsEnabled)
            assertTrue(vm.uiState.value.orientationControlsEnabled)

            // Telemetry propagation (04/05, 04/27, 04/57, 05/06).
            fake.emitMountState(byteArrayOf(0x28, 0x00, 0x10, 0x00, 0x00)) // PORTRAIT
            fake.emitAttitudeQuat(yawDeg = 12f, pitchDeg = -4f, rollDeg = -90f, panMotorDeg = 8f)
            fake.emitHandleStick(joyX = 330, joyY = -165)
            fake.emitBattery(percent = 64, cellMv = 3920, charging = true)
            runCurrent()
            assertEquals(com.a0soft.gphone.om7ctl.om7.control.MountState.PORTRAIT, vm.uiState.value.mountState)
            assertEquals(8f, vm.uiState.value.attitude!!.panMotorDeg!!, 0.2f)
            assertTrue(vm.uiState.value.isPhysicalStickActive)
            assertEquals(64, vm.uiState.value.battery!!.percent)

            // Ping 00/01 populates pingResult.
            vm.pingVersion()
            runCurrent()
            assertTrue(vm.uiState.value.pingResult?.ok == true)
            assertEquals("GB98W", vm.uiState.value.pingResult?.version)

            // Switching tabs cancels active manual motion.
            vm.pressAxisButton(com.a0soft.gphone.om7ctl.om7.control.GimbalAxis.ROLL, +1)
            vm.selectControlTab(ControlTab.JOYSTICK)
            runCurrent()
            assertEquals(ControlTab.JOYSTICK, vm.uiState.value.activeTab)

            // Subsystem filter guard: cannot uncheck the last remaining chip.
            val logsJob = backgroundScope.launch { vm.filteredLogs.collect {} }
            runCurrent()
            assertEquals(LogSubsystem.entries.size, vm.filteredLogs.value.size)
            val allExceptLast = LogSubsystem.entries.dropLast(1)
            allExceptLast.forEach { vm.toggleLogSubsystemFilter(it) }
            runCurrent()
            assertEquals(1, vm.uiState.value.logSubsystemFilters.size)
            val lastSub = LogSubsystem.entries.last()
            vm.toggleLogSubsystemFilter(lastSub) // must be ignored!
            runCurrent()
            assertEquals(setOf(lastSub), vm.uiState.value.logSubsystemFilters)
            assertEquals(1, vm.filteredLogs.value.size)
            logsJob.cancel()

            // disconnect() keeps saved lastDeviceAddress; forgetDevice() clears it.
            vm.disconnect()
            runCurrent()
            assertEquals("AA:BB:CC:11:22:33", prefs.settingsFlow.first().lastDeviceAddress)
            vm.forgetDevice()
            runCurrent()
            assertEquals(null, prefs.settingsFlow.first().lastDeviceAddress)
        } finally {
            om7.close()
        }
    }
}
