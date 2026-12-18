package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.buildSpannedString
import androidx.core.text.color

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
class KioskActivity : AppCompatActivity() {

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
        // Landing back on the launcher closes any Settings maintenance window, and takes
        // Settings off the lock-task allow-list again (after a Bluetooth pairing popup; this also
        // finishes a lingering Settings task).
        SettingsAccess.endWindow(this)
        Kiosk.setSettingsAllowed(this, false)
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
        if (prefs.mode == Prefs.Mode.PASSTHROUGH && Kiosk.isSpotifyInstalled(this) && shouldBounce()) {
            launchSpotify()
        }
        render()
        // No PIN yet (just set up): until there is one, anyone who finds the corner gets into
        // Maintenance. Ask whoever just finished setup, i.e. the grown-up, to pick one now.
        if (!PinStore.hasPin(this) && Kiosk.isOwner(this) && Kiosk.userSetupComplete(this) && !askedForPin) {
            askedForPin = true
            window.decorView.post { pins.setNew { render() } }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(usbAttached) }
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
        findViewById<View>(R.id.shell).visibility =
            if (prefs.mode == Prefs.Mode.SHELL || !spotify || parked) View.VISIBLE else View.INVISIBLE
        // Play tile: green when the music app is there, dimmed with an amber label when not.
        val tile = findViewById<View>(R.id.tile_spotify)
        val glyph = findViewById<ImageView>(R.id.tile_glyph)
        val label = findViewById<TextView>(R.id.tile_label)
        if (spotify) {
            tile.setBackgroundResource(R.drawable.bg_tile)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_on_play))
            label.text = "Tap to listen"; label.setTextColor(getColor(R.color.mo_on_play))
        } else {
            tile.setBackgroundResource(R.drawable.bg_tile_dim)
            glyph.imageTintList = ColorStateList.valueOf(getColor(R.color.mo_text_dim))
            label.text = "Music app not installed"; label.setTextColor(getColor(R.color.mo_warn))
        }
        val twirl = Kiosk.isTwirlInstalled(this)
        val yoto = Kiosk.isYotoInstalled(this)
        findViewById<View>(R.id.tile_twirl).visibility = if (twirl) View.VISIBLE else View.GONE
        // Second-row tiles share the row; either fills it alone, the row goes when both are absent.
        val yotoTile = findViewById<View>(R.id.tile_yoto)
        yotoTile.visibility = if (yoto) View.VISIBLE else View.GONE
        (yotoTile.layoutParams as android.view.ViewGroup.MarginLayoutParams).marginStart =
            if (twirl) (6 * resources.displayMetrics.density).toInt() else 0
        yotoTile.requestLayout()
        findViewById<View>(R.id.row_apps).visibility = if (twirl || yoto) View.VISIBLE else View.GONE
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
            if (parked) append(" · parked")
            if (Kiosk.setupActive(this@KioskActivity)) {
                append(" · ")
                color(AMBER) { append("SETUP MODE") }
            }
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

    private fun launchSpotify() {
        val i = Kiosk.spotifyLaunchIntent(this)
        if (i == null) {
            Toast.makeText(this, "Spotify is not installed", Toast.LENGTH_SHORT).show(); return
        }
        startActivity(i)
    }

    private fun launchTwirl() {
        val i = Kiosk.twirlLaunchIntent(this) ?: return
        runCatching { startActivity(i) }.onFailure { android.util.Log.w(AdminReceiver.TAG, "twirl: ${it.message}") }
    }

    private fun launchYoto() {
        val i = Kiosk.yotoLaunchIntent(this) ?: return
        runCatching { startActivity(i) }.onFailure { android.util.Log.w(AdminReceiver.TAG, "yoto: ${it.message}") }
    }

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

    companion object {
        private val AMBER = Color.rgb(0xF5, 0xB3, 0x35)
        private var lastBounce = 0L
        private val bounces = ArrayDeque<Long>()
        private var parked = false
        private var askedForPin = false
    }
}
