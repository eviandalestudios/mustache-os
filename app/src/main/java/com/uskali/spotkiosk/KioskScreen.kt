package com.uskali.spotkiosk

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate

/**
 * Base of every Mustache OS screen. They are drawn for the G7 (320dp wide). A tablet gets the same
 * screens enlarged instead of tiny text on a big display, and may be held sideways; small players
 * stay upright, as the manifest says.
 */
abstract class KioskScreen : AppCompatActivity() {

    private var tablet = false
    private var light = false

    override fun attachBaseContext(base: Context) {
        light = Prefs(base).lightLook
        // Per screen, not for the whole app: that would restart the home screen behind Maintenance.
        delegate.localNightMode = if (light) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        val conf = base.resources.configuration
        // Same line as the layout-sw480dp folders. Phones and small players are 320 to 450dp.
        tablet = conf.smallestScreenWidthDp >= 480
        if (!tablet) { super.attachBaseContext(base); return }
        // As if the short side were 400dp: a Tab A7 Lite (601dp) draws everything 1.5 times larger.
        val scale = (conf.smallestScreenWidthDp / 400f).coerceIn(1f, 2f)
        val larger = Configuration().apply { densityDpi = (conf.densityDpi * scale).toInt() }
        super.attachBaseContext(base.createConfigurationContext(larger))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_SpotKiosk_Screen)
        super.onCreate(savedInstanceState)
        // Follows the player's own auto-rotate setting.
        if (tablet) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Lists (Maintenance, Wi-Fi, ...) stay a readable width on a tablet held sideways.
        val page = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ScrollView ?: return
        val widest = (MAX_LIST_DP * resources.displayMetrics.density).toInt()
        page.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val side = ((right - left - widest) / 2).coerceAtLeast(0)
            if (v.paddingLeft != side) v.post { v.setPadding(side, 0, side, 0) }
        }
    }

    /**
     * Screens behind the PIN close by themselves when nobody has touched them for this long, so a
     * player that was put down open doesn't stay open. 0 = never (the home screen).
     */
    protected open val idleCloseMs: Long get() = 0L

    /** Nobody touched the screen for [idleCloseMs]. */
    protected open fun onIdle() = finish()

    private val idleHandler = Handler(Looper.getMainLooper())
    private val idle = Runnable { if (showing && !isFinishing && !isDestroyed) onIdle() }
    private var showing = false

    /** Starts the wait again: someone is here. */
    protected fun stayOpen() {
        idleHandler.removeCallbacks(idle)
        if (showing && idleCloseMs > 0) idleHandler.postDelayed(idle, idleCloseMs)
    }

    override fun onResume() { super.onResume(); showing = true; stayOpen() }
    override fun onPause() { super.onPause(); showing = false; idleHandler.removeCallbacks(idle) }
    override fun onUserInteraction() { super.onUserInteraction(); stayOpen() }

    /** A question or list on top takes the touches; its coming and going counts as someone being here. */
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); stayOpen() }

    /** Light or dark was changed while this screen was in the background: it has to be drawn again. */
    val outdatedLook: Boolean get() = light != Prefs(this).lightLook

    /** Width for the PIN and password cards: most of a small screen, not of a wide one. */
    val cardWidth: Int get() = minOf(
        resources.displayMetrics.widthPixels * 0.88f, MAX_CARD_DP * resources.displayMetrics.density
    ).toInt()

    /**
     * Shows a question or list. Android's own dialog width for tablets is for a screen that isn't
     * enlarged; here it would run off the edge.
     */
    fun showDialog(b: AlertDialog.Builder): AlertDialog = b.show().also {
        if (tablet) it.window?.setLayout(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT)
    }

    companion object {
        private const val MAX_LIST_DP = 480
        private const val MAX_CARD_DP = 330
    }
}
