package com.uskali.spotkiosk

import android.Manifest
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.wifi.ScanResult
import android.net.wifi.SupplicantState
import android.net.wifi.WifiConfiguration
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

/**
 * Mustache OS Wi-Fi page: on/off, nearby networks, join with a password, forget.
 * Uses the device-owner exemption for WifiManager's network APIs (deprecated for normal apps
 * since Android 10, still allowed for the device owner).
 */
@Suppress("DEPRECATION")
class WifiActivity : ConnectActivity() {

    override val pageTitle = "Wi-Fi"
    override val settingsTarget = SettingsTarget.WIFI

    private lateinit var wifi: WifiManager
    private var pendingSsid: String? = null
    private var pwDialog: Dialog? = null

    enum class Sec { OPEN, WEP, PSK, SAE, EAP }

    override fun neededPermissions() = listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onCreate(savedInstanceState: Bundle?) {
        wifi = applicationContext.getSystemService(WifiManager::class.java)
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

    private fun connectedSsid(): String? {
        val info = wifi.connectionInfo ?: return null
        if (info.networkId == -1 || info.supplicantState != SupplicantState.COMPLETED) return null
        return info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != WifiManager.UNKNOWN_SSID }
    }

    private fun saved(): List<WifiConfiguration> =
        runCatching { wifi.configuredNetworks.orEmpty() }.getOrDefault(emptyList())

    private fun savedFor(ssid: String) = saved().firstOrNull { it.SSID?.removeSurrounding("\"") == ssid }

    override fun render() {
        val on = wifi.isWifiEnabled
        setPower("Wi-Fi", on) {
            val ok = runCatching { wifi.setWifiEnabled(!on) }.getOrDefault(false)
            if (!ok) toast("Couldn't turn Wi-Fi ${if (on) "off" else "on"}")
            render()
        }
        val current = connectedSsid()
        status.text = when {
            !on -> "Wi-Fi is off."
            current != null -> "Connected to $current."
            pendingSsid != null -> "Joining $pendingSsid…"
            else -> "Not connected. Pick a network below."
        }
        setScan("Look again", on) { scan(); toast("Looking for networks…") }
        if (!on) { clearList("Turn Wi-Fi on to see networks."); return }
        if (!hasPermissions()) { clearList("Mustache OS needs location permission to list networks."); return }

        val savedSsids = saved().mapNotNull { it.SSID?.removeSurrounding("\"") }.toSet()
        val nets = runCatching { wifi.scanResults.orEmpty() }.getOrDefault(emptyList())
            .filter { !it.SSID.isNullOrBlank() }
            .groupBy { it.SSID }
            .map { (_, v) -> v.maxBy { it.level } }
            .sortedWith(compareByDescending<ScanResult> { it.SSID == current }
                .thenByDescending { it.SSID in savedSsids }
                .thenByDescending { it.level })
        clearList(if (nets.isEmpty()) "Looking for networks…" else null)
        nets.forEach { r ->
            val ssid = r.SSID
            val sec = security(r)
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

    private fun security(r: ScanResult): Sec {
        val c = r.capabilities ?: ""
        return when {
            c.contains("EAP") && !c.contains("PSK") && !c.contains("SAE") -> Sec.EAP
            c.contains("PSK") -> Sec.PSK          // includes WPA2/WPA3 transition networks
            c.contains("SAE") -> Sec.SAE
            c.contains("WEP") -> Sec.WEP
            else -> Sec.OPEN
        }
    }

    private fun bars(level: Int): String {
        val n = WifiManager.calculateSignalLevel(level, 4) + 1 // 1..4
        return "●".repeat(n) + "○".repeat(4 - n)
    }

    private fun joinSaved(ssid: String) {
        val cfg = savedFor(ssid) ?: return
        pendingSsid = ssid
        wifi.enableNetwork(cfg.networkId, true)
        wifi.reconnect()
        render()
    }

    private fun join(ssid: String, sec: Sec, password: String?) {
        if (sec == Sec.SAE && sdk < 29) { toast("This player is too old for WPA3-only networks."); return }
        val cfg = WifiConfiguration().apply {
            SSID = "\"$ssid\""
            when (sec) {
                Sec.OPEN -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                Sec.WEP -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    val hex = password!!.length in setOf(10, 26, 58) && password.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
                    wepKeys[0] = if (hex) password else "\"$password\""
                    wepTxKeyIndex = 0
                }
                Sec.PSK -> preSharedKey = "\"$password\""
                Sec.SAE -> {
                    if (sdk >= 30) setSecurityParams(WifiConfiguration.SECURITY_TYPE_SAE)
                    else allowedKeyManagement.set(WifiConfiguration.KeyMgmt.SAE)
                    preSharedKey = "\"$password\""
                }
                Sec.EAP -> return
            }
        }
        // Replace any older saved copy (e.g. a changed password).
        savedFor(ssid)?.let { wifi.removeNetwork(it.networkId) }
        val id = wifi.addNetwork(cfg)
        if (id == -1) { toast("Couldn't save $ssid"); return }
        pendingSsid = ssid
        wifi.disconnect()
        wifi.enableNetwork(id, true)
        wifi.reconnect()
        render()
    }

    /** Grown-ups only: a kid forgetting the home network would stop the music. */
    private fun forget(ssid: String) = pins.unlock("Forget $ssid") {
        val cfg = savedFor(ssid)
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
            val min = if (sec == Sec.WEP) 5 else 8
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
