package com.a0soft.gphone.om7ctl.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.a0soft.gphone.om7ctl.MainActivity
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.log.AppLogger
import com.a0soft.gphone.om7ctl.om7.control.BatteryState
import com.a0soft.gphone.om7ctl.om7.control.ConnectionInfo
import com.a0soft.gphone.om7ctl.om7.control.ConnectionState

/**
 * Pure notification state specification (unit-testable on the JVM without Android framework).
 */
data class NotificationSpec(
    val state: ConnectionState,
    val deviceLabel: String,
    val batteryPercent: Int?,
    val showDisconnectAction: Boolean,
)

/**
 * Manages the persistent ongoing BLE status notification whenever Om7Ctl is
 * connecting, setting up, or connected to an OM7 gimbal, with a quick Disconnect action.
 */
class Om7BleNotificationManager(private val context: Context) {
    private val notificationManager = NotificationManagerCompat.from(context)

    init {
        ensureChannel()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    fun update(info: ConnectionInfo, battery: BatteryState?) {
        val spec = buildNotificationSpec(info, battery)
        if (spec == null) {
            cancel()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val contentText = when (spec.state) {
            ConnectionState.CONNECTING -> context.getString(R.string.notif_connecting_fmt, spec.deviceLabel)
            ConnectionState.SETTING_UP -> context.getString(R.string.notif_setting_up_fmt, spec.deviceLabel)
            ConnectionState.CONNECTED -> if (spec.batteryPercent != null) {
                context.getString(R.string.notif_connected_batt_fmt, spec.deviceLabel, spec.batteryPercent)
            } else {
                context.getString(R.string.notif_connected_fmt, spec.deviceLabel)
            }
            else -> return
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            REQ_OPEN,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_gimbal)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(contentText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)

        if (spec.showDisconnectAction) {
            val discIntent = Intent(context, Om7NotificationActionReceiver::class.java).apply {
                action = ACTION_DISCONNECT
            }
            val discPending = PendingIntent.getBroadcast(
                context,
                REQ_DISCONNECT,
                discIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, context.getString(R.string.notif_action_disconnect), discPending)
        }

        try {
            notificationManager.notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            AppLogger.w("APP", "Notification permission denied: ${e.message}")
        }
    }

    fun cancel() {
        try {
            notificationManager.cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val CHANNEL_ID = "om7_ble_status"
        const val NOTIFICATION_ID = 7001
        const val ACTION_DISCONNECT = "com.a0soft.gphone.om7ctl.action.DISCONNECT"

        private const val REQ_OPEN = 1
        private const val REQ_DISCONNECT = 2

        /**
         * Pure mapping from BLE connection + battery state to an ongoing notification spec,
         * or null when no persistent notification should be displayed.
         */
        fun buildNotificationSpec(
            info: ConnectionInfo,
            battery: BatteryState?,
            fallbackName: String = "OM7",
        ): NotificationSpec? = when (info.state) {
            ConnectionState.CONNECTING,
            ConnectionState.SETTING_UP,
            ConnectionState.CONNECTED,
            -> NotificationSpec(
                state = info.state,
                deviceLabel = info.name?.takeIf { it.isNotBlank() }
                    ?: info.address?.takeIf { it.isNotBlank() }
                    ?: fallbackName,
                batteryPercent = battery?.percent,
                showDisconnectAction = true,
            )
            ConnectionState.IDLE,
            ConnectionState.SCANNING,
            ConnectionState.DISCONNECTED,
            ConnectionState.ERROR,
            -> null
        }
    }
}
