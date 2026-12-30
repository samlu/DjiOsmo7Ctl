package com.a0soft.gphone.om7ctl.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.a0soft.gphone.om7ctl.Om7CtlApp
import com.a0soft.gphone.om7ctl.log.AppLogger

/**
 * Handles Disconnect action taps from the persistent BLE status notification.
 */
class Om7NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val app = context?.applicationContext as? Om7CtlApp ?: return
        if (intent?.action == Om7BleNotificationManager.ACTION_DISCONNECT) {
            AppLogger.i("BLE", "Notification action: Disconnect")
            app.gimbal.emergencyStop()
            app.gimbal.disconnect(forget = false)
        }
    }
}
