package com.uskali.spotkiosk

import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.eviandalestudios.mustache.link.APP_PERMISSIONS
import com.eviandalestudios.mustache.link.AppInfo
import com.eviandalestudios.mustache.link.LogEvent

/** PIN-gated maintenance screen. Still inside lock task; only our allow-list can be reached from here. */
class AdminActivity : KioskScreen() {

    private lateinit var prefs: Prefs
    private lateinit var info: TextView
    private lateinit var setupWarning: TextView
    private lateinit var deviceNotes: TextView
    private lateinit var statusSummary: TextView
    private val pins = PinDialogs(this)
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_admin)
        info = findViewById(R.id.info)
        setupWarning = findViewById(R.id.setup_warning)
        deviceNotes = findViewById(R.id.device_notes)
        statusSummary = findViewById(R.id.status_summary)

        findViewById<View>(R.id.btn_done).setOnClickListener { finish() }
        if (savedInstanceState == null) Controls.log(this, LogEvent.Kind.MAINTENANCE)
        row(R.id.row_parent) { startActivity(Intent(this, ParentPhoneActivity::class.java)) }

        // Apps
        row(R.id.row_setup) {
            val on = !Kiosk.setupActive(this)
            Kiosk.setSetupMode(this, on) // before stopLockTask so the lock-task safety net stays quiet
            if (on) {
                runCatching { stopLockTask() }
                toast("Installing is on for 30 minutes. Turn it off when you're done.", long = true)
            } else {
                runCatching { startLockTask() }
                toast("Locked again")
            }
            refresh()
        }
        row(R.id.row_play) {
            val i = packageManager.getLaunchIntentForPackage(Kiosk.PLAY_STORE)
            if (i == null || !Kiosk.setupActive(this)) toast("Turn on \"Install or update apps\" first")
            else startActivity(i)
        }
        row(R.id.row_target) { chooseTarget() }
        row(R.id.row_extra) { chooseApps() }
        row(R.id.row_permissions) { choosePermissions() }
        row(R.id.row_update) {
            val s = Updater.state
            if (s is Updater.State.Available) offerUpdate(s.release) else Updater.check()
        }

        // Sound
        row(R.id.row_volume) { chooseVolume() }

        // Home screen
        row(R.id.row_mode) {
            prefs.mode = if (prefs.mode == Prefs.Mode.SHELL) Prefs.Mode.PASSTHROUGH else Prefs.Mode.SHELL
            refresh()
        }
        row(R.id.row_look) {
            prefs.lightLook = !prefs.lightLook
            recreate()
        }
        row(R.id.row_pin) { pins.unlock("Current PIN") { pins.setNew { toast("PIN changed") } } }

        // Phone settings
        row(R.id.row_settings) {
            // Maintenance window: lock task off so Settings can hand off to GMS (add Google
            // account), captive portal, etc. Home/Back to the launcher or the timeout re-locks.
            SettingsAccess.openSettings(this, SettingsTarget.ROOT)
        }
        row(R.id.row_unlock) {
            // Temporarily drop out of lock task (until next KioskActivity resume or timeout).
            SettingsAccess.beginWindow(this)
            runCatching { stopLockTask() }
            toast("Unlocked for up to 10 minutes. Press Home to lock again.", long = true)
        }
        row(R.id.row_find) {
            prefs.findMyPlayer = !prefs.findMyPlayer
            Kiosk.applyLocation(this, prefs.findMyPlayer)
            toast(when {
                prefs.findMyPlayer -> "Location on. Sign in to Google for Find My Device."
                AppPermissions.locationAllowed(this) -> "Find my player is off. Location stays on for the apps you let use it."
                else -> "Location off to save battery"
            })
            refresh()
        }
        row(R.id.row_adb) {
            if (!Kiosk.isAdbOn(this)) {
                Kiosk.setAdbLocked(this, false)
                // Android's "Allow USB debugging?" question can't show while the player is locked.
                SettingsAccess.beginWindow(this)
                runCatching { stopLockTask() }
                toast("Plug in the PC and tap Allow when Android asks. Press Home to lock again.", long = true)
                refresh()
            } else confirm(
                "Turn off PC connection?",
                "USB debugging will be blocked until you turn it on here again. That's safer: a PC that was allowed once can get past the lock. Keep your PIN written down. Without it, and without a parent phone, the only way back in is a factory reset.",
                "Turn off"
            ) {
                Kiosk.setAdbLocked(this, true)
                toast("PC connection turned off")
                refresh()
            }
        }

        // Remove
        row(R.id.row_relinquish) {
            confirm(
                "Uninstall Mustache OS?",
                "This unlocks the player, shows every hidden app and removes all restrictions. To lock it again you'll need to set it up from scratch.",
                "Uninstall"
            ) { Kiosk.relinquish(this); refresh() }
        }

        // Troubleshooting
        row(R.id.row_details) {
            info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            refresh()
        }
    }

    private fun row(id: Int, onClick: () -> Unit) =
        findViewById<View>(id).setOnClickListener { onClick() }

    // Put down and forgotten, this screen would stay open for whoever picks the player up next
    // (the screen never sleeps on the charger).
    override val idleCloseMs: Long get() = IDLE_CLOSE_MS

    override fun onIdle() {
        // An update, installing and the unlocked 10 minutes have their own end.
        if (Updater.busy || Kiosk.setupActive(this) || SettingsAccess.isWindowOpen(this)) stayOpen() else finish()
    }

    override fun onResume() {
        super.onResume()
        if (Kiosk.isOwner(this) && !Kiosk.setupActive(this) && !SettingsAccess.isWindowOpen(this)) {
            runCatching { startLockTask() }
        }
        refresh()
        Updater.listener = { s ->
            showUpdate(s)
            if (s is Updater.State.Available) offerUpdate(s.release)
        }
        showUpdate(Updater.state)
    }

    override fun onStop() {
        super.onStop()
        Updater.listener = null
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
        val setupMin = (setupMs + 59_999) / 60_000
        val owner = Kiosk.isOwner(this)
        val am = getSystemService(ActivityManager::class.java)
        val target = prefs.targetPackage
        val targetName = appLabel(target)
        val targetOk = runCatching { packageManager.getPackageInfo(target, 0) }.isSuccess

        statusSummary.text = buildString {
            append(when {
                !owner -> "Not locked: Mustache OS isn't set up as the device owner."
                setupMs > 0 -> "Installing is on ($setupMin min left)."
                SettingsAccess.isWindowOpen(this@AdminActivity) -> "Unlocked for now. Press Home to lock again."
                else -> "Locked. Kids can only use the apps on the home screen."
            })
            append("\n")
            append(if (targetOk) "$targetName is ready." else "$targetName isn't installed yet.")
            if (owner && Kiosk.isAdbOn(this@AdminActivity))
                append("\nA PC can connect (the home screen says PC ON). When setup is done, turn off \"Allow PC connection\" below.")
        }

        text(R.id.val_setup, if (setupMs > 0) "ON · $setupMin MIN" else "OFF", if (setupMs > 0) R.color.mo_warn else R.color.mo_text_2)
        text(R.id.val_target, targetName, R.color.mo_text_2)
        val more = Controls.extraApps(this).size
        text(R.id.val_extra, if (more == 0) "NONE" else "$more", R.color.mo_text_2)
        val trusted = AppPermissions.count(this)
        text(R.id.val_permissions, if (trusted == 0) "NONE" else "$trusted", R.color.mo_text_2)
        val loudest = VolumeLimit.percent(this)
        text(R.id.val_volume, if (loudest == VolumeLimit.NONE) "NONE" else "$loudest%", R.color.mo_text_2)
        text(R.id.val_mode,
            if (prefs.mode == Prefs.Mode.SHELL) "HOME SCREEN" else "OPEN APP",
            R.color.mo_accent)
        text(R.id.val_look, if (prefs.lightLook) "LIGHT" else "DARK", R.color.mo_text_2)
        text(R.id.val_find, if (prefs.findMyPlayer) "ON" else "OFF", R.color.mo_text_2)
        val phones = Controls.phones(this).size
        text(R.id.val_parent, if (phones == 0) "NONE" else "$phones", R.color.mo_text_2)
        text(R.id.val_adb, if (Kiosk.isAdbOn(this)) "ON" else "OFF", R.color.mo_text_2)
        text(R.id.val_details, if (info.visibility == View.VISIBLE) "HIDE" else "SHOW", R.color.mo_text_2)

        info.text = """
            device owner: $owner
            target: $target (${if (targetOk) "installed" else "MISSING"})
            mode: ${prefs.mode}
            setup mode: ${if (setupMs > 0) "ON ($setupMin min left)" else "off"}
            lock task: ${am.lockTaskModeState}  (0=none 1=locked 2=pinned)
            usb debugging: ${if (Kiosk.isAdbOn(this)) "on" else "off"}, blocked: ${Kiosk.isAdbLocked(this)}
            version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
            android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})
            device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}
        """.trimIndent()
        findViewById<TextView>(R.id.footer).text =
            "mustache os ${BuildConfig.VERSION_NAME} · ${android.os.Build.MODEL.lowercase()} · android ${android.os.Build.VERSION.RELEASE}"
        setupWarning.visibility = if (setupMs > 0) View.VISIBLE else View.GONE
        showDeviceNotes()
    }

    private fun showUpdate(s: Updater.State) {
        findViewById<TextView>(R.id.hint_update).text = when (s) {
            Updater.State.Idle -> "Checks for a new version over Wi-Fi."
            Updater.State.Checking -> "Checking..."
            Updater.State.UpToDate -> "This is the latest version."
            is Updater.State.Available -> "Version ${s.release.version} is ready to install."
            is Updater.State.Downloading -> "Downloading: ${s.percent}%"
            Updater.State.Installing -> "Installing. The home screen comes back by itself."
            is Updater.State.Failed -> s.message
        }
        text(R.id.val_update, BuildConfig.VERSION_NAME,
            if (s is Updater.State.Available || s is Updater.State.Failed) R.color.mo_warn else R.color.mo_text_2)
    }

    private fun offerUpdate(release: Release) = confirm(
        "Update to ${release.version}?",
        "This player has ${BuildConfig.VERSION_NAME}. The PIN, settings and apps stay as they are. The screen goes black for a moment, then the home screen comes back.",
        "Update"
    ) { Updater.install(this, release) }

    private fun text(id: Int, value: String, color: Int) =
        findViewById<TextView>(id).apply { text = value; setTextColor(getColor(color)) }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrElse { if (pkg == Kiosk.SPOTIFY) "Spotify" else pkg }

    /** Only older or maker-modified players get notes; show them once as a popup, then inline. */
    private fun showDeviceNotes() {
        val notes = Kiosk.deviceNotes(this)
        deviceNotes.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        deviceNotes.text = "About this player\n\n" + notes.joinToString("\n\n")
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
            // Not the ways out of the lock (Settings, the Play Store): the same list a parent's phone can't allow.
            .filter { it.first !in Controls.neverAllowed(this) }
            .sortedBy { it.second.lowercase() }
        val labels = apps.map { "${it.second}\n${it.first}" }.toTypedArray()
        show(
            AlertDialog.Builder(this)
                .setTitle("Which app should the big button open?")
                .setItems(labels) { _, i -> setTarget(apps[i].first) }
                .setNeutralButton("Reset to Spotify") { _, _ -> setTarget(Kiosk.SPOTIFY) }
                .setNegativeButton("Cancel", null)
        )
    }

    /** Which installed apps get a tile. Each tick counts at once. */
    private fun chooseApps() {
        val apps = Controls.installedApps(this).filter { it.pkg != prefs.targetPackage }
        if (apps.isEmpty()) { toast("No other apps are installed yet"); return }
        show(
            AlertDialog.Builder(this)
                .setTitle("Apps on the home screen")
                .setMultiChoiceItems(apps.map { it.label }.toTypedArray(), apps.map { it.allowed }.toBooleanArray()) { _, i, on ->
                    Controls.setAllowed(this, apps[i].pkg, on)
                    refresh()
                }
                .setPositiveButton("Done", null)
        )
    }

    /** What an app on the home screen may use beyond playing. First the app, then its switches. */
    private fun choosePermissions() {
        val apps = Controls.installedApps(this).filter { it.allowed }
        if (apps.isEmpty()) { toast("No apps are on the home screen yet"); return }
        val lines = apps.map { app ->
            val may = app.may.orEmpty().mapNotNull { APP_PERMISSIONS[it] }
            app.label + "\n" + when {
                app.asks.isNullOrEmpty() -> "Asks for nothing more"
                may.isEmpty() -> "Nothing more allowed"
                else -> may.joinToString(", ")
            }
        }
        show(
            AlertDialog.Builder(this)
                .setTitle("What may each app use?")
                .setItems(lines.toTypedArray()) { _, i -> choosePermissions(apps[i]) }
                .setNegativeButton("Done", null)
        )
    }

    private fun choosePermissions(app: AppInfo) {
        val asks = app.asks.orEmpty().filter { it in APP_PERMISSIONS }
        if (asks.isEmpty()) { toast("${app.label} doesn't ask for anything more"); return }
        val may = app.may.orEmpty().toMutableSet()
        show(
            AlertDialog.Builder(this)
                .setTitle(app.label)
                .setMultiChoiceItems(asks.map { APP_PERMISSIONS.getValue(it) }.toTypedArray(), asks.map { it in may }.toBooleanArray()) { _, i, on ->
                    if (on) may += asks[i] else may -= asks[i]
                    AppPermissions.set(this, app.pkg, may)
                    Controls.log(this, LogEvent.Kind.RULES_CHANGED, "Maintenance")
                    refresh()
                }
                .setPositiveButton("Done", null)
        )
    }

    private fun chooseVolume() {
        val names = VolumeLimit.CHOICES.map { if (it == VolumeLimit.NONE) "No limit" else "$it%" }
        show(
            AlertDialog.Builder(this)
                .setTitle("How loud can it go?")
                .setSingleChoiceItems(names.toTypedArray(), VolumeLimit.CHOICES.indexOf(VolumeLimit.percent(this))) { d, i ->
                    VolumeLimit.set(this, VolumeLimit.CHOICES[i])
                    d.dismiss()
                    refresh()
                }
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
        dialog = showDialog(b)
    }

    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    private companion object {
        const val IDLE_CLOSE_MS = 3 * 60_000L
    }
}
