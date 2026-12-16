package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** AlarmManager backup for the maintenance-window timeout (see SettingsAccess.beginWindow). */
class RelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SettingsAccess.relock(context.applicationContext)
    }
}
