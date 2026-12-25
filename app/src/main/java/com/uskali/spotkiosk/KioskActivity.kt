package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import com.eviandalestudios.mustache.link.Block

/**
 * The HOME screen. Two concepts, switchable from AdminActivity:
 *
 *  PASSTHROUGH – invisible launcher. Every time this screen appears it
 *                immediately bounces into Spotify. The user never sees it
 *                unless Spotify is missing, or keeps bouncing straight back
 *                (crash loop) in which case it parks on the shell.
 *  SHELL       – one-tile home: a big Spotify button, Wi-Fi, clock. Feels
 *                like an iPod-style appliance; a place to land if Spotify
 *                is force-closed.
 *
 * Maintenance entry (PIN): long-press the status line, or tap the invisible
 * top-end corner 5 times within 2 s.
 */
class KioskActivity : KioskScreen() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private val pins = PinDialogs(this)
    private val cornerTaps = ArrayDeque<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_kiosk)

        status = findViewById(R.id.status)
        findViewById<View>(R.id.tile_spotify).setOnClickListener { parked = false; launchSpotify() }
        findViewById<View>(R.id.tile_twirl).setOnClickListener { launchTwirl() }
        findViewById<View>(R.id.tile_yoto).setOnClickListener { launchYoto() }
        // The FM-1 plugged in: open Twirl (its own "open for this USB device?" question may not get past lock task)
        androidx.core.content.ContextCompat.registerReceiver(this, usbAttached,
            IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        // Un-gated quick paths: our own pages, inside lock task. (Not the system Settings pages:
        // on some players Back from those leads to the full Settings menu.)
        findViewById<View>(R.id.btn_wifi).setOnClickListener {
            startActivity(Intent(this, WifiActivity::class.java))
        }
        findViewById<View>(R.id.btn_bluetooth).setOnClickListener {
            startActivity(Intent(this, BluetoothActivity::class.java))
        }

        status.setOnLongClickListener { askPin(); true }
        findViewById<View>(R.id.hot_corner).setOnClickListener { onCornerTap() }

        // Swallow Back so the user can't pop out of the launcher.
        onBackPressedDispatcher.addCallback(this) { }
    }

    override fun onResume() {
        super.onResume()
        if (outdatedLook) { recreate(); return } // the new copy does the rest
        // Landing back on the launcher closes any Settings maintenance window, and takes
        // Settings off the lock-task allow-list again (after a Bluetooth pairing popup; this also
        // finishes a lingering Settings task).
        // Unless a grown-up's phone has just opened it: then this screen is how it unlocks.
        val opening = KioskActivity.opening.takeIf { SettingsAccess.isWindowOpen(this) || Kiosk.setupActive(this) }
        KioskActivity.opening = null
        if (opening == null) SettingsAccess.endWindow(this)
        Kiosk.setSettingsAllowed(this, false)
        closeOtherCopies()
        // First run (no policy stamp yet): the lock-task allow-list isn't set, so startLockTask()
        // would fall back to screen pinning (user-unpinnable). Apply policy first in that case;
        // afterwards lock first, since applyPolicy usually returns early on the stamp.
        if (!Kiosk.userSetupComplete(this)) {
            // QR-code setup: the setup wizard isn't done yet; locking now would trap it.
        } else if (prefs.policyStamp == null) {
            Kiosk.applyPolicy(this)
            enterLockTask()
        } else {
            enterLockTask()
            Kiosk.applyPolicy(this)
        }
        GuardService.sync(this)
        Controls.onChange = { if (outdatedLook) recreate() else render() }
        if (opening != null) unlockNow(opening, tries = 20)
        else if (prefs.mode == Prefs.Mode.PASSTHROUGH && Kiosk.isSpotifyInstalled(this) &&
            Controls.block(this, prefs.targetPackage) == null && shouldBounce()) {
            launchSpotify()
        }
        render()
        // No PIN yet (just set up): until there is one, anyone who finds the corner gets into
        // Maintenance. Ask whoever just finished setup, i.e. the grown-up, to pick one now.
        if (!PinStore.hasPin(this) && Kiosk.isOwner(this) && Kiosk.userSetupComplete(this) && !askedForPin) {
            window.decorView.post {
                if (askedForPin || isFinishing || isDestroyed || PinStore.hasPin(this)) return@post
                askedForPin = true
                pins.setNew { render() }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        Controls.onChange = null
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(usbAttached) }
        // Android restarted this screen (new theme or screen size) while it asked: ask again.
        if (pins.isOpen) askedForPin = false
        pins.dismiss()
        super.onDestroy()
    }

    /** Bounce guard: back within 3 s of a bounce, or 3 bounces in 30 s, means a loop. Park instead. */
    private fun shouldBounce(): Boolean {
        if (parked) return false
        val now = SystemClock.elapsedRealtime()
        bounces.removeAll { now - it > 30_000 }
        if ((lastBounce != 0L && now - lastBounce < 3_000) || bounces.size >= 3) {
            parked = true
            return false
        }
        lastBounce = now
        bounces.addLast(now)
        return true
    }

    private fun onCornerTap() {
        val now = SystemClock.elapsedRealtime()
        cornerTaps.addLast(now)
        while (cornerTaps.isNotEmpty() && now - cornerTaps.first() > 2_000) cornerTaps.removeFirst()
        if (cornerTaps.size >= 5) { cornerTaps.clear(); askPin() }
    }

    private fun render() {
        val owner = Kiosk.isOwner(this)
        val spotify = Kiosk.isSpotifyInstalled(this)
        val targetBlock = Controls.block(this, prefs.targetPackage)
        findViewById<View>(R.id.shell).visibility =
            if (prefs.mode == Prefs.Mode.SHELL || !spotify || parked || targetBlock != null) View.VISIBLE else View.INVISIBLE
        // Play tile: green when the music app is there, dimmed with an amber label when not.
        val tile = findViewById<View>(R.id.tile_spotify)
        val glyph = findViewById<ImageView>(R.id.tile_glyph)
        val label = findViewById<TextView>(R.id.tile_label)
        tile.visibility = if (targetBlock == Block.NOT_ALLOWED) View.GONE else View.VISIBLE
        if (spotify && targetBlock != null) {
            tile.setBackgroundResource(R.drawable.bg_tile_dim)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_text_dim))
            label.text = Controls.blockText(this, targetBlock); label.setTextColor(getColor(R.color.mo_text_2))
        } else if (spotify) {
            tile.setBackgroundResource(R.drawable.bg_tile)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_on_play))
            label.text = "Tap to listen"; label.setTextColor(getColor(R.color.mo_on_play))
        } else {
            tile.setBackgroundResource(R.drawable.bg_tile_dim)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_text_dim))
            label.text = "Music app not installed"; label.setTextColor(getColor(R.color.mo_warn))
        }
        val twirlBlock = Controls.block(this, Kiosk.TWIRL)
        val yotoBlock = Controls.block(this, Kiosk.YOTO)
        val twirl = Kiosk.isTwirlInstalled(this) && twirlBlock != Block.NOT_ALLOWED
        val yoto = Kiosk.isYotoInstalled(this) && yotoBlock != Block.NOT_ALLOWED
        findViewById<View>(R.id.tile_twirl).alpha = if (twirlBlock == null) 1f else 0.4f
        findViewById<View>(R.id.tile_yoto).alpha = if (yotoBlock == null) 1f else 0.4f
        val more = renderMoreApps()
        findViewById<View>(R.id.tile_twirl).visibility = if (twirl) View.VISIBLE else View.GONE
        // Second-row tiles share the row; either fills it alone, the row goes when both are absent.
        val yotoTile = findViewById<View>(R.id.tile_yoto)
        yotoTile.visibility = if (yoto) View.VISIBLE else View.GONE
        (yotoTile.layoutParams as android.view.ViewGroup.MarginLayoutParams).marginStart =
            if (twirl) (6 * resources.displayMetrics.density).toInt() else 0
        yotoTile.requestLayout()
        findViewById<View>(R.id.row_apps).visibility = if (twirl || yoto) View.VISIBLE else View.GONE
        // Every app switched off: say so instead of showing an empty screen.
        if (targetBlock == Block.NOT_ALLOWED && !twirl && !yoto && !more) {
            tile.visibility = View.VISIBLE
            tile.setBackgroundResource(R.drawable.bg_tile_dim)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_text_dim))
            label.text = "No apps right now"; label.setTextColor(getColor(R.color.mo_text_2))
        }
        findViewById<View>(R.id.setup_hint).visibility =
            if (PinStore.hasPin(this)) View.GONE else View.VISIBLE
        status.setTextColor(getColor(if (spotify) R.color.mo_text_mono else R.color.mo_warn))
        status.text = buildSpannedString {
            append(when {
                !owner -> "UNPROVISIONED"
                SettingsAccess.isLocked(this@KioskActivity) -> "locked"
                else -> "owner·UNLOCKED"
            })
            append(" · ")
            append(if (spotify) "spotify ok" else "spotify missing")
            if (twirl) append(" · twirl ok")
            if (yoto) append(" · yoto ok")
            append(" · ")
            append(prefs.mode.name.lowercase())
            if (Controls.phones(this@KioskActivity).isNotEmpty()) append(" · parent phone")
            if (parked) append(" · parked")
            if (Kiosk.setupActive(this@KioskActivity)) {
                append(" · ")
                color(getColor(R.color.mo_warn)) { append("SETUP MODE") }
            }
            // Whoever plugs in a PC that was allowed once can get past the lock. Fine during setup;
            // afterwards a grown-up should see that it is still on.
            if (owner && PinStore.hasPin(this@KioskActivity) && Kiosk.isAdbOn(this@KioskActivity)) {
                append(" · ")
                color(getColor(R.color.mo_warn)) { append("PC ON") }
            }
        }
    }

    /**
     * Apps added by a grown-up. A small player has one row that scrolls sideways; a tablet has rows
     * of [TILES_PER_ROW], and shows half a row more when there is something to scroll to.
     */
    private fun renderMoreApps(): Boolean {
        val box = findViewById<LinearLayout>(R.id.more_apps)
        val grid = box.orientation == LinearLayout.VERTICAL
        box.removeAllViews()
        var row = box
        var count = 0
        for (pkg in Controls.extraApps(this)) {
            val info = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            if (grid && count % TILES_PER_ROW == 0) row = LinearLayout(this).also {
                box.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            val tile = layoutInflater.inflate(R.layout.tile_app, row, false)
            if (grid) (tile.layoutParams as LinearLayout.LayoutParams).apply {
                width = 0; weight = 1f; bottomMargin = marginEnd
                if (count % TILES_PER_ROW == TILES_PER_ROW - 1) marginEnd = 0
            }
            tile.findViewById<ImageView>(R.id.app_icon).setImageDrawable(info.loadIcon(packageManager))
            tile.findViewById<TextView>(R.id.app_label).text = info.loadLabel(packageManager)
            tile.alpha = if (Controls.block(this, pkg) == null) 1f else 0.4f
            tile.setOnClickListener { open(pkg, packageManager.getLaunchIntentForPackage(pkg)) }
            row.addView(tile)
            count++
        }
        // Empty places at the end of the last row, so its tiles are as wide as the others.
        if (grid) while (row.childCount in 1 until TILES_PER_ROW) row.addView(View(this),
            LinearLayout.LayoutParams(0, 0, 1f).apply { if (row.childCount < TILES_PER_ROW - 1) marginEnd = (6 * resources.displayMetrics.density).toInt() })
        val scroller = findViewById<View>(R.id.row_more)
        scroller.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (grid) {
            val rows = minOf(box.childCount.toFloat(), 2.5f)
            scroller.layoutParams = scroller.layoutParams.apply { height = (rows * TILE_ROW_DP * resources.displayMetrics.density).toInt() }
        }
        return count > 0
    }

    /** Every app start from the home screen comes through here, so the parent's rules can't be missed. */
    private fun open(pkg: String, intent: Intent?) {
        val block = Controls.block(this, pkg)
        if (block != null) {
            Toast.makeText(this, Controls.blockText(this, block), Toast.LENGTH_SHORT).show(); return
        }
        if (intent == null) return
        Controls.opening(this, pkg)
        runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { android.util.Log.w(AdminReceiver.TAG, "open $pkg: ${it.message}") }
    }

    /**
     * Started by name (the installer, older versions) as well as by the Home button, this screen can
     * end up in two tasks. Both get locked, and Maintenance can then only unlock its own, so Android's
     * questions (Allow USB debugging, Allow on this network) stay blocked. Keep only this one.
     */
    @Suppress("DEPRECATION")
    private fun closeOtherCopies() {
        getSystemService(android.app.ActivityManager::class.java).appTasks.forEach { task ->
            runCatching { if (task.taskInfo.persistentId != taskId) task.finishAndRemoveTask() }
                .onFailure { android.util.Log.w(AdminReceiver.TAG, "closeOtherCopies: ${it.message}") }
        }
    }

    private fun enterLockTask() {
        if (!Kiosk.isOwner(this) || Kiosk.setupActive(this) || SettingsAccess.isWindowOpen(this)) return
        // Always re-assert. startLockTask() is a no-op if this task is already locked, but the
        // global state can read LOCKED while *our* task isn't in the locked set (e.g. after a
        // setup-mode round trip), which leaves Recents reachable.
        runCatching { startLockTask() }
            .onFailure { android.util.Log.w(AdminReceiver.TAG, "startLockTask: ${it.message}") }
        // Too early in resume on some ROMs; retry once the window is attached.
        window.decorView.post { if (!SettingsAccess.isLocked(this)) runCatching { startLockTask() } }
    }

    /** Unlocking takes a moment, and Android drops what is started before it's done. */
    private fun unlockNow(what: Opening, tries: Int) {
        if (isFinishing || isDestroyed) return
        if (Kiosk.isOwner(this) && SettingsAccess.isLocked(this)) {
            runCatching { stopLockTask() }
            if (tries > 0) { window.decorView.postDelayed({ unlockNow(what, tries - 1) }, 50); return }
        }
        render()
        if (what != Opening.PLAY_STORE) return
        val store = packageManager.getLaunchIntentForPackage(Kiosk.PLAY_STORE) ?: return
        runCatching { startActivity(store) }
            .onFailure { android.util.Log.w(AdminReceiver.TAG, "open the Play Store: ${it.message}") }
    }

    private fun launchSpotify() {
        val i = Kiosk.spotifyLaunchIntent(this)
        if (i == null) {
            Toast.makeText(this, "Spotify is not installed", Toast.LENGTH_SHORT).show(); return
        }
        open(prefs.targetPackage, i)
    }

    private fun launchTwirl() = open(Kiosk.TWIRL, Kiosk.twirlLaunchIntent(this))

    private fun launchYoto() = open(Kiosk.YOTO, Kiosk.yotoLaunchIntent(this))

    /** A USB MIDI instrument (audio class, MIDI streaming subclass) came: Twirl takes it from there */
    private val usbAttached = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val dev = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            val midi = (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == 1 && dev.getInterface(it).interfaceSubclass == 3 }
            if (midi && Kiosk.isTwirlInstalled(c)) launchTwirl()
        }
    }

    private fun askPin() {
        pins.unlock("Maintenance") { startActivity(Intent(this, AdminActivity::class.java)) }
    }

    enum class Opening { UNLOCKED, PLAY_STORE }

    companion object {
        /** Asked for from the parent's phone; good for the next time this screen shows. Main thread. */
        private var opening: Opening? = null

        /**
         * Only a screen can leave the lock, so this one comes to the front and does it. Call after
         * the unlocked 10 minutes or installing were turned on; they say how long it lasts.
         */
        fun openUp(ctx: Context, what: Opening) {
            opening = what
            Kiosk.launchHome(ctx, locked = false)
        }

        private var lastBounce = 0L
        private val bounces = ArrayDeque<Long>()
        private var parked = false
        private var askedForPin = false
        private const val TILES_PER_ROW = 4
        private const val TILE_ROW_DP = 68 // tile_app: 62 high and a 6 gap
    }
}
