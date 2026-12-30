package com.a0soft.gphone.om7ctl

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.a0soft.gphone.om7ctl.log.AppLogger
import com.a0soft.gphone.om7ctl.notify.Om7BleNotificationManager
import com.a0soft.gphone.om7ctl.om7.Om7Gimbal
import com.a0soft.gphone.om7ctl.prefs.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Application owning the single-instance [Om7Gimbal] facade, [AppLogger],
 * and [AppPreferences] so configuration changes (screen rotation while clamped
 * in the OM7) never drop BLE or cancel autonomous Re-center/Orientation jobs.
 */
class Om7CtlApp : Application() {
    lateinit var preferences: AppPreferences
        private set

    lateinit var gimbal: Om7Gimbal
        private set

    lateinit var bleNotifications: Om7BleNotificationManager
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    AppLogger.w("BLE", "Bluetooth adapter turned OFF")
                    gimbal.onBluetoothStateChanged(false)
                }
                BluetoothAdapter.STATE_ON -> {
                    AppLogger.i("BLE", "Bluetooth adapter turned ON")
                    gimbal.onBluetoothStateChanged(true)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        AppLogger.i("APP", "Om7CtlApp.onCreate()")

        preferences = AppPreferences(this)
        gimbal = Om7Gimbal.create(context = this, logger = AppLogger.toOm7Logger())
        bleNotifications = Om7BleNotificationManager(this)

        // Keep persistent BLE status notification synchronized with connection & battery state.
        // Dedupe by NotificationSpec (ignoring BatteryState.timestampMs) to avoid ~2 Hz notify() churn.
        appScope.launch {
            combine(gimbal.connectionInfo, gimbal.battery) { info, batt -> info to batt }
                .distinctUntilChanged { a, b ->
                    Om7BleNotificationManager.buildNotificationSpec(a.first, a.second) ==
                        Om7BleNotificationManager.buildNotificationSpec(b.first, b.second)
                }
                .collect { (info, batt) -> bleNotifications.update(info, batt) }
        }

        // Always reset runtime-only Experimental flag on launch (AppLogger.init already resets Verbose).
        gimbal.setExperimentalCommandsEnabled(false)

        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        appScope.launch {
            val saved = preferences.settingsFlow.first()
            gimbal.setMaxSpeedDps(saved.maxSpeedDps)
            gimbal.setAxisInvert(saved.invertYaw, saved.invertPitch, saved.invertRoll)
            gimbal.setAutoReconnect(saved.autoReconnect)
        }
    }

    override fun onTerminate() {
        AppLogger.markCleanShutdown("app-terminate")
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (_: Exception) {
        }
        bleNotifications.cancel()
        gimbal.close()
        super.onTerminate()
    }
}
