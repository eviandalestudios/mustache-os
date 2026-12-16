package com.uskali.spotkiosk

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast

enum class SettingsTarget(val action: String) {
    ROOT(Settings.ACTION_SETTINGS),
    WIFI(Settings.ACTION_WIFI_SETTINGS),
    BLUETOOTH(Settings.ACTION_BLUETOOTH_SETTINGS),
}

/**
 * Two ways into system Settings:
 *
 *  unlock = false  Stay in lock task. com.android.settings is added to the lock-task allow-list
 *                  just for this trip (KioskActivity.onResume removes it again), so the
 *                  Wi-Fi / Bluetooth pages open fine, but anything Settings hands off to another
 *                  package (Google sign-in in GMS, captive-portal login, Play Store links) is
 *                  blocked. Safe for the un-gated home-screen buttons.
 *
 *  unlock = true   "Maintenance window": stopLockTask(), then launch Settings in its own task.
 *                  Needed for adding a Google account etc. The window closes (lock task is
 *                  re-entered) as soon as KioskActivity resumes (Home/Back to the launcher),
 *                  or when the timeout (handler + AlarmManager backup) brings KioskActivity forward.
 *                  Only offer this behind the PIN.
 */
object SettingsAccess {
    private const val WINDOW_MS = 10 * 60 * 1000L
    private val handler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null

    fun openSettings(activity: Activity, which: SettingsTarget, unlock: Boolean) {
        val intent = Intent(which.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val target = intent.resolveActivity(activity.packageManager)
        if (target == null) {
            Toast.makeText(activity, "Settings screen not available", Toast.LENGTH_SHORT).show(); return
        }
        val owner = Kiosk.isOwner(activity)
        if (unlock && owner) {
            beginWindow(activity)
            runCatching { activity.stopLockTask() }
                .onFailure { Log.w(AdminReceiver.TAG, "stopLockTask: ${it.message}") }
        } else if (owner && isLocked(activity)) {
            Kiosk.setSettingsAllowed(activity, true)
        }
        if (!unlock && owner && isLocked(activity) && !Kiosk.dpm(activity).isLockTaskPermitted(target.packageName)) {
            // Vendor ROM routed this action outside com.android.settings; lock task would block it.
            Toast.makeText(activity, "Use Maintenance to open this", Toast.LENGTH_LONG).show(); return
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            Log.w(AdminReceiver.TAG, "open ${which.name}: ${it.message}")
            Toast.makeText(activity, "Could not open Settings", Toast.LENGTH_SHORT).show()
            if (unlock) endWindow(activity) // KioskActivity.onResume will re-lock
        }
    }

    /** Open a maintenance window without launching anything (AdminActivity "stop lock task"). */
    fun beginWindow(ctx: Context) {
        val app = ctx.applicationContext
        // elapsedRealtime: immune to wall-clock changes made from Settings during the window.
        val until = SystemClock.elapsedRealtime() + WINDOW_MS
        Prefs(app).maintenanceUntil = until
        timeout?.let(handler::removeCallbacks)
        timeout = Runnable {
            timeout = null
            if (Prefs(app).maintenanceUntil != 0L) relock(app)
        }.also { handler.postDelayed(it, WINDOW_MS) }
        // Backup in case the process is killed or the handler is starved while dozing.
        alarms(app).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, until, relockIntent(app))
    }

    /** Close the window and bring the HOME task forward already in lock task. */
    fun relock(ctx: Context) {
        endWindow(ctx)
        // Device owner is exempt from background-activity-start limits.
        Kiosk.launchHome(ctx)
    }

    fun endWindow(ctx: Context) {
        timeout?.let(handler::removeCallbacks); timeout = null
        val prefs = Prefs(ctx)
        if (prefs.maintenanceUntil == 0L) return
        prefs.maintenanceUntil = 0L
        alarms(ctx).cancel(relockIntent(ctx.applicationContext))
    }

    fun isWindowOpen(ctx: Context): Boolean {
        val until = Prefs(ctx).maintenanceUntil
        return until != 0L && SystemClock.elapsedRealtime() < until
    }

    private fun alarms(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun relockIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, RelockReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun isLocked(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
    }
}
