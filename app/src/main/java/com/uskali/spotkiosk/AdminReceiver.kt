package com.uskali.spotkiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Target of:  adb shell dpm set-device-owner com.uskali.spotkiosk/.AdminReceiver
 * and of QR-code setup (PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME).
 * Nothing clever lives here; Kiosk.applyPolicy() does the real work and is
 * re-run on every KioskActivity resume (cheap when nothing changed) so policy is idempotent.
 */
class AdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i(TAG, "Device admin enabled")
        Kiosk.applyPolicy(context)
    }

    /**
     * QR-code setup finished (the path Android 9 takes). The setup wizard is still on screen, so
     * applyPolicy() defers itself until the wizard is done and KioskActivity comes up as HOME.
     */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        Log.i(TAG, "Provisioning complete")
        Kiosk.applyPolicy(context)
    }

    override fun onLockTaskModeEntering(context: Context, intent: Intent, pkg: String) {
        Log.i(TAG, "Lock task entering: $pkg")
    }

    override fun onLockTaskModeExiting(context: Context, intent: Intent) {
        Log.i(TAG, "Lock task exiting")
        // Safety net: lock task should only ever end through setup mode or a maintenance window.
        if (Kiosk.isOwner(context) && !Kiosk.setupActive(context) && !SettingsAccess.isWindowOpen(context)) {
            Kiosk.launchHome(context)
        }
    }

    companion object {
        const val TAG = "SpotKiosk"
        fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    }
}
