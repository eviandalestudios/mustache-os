package com.uskali.spotkiosk

import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** PIN-gated maintenance screen. Still inside lock task; only our allow-list can be reached from here. */
class AdminActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var info: TextView
    private lateinit var setupWarning: TextView
    private lateinit var deviceNotes: TextView
    private val pins = PinDialogs(this)
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_admin)
        info = findViewById(R.id.info)
        setupWarning = findViewById(R.id.setup_warning)
        deviceNotes = findViewById(R.id.device_notes)

        // Setup
        findViewById<Button>(R.id.btn_setup).setOnClickListener {
            val on = !Kiosk.setupActive(this)
            Kiosk.setSetupMode(this, on) // before stopLockTask so the lock-task safety net stays quiet
            if (on) {
                runCatching { stopLockTask() }
                toast("Setup mode ON for 30 min: Play Store + installs allowed. Turn off when done.", long = true)
            } else {
                runCatching { startLockTask() }
                toast("Locked down again")
            }
            refresh()
        }
        findViewById<Button>(R.id.btn_play).setOnClickListener {
            val i = packageManager.getLaunchIntentForPackage(Kiosk.PLAY_STORE)
            if (i == null || !Kiosk.setupActive(this)) toast("Turn on setup mode first")
            else startActivity(i)
        }
        findViewById<Button>(R.id.btn_target).setOnClickListener { chooseTarget() }

        // Behaviour
        findViewById<Button>(R.id.btn_mode).setOnClickListener {
            prefs.mode = if (prefs.mode == Prefs.Mode.SHELL) Prefs.Mode.PASSTHROUGH else Prefs.Mode.SHELL
            refresh()
        }
        findViewById<Button>(R.id.btn_change_pin).setOnClickListener {
            pins.unlock("Current PIN") { pins.setNew { toast("PIN changed") } }
        }

        // System
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            // Maintenance window: lock task off so Settings can hand off to GMS (add Google
            // account), captive portal, etc. Home/Back to the launcher or the timeout re-locks.
            SettingsAccess.openSettings(this, SettingsTarget.ROOT, unlock = true)
        }
        findViewById<Button>(R.id.btn_unlock).setOnClickListener {
            // Temporarily drop out of lock task (until next KioskActivity resume or timeout).
            SettingsAccess.beginWindow(this)
            runCatching { stopLockTask() }
            toast("Lock task stopped until Home is pressed (10 min max)", long = true)
        }

        // Danger
        findViewById<Button>(R.id.btn_adb_lock).setOnClickListener {
            confirm(
                "Disable USB debugging?",
                "Once disabled, a forgotten PIN can only be recovered by a factory reset from recovery mode.",
                "Disable"
            ) {
                Kiosk.setAdbLocked(this, true)
                toast("USB debugging disabled by policy")
            }
        }
        findViewById<Button>(R.id.btn_adb_unlock).setOnClickListener {
            Kiosk.setAdbLocked(this, false)
            toast("USB debugging allowed again")
        }
        findViewById<Button>(R.id.btn_relinquish).setOnClickListener {
            confirm(
                "Remove device owner?",
                "Un-hides all apps and clears every policy. You will need a factory reset or adb to re-provision.",
                "Remove"
            ) { Kiosk.relinquish(this); refresh() }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Kiosk.isOwner(this) && !Kiosk.setupActive(this) && !SettingsAccess.isWindowOpen(this)) {
            runCatching { startLockTask() }
        }
        refresh()
    }

    override fun onStop() {
        super.onStop()
        // Never leave an unlocked maintenance screen sitting in the back stack.
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        pins.dismiss()
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun refresh() {
        val setupMs = Kiosk.setupRemainingMs(this)
        val am = getSystemService(ActivityManager::class.java)
        info.text = """
            device owner: ${Kiosk.isOwner(this)}
            target: ${prefs.targetPackage} (${if (Kiosk.isSpotifyInstalled(this)) "installed" else "MISSING"})
            mode: ${prefs.mode}
            setup mode: ${if (setupMs > 0) "ON (${(setupMs + 59_999) / 60_000} min left)" else "off"}
            lock task: ${am.lockTaskModeState}  (0=none 1=locked 2=pinned)
            version: ${BuildConfig.VERSION_NAME}
        """.trimIndent()
        setupWarning.visibility = if (setupMs > 0) View.VISIBLE else View.GONE
        showDeviceNotes()
    }

    /** Only older or maker-modified players get notes; show them once as a popup, then inline. */
    private fun showDeviceNotes() {
        val notes = Kiosk.deviceNotes(this)
        deviceNotes.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        deviceNotes.text = notes.joinToString("\n\n") { "About this player: $it" }
        val key = notes.joinToString("|")
        if (notes.isNotEmpty() && prefs.deviceNotesSeen != key && dialog?.isShowing != true) {
            show(
                AlertDialog.Builder(this)
                    .setTitle("About this player")
                    .setMessage(notes.joinToString("\n\n"))
                    .setPositiveButton("Got it") { _, _ -> prefs.deviceNotesSeen = key }
                    .setCancelable(false)
            )
        }
    }

    private fun chooseTarget() {
        val pm = packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName }
            .sortedBy { it.second.lowercase() }
        val labels = apps.map { "${it.second}\n${it.first}" }.toTypedArray()
        show(
            AlertDialog.Builder(this)
                .setTitle("Lock device to which app?")
                .setItems(labels) { _, i -> setTarget(apps[i].first) }
                .setNeutralButton("Reset to Spotify") { _, _ -> setTarget(Kiosk.SPOTIFY) }
                .setNegativeButton("Cancel", null)
        )
    }

    private fun setTarget(pkg: String) {
        prefs.targetPackage = pkg // clears the policy stamp
        Kiosk.applyPolicy(this)   // refresh lock-task allow-list (no-op while setup mode is on)
        refresh()
    }

    private fun confirm(title: String, message: String, action: String, onYes: () -> Unit) = show(
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> onYes() }
            .setNegativeButton("Cancel", null)
    )

    private fun show(b: AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = b.show()
    }

    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}
