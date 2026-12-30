package com.a0soft.gphone.om7ctl

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.a0soft.gphone.om7ctl.log.AppLogger
import com.a0soft.gphone.om7ctl.log.DeviceInfoCollector
import com.a0soft.gphone.om7ctl.om7.Om7Gimbal
import com.a0soft.gphone.om7ctl.ui.ControlViewModel
import com.a0soft.gphone.om7ctl.ui.connect.ConnectBottomSheet
import com.a0soft.gphone.om7ctl.ui.control.ControlScreen
import com.a0soft.gphone.om7ctl.ui.control.SettingsSheet
import com.a0soft.gphone.om7ctl.ui.debug.BringUpScreen
import com.a0soft.gphone.om7ctl.ui.log.LogViewerScreen
import com.a0soft.gphone.om7ctl.ui.theme.Om7CtlTheme

private enum class ActiveScreen { CONTROL, LOGS, BRING_UP }

class MainActivity : ComponentActivity() {
    private val app: Om7CtlApp get() = application as Om7CtlApp
    private var volumeDownStopEnabled: Boolean = false
    private var skipNextAutoReconnect: Boolean = false
    private var userQuitHandled: Boolean = false
    private var autoReconnectJob: Job? = null
    private var pendingScanAfterPermission: Boolean = false
    private var hasBlePermissions by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.values.all { it } && Om7Gimbal.hasRequiredPermissions(this)
        hasBlePermissions = granted
        AppLogger.i("BLE", "Permission result: granted=$granted details=$results")
        if (!granted) {
            app.gimbal.onPermissionsRevoked()
        } else if (pendingScanAfterPermission) {
            app.gimbal.startScan()
        }
        pendingScanAfterPermission = false
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        AppLogger.i("APP", "POST_NOTIFICATIONS permission granted=$granted")
        if (granted) {
            app.bleNotifications.update(app.gimbal.connectionInfo.value, app.gimbal.battery.value)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        skipNextAutoReconnect = savedInstanceState != null
        hasBlePermissions = Om7Gimbal.hasRequiredPermissions(this)
        AppLogger.i("APP", "MainActivity.onCreate (savedInstanceState=${savedInstanceState != null})")

        // Ask POST_NOTIFICATIONS once on first cold launch (never re-prompt on rotation or after denial).
        if (savedInstanceState == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            lifecycleScope.launch {
                val saved = app.preferences.settingsFlow.first()
                if (!saved.askedNotificationPermission) {
                    app.preferences.setAskedNotificationPermission(true)
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        setContent {
            val vm: ControlViewModel = viewModel(
                factory = ControlViewModel.factory(
                    gimbal = app.gimbal,
                    preferences = app.preferences,
                    appInfo = DeviceInfoCollector.AppInfo(
                        appName = getString(R.string.app_name),
                        versionName = BuildConfig.VERSION_NAME,
                        versionCode = BuildConfig.VERSION_CODE,
                        buildType = BuildConfig.BUILD_TYPE,
                    ),
                ),
            )
            val uiState by vm.uiState.collectAsStateWithLifecycle()
            val logEntries by vm.filteredLogs.collectAsStateWithLifecycle()
            val verboseOn by AppLogger.verboseEnabled.collectAsStateWithLifecycle()

            var screen by rememberSaveable { mutableStateOf(ActiveScreen.CONTROL) }
            var showConnectSheet by rememberSaveable { mutableStateOf(false) }
            var showSettingsSheet by rememberSaveable { mutableStateOf(false) }

            LaunchedEffect(vm) {
                vm.exportEvents.collect { result ->
                    if (result == null) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.logs_share_export_failed,
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@collect
                    }
                    try {
                        val intent = AppLogger.buildEmailShareIntent(
                            context = this@MainActivity,
                            zipFile = result.zipFile,
                            subject = result.subject,
                            bodyText = result.body,
                        )
                        startActivity(intent)
                    } catch (e: Exception) {
                        AppLogger.e("APP", "Failed to launch email share intent", e)
                        Toast.makeText(
                            this@MainActivity,
                            R.string.logs_share_no_app,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }

            // Android system Back returns from sub-screens to ControlScreen instead of exiting.
            BackHandler(enabled = screen != ActiveScreen.CONTROL) {
                screen = ActiveScreen.CONTROL
            }

            // Root Back on Android 12+ normally moves the task to background instead of finishing;
            // explicitly stop motion, disconnect BLE, clear notification, and finish the Activity.
            BackHandler(enabled = screen == ActiveScreen.CONTROL) {
                if (!userQuitHandled) {
                    userQuitHandled = true
                    AppLogger.i("APP", "User quit via Back on ControlScreen — disconnecting BLE")
                    app.gimbal.emergencyStop()
                    app.gimbal.disconnectSync(forget = false)
                    app.bleNotifications.cancel()
                    AppLogger.markCleanShutdownSync("user-back-quit")
                    Om7TaskRemovalService.stop(this@MainActivity)
                }
                finish()
            }

            LaunchedEffect(uiState.settings.keepScreenOn, uiState.connectionInfo.isConnected) {
                val keepOn = uiState.settings.keepScreenOn && uiState.connectionInfo.isConnected
                if (keepOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(uiState.settings.volumeDownStop) {
                volumeDownStopEnabled = uiState.settings.volumeDownStop
            }

            // Leaving ControlScreen immediately zeroes any active manual hold/joystick.
            LaunchedEffect(screen) {
                if (screen != ActiveScreen.CONTROL) {
                    vm.cancelManualMotion()
                }
            }

            Om7CtlTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    when (screen) {
                        ActiveScreen.CONTROL -> {
                            ControlScreen(
                                state = uiState,
                                onOpenConnect = { showConnectSheet = true },
                                onOpenLogs = { screen = ActiveScreen.LOGS },
                                onOpenSettings = { showSettingsSheet = true },
                                onEmergencyStop = vm::emergencyStop,
                                onSelectTab = vm::selectControlTab,
                                onSelectSpeedPreset = vm::setSpeedPreset,
                                onButtonPress = vm::pressAxisButton,
                                onButtonRelease = vm::releaseAxisButton,
                                onButtonCancel = vm::cancelAxisButton,
                                onJoystickYawPitch = vm::setJoystickYawPitch,
                                onJoystickYawPitchRelease = vm::releaseJoystickYawPitch,
                                onJoystickRoll = vm::setJoystickRoll,
                                onJoystickRollRelease = vm::releaseJoystickRoll,
                                onRecenter = vm::recenter,
                                onSetHome = {
                                    val saved = vm.setHome()
                                    val msg = if (saved != null) {
                                        getString(
                                            R.string.home_saved_toast_fmt,
                                            saved.panMotorDeg,
                                            saved.pitchDeg,
                                            saved.rollDeg,
                                        )
                                    } else {
                                        getString(R.string.home_save_unavailable)
                                    }
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                },
                                onGoHome = vm::goHome,
                                onToggleOrientation = vm::toggleOrientation,
                                onRotateRoll90 = vm::rotateRoll90,
                                onDismissNotice = vm::dismissNotice,
                            )
                        }

                        ActiveScreen.LOGS -> {
                            LogViewerScreen(
                                entries = logEntries,
                                severityFilter = uiState.logSeverityFilter,
                                selectedSubsystems = uiState.logSubsystemFilters,
                                verboseEnabled = verboseOn,
                                onBack = { screen = ActiveScreen.CONTROL },
                                onSelectSeverity = vm::setLogSeverityFilter,
                                onToggleSubsystem = vm::toggleLogSubsystemFilter,
                                onToggleVerbose = vm::setVerboseLogging,
                                onClearLogs = vm::clearLogs,
                                onShareEmail = { includeFullMac ->
                                    val btEnabled = try {
                                        getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
                                    } catch (_: Exception) {
                                        false
                                    }
                                    vm.exportLogsForEmail(
                                        bluetoothEnabled = btEnabled,
                                        includeFullMac = includeFullMac,
                                    )
                                },
                            )
                        }

                        ActiveScreen.BRING_UP -> {
                            BringUpScreen(
                                state = uiState,
                                onBack = { screen = ActiveScreen.CONTROL },
                                onEmergencyStop = vm::emergencyStop,
                                onProbeRoll = vm::probeRoll,
                                onProbeOrientation = vm::probeOrientation,
                                onProbeAngleMove = vm::probeAngleMove,
                            )
                        }
                    }

                    if (showConnectSheet) {
                        ConnectBottomSheet(
                            state = uiState,
                            hasPermissions = hasBlePermissions,
                            onDismiss = {
                                vm.stopScan()
                                showConnectSheet = false
                            },
                            onRequestPermissions = {
                                val missing = Om7Gimbal.missingPermissions(this@MainActivity)
                                if (missing.isNotEmpty()) {
                                    pendingScanAfterPermission = true
                                    permissionLauncher.launch(missing.toTypedArray())
                                } else {
                                    hasBlePermissions = true
                                }
                            },
                            onOpenAppSettings = {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null),
                                )
                                startActivity(intent)
                            },
                            onStartScan = vm::startScan,
                            onStopScan = vm::stopScan,
                            onConnect = { addr, name ->
                                vm.connect(addr, name)
                            },
                            onDisconnect = vm::disconnect,
                            onForget = vm::forgetDevice,
                            onPing = vm::pingVersion,
                        )
                    }

                    if (showSettingsSheet) {
                        SettingsSheet(
                            state = uiState,
                            showBringUp = BuildConfig.DEBUG,
                            onDismiss = { showSettingsSheet = false },
                            onInvertYaw = vm::setInvertYaw,
                            onInvertPitch = vm::setInvertPitch,
                            onInvertRoll = vm::setInvertRoll,
                            onMaxSpeedChange = vm::setMaxSpeedDps,
                            onAutoReconnect = vm::setAutoReconnect,
                            onKeepScreenOn = vm::setKeepScreenOn,
                            onVolumeDownStop = vm::setVolumeDownStop,
                            onExperimental = vm::setExperimentalCommands,
                            onOpenBringUp = {
                                showSettingsSheet = false
                                screen = ActiveScreen.BRING_UP
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppLogger.i("APP", "MainActivity.onStart")
        app.gimbal.onHostForeground()

        val skipForRotation = skipNextAutoReconnect
        skipNextAutoReconnect = false
        autoReconnectJob?.cancel()
        autoReconnectJob = lifecycleScope.launch {
            val saved = app.preferences.settingsFlow.first()
            val perms = Om7Gimbal.hasRequiredPermissions(this@MainActivity)
            hasBlePermissions = perms
            val shouldReconnect = ControlViewModel.shouldAutoReconnectOnOpen(
                savedInstanceStatePresent = skipForRotation,
                autoReconnect = saved.autoReconnect,
                lastAddress = saved.lastDeviceAddress,
                state = app.gimbal.connectionInfo.value.state,
                hasPermissions = perms,
            )
            if (shouldReconnect && saved.lastDeviceAddress != null) {
                AppLogger.i("BLE", "Auto-reconnecting on open to ${saved.lastDeviceAddress}")
                app.gimbal.connect(saved.lastDeviceAddress, saved.lastDeviceName)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasBlePermissions = Om7Gimbal.hasRequiredPermissions(this)
        Om7TaskRemovalService.ensureRunning(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            Om7TaskRemovalService.ensureRunning(this)
        }
    }

    override fun onStop() {
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        // Screen rotation while clamped in the OM7 MUST NOT stop autonomous jobs or quiet-pause BLE.
        if (isChangingConfigurations) {
            AppLogger.d("APP", "MainActivity.onStop ignored (isChangingConfigurations=true)")
            super.onStop()
            return
        }
        if (userQuitHandled) {
            super.onStop()
            return
        }
        AppLogger.i("APP", "MainActivity.onStop (genuine background)")
        app.gimbal.onHostBackground()
        super.onStop()
    }

    override fun onDestroy() {
        if (!userQuitHandled && ControlViewModel.shouldDisconnectOnDestroy(isChangingConfigurations, isFinishing)) {
            userQuitHandled = true
            AppLogger.i("APP", "MainActivity.onDestroy (finishing) — ensuring BLE disconnected")
            app.gimbal.emergencyStop()
            app.gimbal.disconnectSync(forget = false)
            app.bleNotifications.cancel()
            AppLogger.markCleanShutdownSync("activity-finish")
            Om7TaskRemovalService.stop(this)
        } else if (isChangingConfigurations) {
            AppLogger.d("APP", "MainActivity.onDestroy ignored (isChangingConfigurations=true)")
        }
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumeDownStopEnabled && keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && (event?.repeatCount ?: 0) == 0) {
            AppLogger.w("CONTROL", "Volume-Down STOP triggered")
            app.gimbal.emergencyStop()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
