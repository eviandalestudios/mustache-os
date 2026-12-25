package com.uskali.spotkiosk

import android.Manifest
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.wifi.WifiManager
import android.os.Bundle
import android.text.InputType
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.uskali.spotkiosk.WifiNetworks.Sec

/** Mustache OS Wi-Fi page: on/off, nearby networks, join with a password, forget. */
@Suppress("DEPRECATION")
class WifiActivity : ConnectActivity() {

    override val pageTitle = "Wi-Fi"
    override val settingsTarget = SettingsTarget.WIFI

    private lateinit var networks: WifiNetworks
    private val wifi get() = networks.wifi
    private var pendingSsid: String? = null
    private var pwDialog: Dialog? = null

    override fun neededPermissions() = listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onCreate(savedInstanceState: Bundle?) {
        networks = WifiNetworks(this)
        super.onCreate(savedInstanceState)
        setSection("Networks nearby")
    }

    override fun onStart() {
        super.onStart()
        val f = IntentFilter().apply {
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        scan()
    }

    override fun onStop() {
        runCatching { unregisterReceiver(receiver) }
        super.onStop()
    }

    override fun onDestroy() {
        pwDialog?.dismiss()
        super.onDestroy()
    }

    override fun onPermissionsReady() { scan(); render() }
    override fun onLocationReady() { scan(); render() }

    private fun scan() {
        if (wifi.isWifiEnabled && hasPermissions()) runCatching { wifi.startScan() }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == WifiManager.SUPPLICANT_STATE_CHANGED_ACTION &&
                i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, 0) == WifiManager.ERROR_AUTHENTICATING) {
                pendingSsid?.let { toast("Couldn't join $it. Check the password.", long = true) }
                pendingSsid = null
            }
            if (i.action == WifiManager.WIFI_STATE_CHANGED_ACTION && wifi.isWifiEnabled) scan()
            render()
        }
    }

    override fun render() {
        val on = wifi.isWifiEnabled
        setPower("Wi-Fi", on) {
            val ok = runCatching { wifi.setWifiEnabled(!on) }.getOrDefault(false)
            if (!ok) toast("Couldn't turn Wi-Fi ${if (on) "off" else "on"}")
            render()
        }
        val current = networks.current()
        status.text = when {
            !on -> "Wi-Fi is off."
            current != null -> "Connected to $current."
            pendingSsid != null -> "Joining $pendingSsid…"
            else -> "Not connected. Pick a network below."
        }
        setScan("Look again", on) { scan(); toast("Looking for networks…") }
        if (!on) { clearList("Turn Wi-Fi on to see networks."); return }
        if (!hasPermissions()) { clearList("Mustache OS needs location permission to list networks."); return }

        val savedSsids = networks.savedNames()
        val nets = networks.nearby()
        clearList(if (nets.isEmpty()) "Looking for networks…" else null)
        nets.forEach { r ->
            val ssid = r.SSID
            val sec = networks.security(r)
            val isCurrent = ssid == current
            val isSaved = ssid in savedSsids
            val hint = when {
                isCurrent -> "Connected"
                isSaved -> "Saved"
                sec == Sec.OPEN -> "Open"
                sec == Sec.EAP -> "Work or school sign-in (use More options)"
                else -> "Password"
            }
            addRow(ssid, hint, bars(r.level), if (isCurrent) R.color.mo_accent else R.color.mo_text_2,
                highlight = isCurrent,
                onLong = if (isSaved) ({ forget(ssid) }) else null
            ) { onTap(ssid, sec, isCurrent, isSaved) }
        }
    }

    private fun onTap(ssid: String, sec: Sec, isCurrent: Boolean, isSaved: Boolean) {
        when {
            isCurrent -> choose(ssid, listOf("Forget this network" to { forget(ssid) }))
            isSaved -> choose(ssid, listOf("Connect" to { joinSaved(ssid) }, "Forget this network" to { forget(ssid) }))
            sec == Sec.EAP -> toast("This network needs a work or school sign-in. Use More options.", long = true)
            sec == Sec.OPEN -> join(ssid, sec, null)
            else -> askPassword(ssid, sec)
        }
    }

    private fun bars(level: Int): String {
        val n = networks.bars(level)
        return "●".repeat(n) + "○".repeat(4 - n)
    }

    private fun joinSaved(ssid: String) {
        val cfg = networks.savedFor(ssid) ?: return
        pendingSsid = ssid
        networks.connect(cfg.networkId)
        render()
    }

    private fun join(ssid: String, sec: Sec, password: String?) {
        if (sec == Sec.SAE && sdk < 29) { toast("This player is too old for WPA3-only networks."); return }
        if (!networks.canJoin(sec)) return
        val id = networks.save(ssid, sec, password)
        if (id == -1) { toast("Couldn't save $ssid"); return }
        pendingSsid = ssid
        wifi.disconnect()
        networks.connect(id)
        render()
    }

    /** Grown-ups only: a kid forgetting the home network would stop the music. */
    private fun forget(ssid: String) = pins.unlock("Forget $ssid") {
        val cfg = networks.savedFor(ssid)
        if (cfg == null || !wifi.removeNetwork(cfg.networkId)) toast("Couldn't forget $ssid. Try More options.")
        else toast("Forgot $ssid")
        render()
    }

    private fun askPassword(ssid: String, sec: Sec) {
        pwDialog?.dismiss()
        val view = layoutInflater.inflate(R.layout.dialog_wifi_password, null)
        view.findViewById<TextView>(R.id.pw_title).text = ssid
        val input = view.findViewById<EditText>(R.id.pw_input)
        val d = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(view)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT)
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        view.findViewById<CheckBox>(R.id.pw_show).setOnCheckedChangeListener { _, show ->
            input.inputType = InputType.TYPE_CLASS_TEXT or
                if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            input.setSelection(input.text.length)
        }
        fun submit() {
            val pw = input.text.toString()
            val min = WifiNetworks.minPassword(sec)
            if (pw.length < min) { input.error = "At least $min characters"; return }
            d.dismiss()
            join(ssid, sec, pw)
        }
        view.findViewById<TextView>(R.id.pw_ok).setOnClickListener { submit() }
        view.findViewById<TextView>(R.id.pw_cancel).setOnClickListener { d.dismiss() }
        input.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { submit(); true } else false }
        pwDialog = d
        d.show()
        input.requestFocus()
    }
}
