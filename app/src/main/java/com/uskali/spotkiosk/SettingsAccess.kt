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
 * Grown-ups only (behind the PIN): a "maintenance window". stopLockTask(), then launch Settings in
 * its own task, so Settings can hand off to GMS (add a Google account), captive portal, etc.
 * The window closes (lock task is re-entered) as soon as KioskActivity resumes (Home/Back to the
 * launcher), or when the timeout (handler + AlarmManager backup) brings KioskActivity forward.
 *
 * The kids' Wi-Fi / Bluetooth buttons no longer come here: they open WifiActivity and
 * BluetoothActivity. On some players Back from the system Wi-Fi page went up to the full
 * Settings menu, and with Settings allowed in lock task that was a way out.
 */
object SettingsAccess {
    private const val WINDOW_MS = 10 * 60 * 1000L
    private val handler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null

    fun openSettings(activity: Activity, which: SettingsTarget) {
        val intent = Intent(which.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(activity.packageManager) == null) {
            Toast.makeText(activity, "Settings screen not available", Toast.LENGTH_SHORT).show(); return
        }
        if (Kiosk.isOwner(activity)) {
            beginWindow(activity)
            runCatching { activity.stopLockTask() }
                .onFailure { Log.w(AdminReceiver.TAG, "stopLockTask: ${it.message}") }
        }
        startUnlocked(activity, intent, which, tries = 20)
    }

    /** Unlocking can take a moment, and Android drops what is started before it's done. */
    private fun startUnlocked(activity: Activity, intent: Intent, which: SettingsTarget, tries: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (tries > 0 && Kiosk.isOwner(activity) && isLocked(activity)) {
            handler.postDelayed({ startUnlocked(activity, intent, which, tries - 1) }, 50)
            return
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            Log.w(AdminReceiver.TAG, "open ${which.name}: ${it.message}")
            Toast.makeText(activity, "Could not open Settings", Toast.LENGTH_SHORT).show()
            endWindow(activity) // KioskActivity.onResume will re-lock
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

    fun remainingMs(ctx: Context): Long =
        if (isWindowOpen(ctx)) Prefs(ctx).maintenanceUntil - SystemClock.elapsedRealtime() else 0L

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
