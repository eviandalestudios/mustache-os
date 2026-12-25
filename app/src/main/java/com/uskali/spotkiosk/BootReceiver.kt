package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.eviandalestudios.mustache.link.LogEvent

/**
 * BOOT_COMPLETED: HOME role already brings us up; this resets transient state and re-applies
 * policy early. MY_PACKAGE_REPLACED: an update killed our task, so re-apply and relaunch.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        Kiosk.executor.execute {
            try {
                if (action == Intent.ACTION_BOOT_COMPLETED) {
                    // elapsedRealtime deadlines reset on reboot, so both windows close here.
                    SettingsAccess.endWindow(app)
                    PinStore.onBoot(app)
                    Controls.onBoot(app)
                    Kiosk.setSetupMode(app, false) // also clears the policy stamp and re-applies
                    Controls.log(app, LogEvent.Kind.STARTED)
                    // The home screen normally locks itself when it appears. If it came up before
                    // that was possible, bring it forward again, locked.
                    if (Kiosk.isOwner(app) && Kiosk.userSetupComplete(app) && !SettingsAccess.isLocked(app))
                        Kiosk.launchHome(app)
                } else {
                    Prefs(app).policyStamp = null
                    Kiosk.applyPolicy(app)
                    Kiosk.launchHome(app)
                }
                GuardService.sync(app)
            } finally {
                pending.finish()
            }
        }
    }
}
