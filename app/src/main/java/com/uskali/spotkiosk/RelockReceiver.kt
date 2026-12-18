package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** AlarmManager backups: the maintenance-window timeout and the end of setup mode. */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (intent.action == ACTION_SETUP_EXPIRED) {
            // setupActive() switches setup mode off (and re-applies policy) once the deadline has passed.
            if (!Kiosk.setupActive(app)) Kiosk.launchHome(app)
        } else {
            SettingsAccess.relock(app)
        }
    }

    companion object {
        const val ACTION_SETUP_EXPIRED = "com.uskali.spotkiosk.SETUP_EXPIRED"
    }
}
