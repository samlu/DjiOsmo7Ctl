package com.a0soft.gphone.om7ctl

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import com.a0soft.gphone.om7ctl.log.AppLogger

/**
 * Lightweight non-foreground service whose sole purpose is receiving [onTaskRemoved]
 * when the user swipes Om7Ctl away from Recents so the OM7 BLE link is disconnected
 * immediately and the persistent status notification is cleared.
 *
 * Bound and started from `MainActivity.onResume()` / `onWindowFocusChanged(true)` so it
 * starts cleanly when the Activity is in TOP foreground state and stays alive past
 * Android's background started-service timeout while keeping `startRequested=true`.
 * Requires no foreground-service permission.
 */
class Om7TaskRemovalService : Service() {
    private val binder = Binder()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isStarted = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isStarted = false
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val app = application as? Om7CtlApp
        AppLogger.i("APP", "Task removed from Recents — disconnecting BLE")
        app?.gimbal?.emergencyStop()
        app?.gimbal?.disconnectSync(forget = false)
        app?.bleNotifications?.cancel()
        AppLogger.markCleanShutdownSync("task-removed")
        unbindQuietly(applicationContext)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        @Volatile
        var isStarted: Boolean = false
            private set

        @Volatile
        private var isBound: Boolean = false

        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) {
                isBound = false
            }
        }

        fun ensureRunning(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, Om7TaskRemovalService::class.java)
            if (!isBound) {
                try {
                    isBound = appCtx.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                } catch (e: Exception) {
                    AppLogger.d("APP", "Deferred Om7TaskRemovalService bind: ${e.message}")
                }
            }
            // Always call startService (Android can clear startRequested=false in background
            // while keeping the binding alive, leaving a stale isStarted flag).
            try {
                appCtx.startService(intent)
            } catch (e: Exception) {
                AppLogger.d("APP", "Deferred Om7TaskRemovalService start: ${e.message}")
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            unbindQuietly(appCtx)
            try {
                appCtx.stopService(Intent(appCtx, Om7TaskRemovalService::class.java))
            } catch (_: Exception) {
            }
            isStarted = false
        }

        private fun unbindQuietly(appCtx: Context) {
            if (isBound) {
                isBound = false
                try {
                    appCtx.unbindService(connection)
                } catch (_: Exception) {
                }
            }
        }
    }
}
