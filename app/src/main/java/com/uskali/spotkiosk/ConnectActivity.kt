package com.uskali.spotkiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/**
 * Base for the Mustache OS Wi-Fi and Bluetooth pages. These replace the system Settings pages the
 * home-screen buttons used to open: on some players (the G7) Back from those went up to the full
 * Settings menu. These pages are ours, so Back and Done only ever lead home.
 *
 * Android's own pages are still one tap away under "More options", behind the grown-ups PIN.
 */
abstract class ConnectActivity : KioskScreen() {

    protected abstract val pageTitle: String
    protected abstract val settingsTarget: SettingsTarget
    protected abstract fun neededPermissions(): List<String>
    protected abstract fun render()

    protected val pins = PinDialogs(this)
    protected lateinit var list: LinearLayout
    protected lateinit var listEmpty: TextView
    protected lateinit var status: TextView
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connect)
        list = findViewById(R.id.list)
        listEmpty = findViewById(R.id.list_empty)
        status = findViewById(R.id.connect_status)
        findViewById<TextView>(R.id.connect_title).text = pageTitle
        findViewById<View>(R.id.btn_done).setOnClickListener { finish() }
        findViewById<TextView>(R.id.hint_more).text =
            "Opens Android's own $pageTitle settings for 10 minutes. Needs the grown-ups PIN."
        findViewById<View>(R.id.row_more).setOnClickListener {
            pins.unlock("Grown-ups") { SettingsAccess.openSettings(this, settingsTarget) }
        }
        // Device owner grants these silently. Asking is only for a player that isn't set up yet:
        // on one that is, Android answers every question with no.
        Kiosk.grantSelf(this)
        val missing = neededPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty() && !Kiosk.isOwner(this)) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onPermissionsReady()
    }

    /** Called when permissions may have changed; subclasses restart scans here. */
    protected open fun onPermissionsReady() = render()

    protected fun hasPermissions() =
        neededPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onStart() {
        super.onStart()
        // Android only reports nearby networks and devices while location is on. Turn it on just
        // while this page is open (unless "Find my player" keeps it on anyway).
        ContextCompat.registerReceiver(this, locationOn, IntentFilter(LocationManager.MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        Kiosk.setScanLocation(this, true)
        window.decorView.postDelayed(lookAgain, 1_000)
    }

    /**
     * Location comes on a moment after we ask for it, and until then Android refuses to list
     * anything. On the Tab A7 Lite it can even refuse just after it said location is on.
     */
    protected open fun onLocationReady() = render()
    private val lookAgain = Runnable { onLocationReady() }
    private val locationOn = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = onLocationReady()
    }

    override fun onResume() {
        super.onResume()
        if (Kiosk.isOwner(this) && !Kiosk.setupActive(this) && !SettingsAccess.isWindowOpen(this)) {
            runCatching { startLockTask() }
        }
        render()
    }

    override fun onStop() {
        super.onStop()
        window.decorView.removeCallbacks(lookAgain)
        runCatching { unregisterReceiver(locationOn) }
        Kiosk.setScanLocation(this, false)
        // Leaving (Home, or grown-ups opened Android settings): don't linger in the back stack.
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        pins.dismiss()
        dialog?.dismiss()
        super.onDestroy()
    }

    // ---- small UI helpers, in the Maintenance row style ----

    protected fun setPower(title: String, on: Boolean?, onClick: () -> Unit) {
        findViewById<TextView>(R.id.title_power).text = title
        findViewById<TextView>(R.id.val_power).apply {
            text = when (on) { true -> "ON"; false -> "OFF"; null -> "…" }
            setTextColor(getColor(if (on == true) R.color.mo_accent else R.color.mo_text_2))
        }
        findViewById<View>(R.id.row_power).setOnClickListener { onClick() }
    }

    protected fun setScan(title: String, visible: Boolean, onClick: () -> Unit) {
        val row = findViewById<View>(R.id.row_scan)
        row.visibility = if (visible) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.title_scan).text = title
        row.setOnClickListener { onClick() }
    }

    protected fun setSection(title: String) {
        findViewById<TextView>(R.id.section_list).text = title
    }

    protected fun clearList(emptyText: String?) {
        list.removeAllViews()
        listEmpty.text = emptyText ?: ""
        listEmpty.visibility = if (emptyText != null) View.VISIBLE else View.GONE
    }

    protected fun addSubsection(title: String) {
        val tv = layoutInflater.inflate(R.layout.connect_subsection, list, false) as TextView
        tv.text = title
        list.addView(tv)
    }

    protected fun addRow(
        title: String, hint: String?, value: String?, valueColor: Int = R.color.mo_text_2,
        highlight: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit,
    ) {
        val row = layoutInflater.inflate(R.layout.connect_row, list, false)
        row.findViewById<TextView>(R.id.row_title).apply {
            text = title
            if (highlight) setTextColor(getColor(R.color.mo_accent))
        }
        row.findViewById<TextView>(R.id.row_hint).apply {
            text = hint ?: ""; visibility = if (hint == null) View.GONE else View.VISIBLE
        }
        row.findViewById<TextView>(R.id.row_value).apply {
            text = value ?: ""; setTextColor(getColor(valueColor))
        }
        row.setOnClickListener { onClick() }
        if (onLong != null) row.setOnLongClickListener { onLong(); true }
        list.addView(row)
    }

    protected fun confirm(title: String, message: String?, action: String, onYes: () -> Unit) {
        dialog?.dismiss()
        dialog = showDialog(AlertDialog.Builder(this).setTitle(title).apply { if (message != null) setMessage(message) }
            .setPositiveButton(action) { _, _ -> onYes() }
            .setNegativeButton("Cancel", null))
    }

    protected fun choose(title: String, options: List<Pair<String, () -> Unit>>) {
        dialog?.dismiss()
        dialog = showDialog(AlertDialog.Builder(this).setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .setNegativeButton("Cancel", null))
    }

    protected fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    protected val sdk get() = Build.VERSION.SDK_INT
}
