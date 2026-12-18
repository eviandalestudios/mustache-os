package com.uskali.spotkiosk

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Mustache OS Bluetooth page: on/off, paired headphones and speakers (connect, disconnect,
 * forget), and pairing new ones.
 *
 * Pairing: most headphones pair without any prompt. Devices that do ask for a code get Android's
 * pairing popup, which lives in the Settings app, so Settings is allowed in lock task only while a
 * pairing is in progress (and taken off again when it ends, after 60 s, or when we leave).
 */
@SuppressLint("MissingPermission") // checked via hasPermissions(); device owner grants them
class BluetoothActivity : ConnectActivity() {

    override val pageTitle = "Bluetooth"
    override val settingsTarget = SettingsTarget.BLUETOOTH

    private var adapter: BluetoothAdapter? = null
    private val proxies = mutableMapOf<Int, BluetoothProfile>()
    private val found = linkedMapOf<String, BluetoothDevice>()
    private val handler = Handler(Looper.getMainLooper())
    private var pairing: BluetoothDevice? = null
    private val endPairing = Runnable { stopPairingWindow() }

    override fun neededPermissions() =
        if (sdk >= 31) listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onCreate(savedInstanceState: Bundle?) {
        adapter = getSystemService(BluetoothManager::class.java)?.adapter
        super.onCreate(savedInstanceState)
        setSection("Your devices")
    }

    override fun onStart() {
        super.onStart()
        val f = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        openProxies()
    }

    override fun onStop() {
        runCatching { unregisterReceiver(receiver) }
        runCatching { adapter?.cancelDiscovery() }
        stopPairingWindow()
        proxies.forEach { (p, proxy) -> runCatching { adapter?.closeProfileProxy(p, proxy) } }
        proxies.clear()
        super.onStop()
    }

    override fun onPermissionsReady() { openProxies(); render() }

    private fun openProxies() {
        val a = adapter ?: return
        if (!hasPermissions() || !a.isEnabled) return
        listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).filter { it !in proxies }.forEach { p ->
            runCatching {
                a.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { proxies[profile] = proxy; render() }
                    override fun onServiceDisconnected(profile: Int) { proxies.remove(profile); render() }
                }, p)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (adapter?.isEnabled == true) openProxies() else { proxies.clear(); found.clear() }
                }
                BluetoothDevice.ACTION_FOUND -> {
                    @Suppress("DEPRECATION")
                    val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (d != null && !d.name.isNullOrBlank()) found[d.address] = d
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    @Suppress("DEPRECATION")
                    val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val state = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    if (d != null && d.address == pairing?.address && state != BluetoothDevice.BOND_BONDING) {
                        stopPairingWindow()
                        if (state == BluetoothDevice.BOND_BONDED) { toast("Paired with ${name(d)}"); connect(d, quiet = true) }
                        else toast("Couldn't pair with ${name(d)}. Put it in pairing mode and try again.", long = true)
                    }
                    if (d != null && state == BluetoothDevice.BOND_BONDED) found.remove(d.address)
                }
            }
            render()
        }
    }

    private fun name(d: BluetoothDevice): String =
        (if (sdk >= 30) d.alias else null)?.takeIf { it.isNotBlank() } ?: d.name ?: d.address

    private fun connectedAddresses(): Set<String> =
        proxies.values.flatMap { runCatching { it.connectedDevices }.getOrDefault(emptyList()) }.map { it.address }.toSet()

    override fun render() {
        val a = adapter
        if (a == null) {
            setPower("Bluetooth", false) { }
            status.text = "This player has no Bluetooth."
            setScan("", false) { }
            clearList(null)
            return
        }
        val on = a.isEnabled
        setPower("Bluetooth", on) { toggle(on) }
        if (!hasPermissions()) {
            status.text = "Mustache OS needs Bluetooth permission."
            setScan("", false) { }
            clearList(null)
            return
        }
        val connected = connectedAddresses()
        val bonded = runCatching { a.bondedDevices.orEmpty().toList() }.getOrDefault(emptyList())
            .sortedWith(compareByDescending<BluetoothDevice> { it.address in connected }.thenBy { name(it).lowercase() })
        val connectedNames = bonded.filter { it.address in connected }.map { name(it) }
        status.text = when {
            !on -> "Bluetooth is off."
            pairing != null -> "Pairing with ${name(pairing!!)}…"
            connectedNames.isNotEmpty() -> "Connected to ${connectedNames.joinToString(", ")}."
            else -> "Nothing connected. Turn your headphones on, or pair new ones below."
        }
        val scanning = on && runCatching { a.isDiscovering }.getOrDefault(false)
        setScan(if (scanning) "Looking for new devices…" else "Pair a new device", on) {
            if (scanning) return@setScan
            found.clear()
            if (runCatching { a.startDiscovery() }.getOrDefault(false))
                toast("Put your headphones or speaker in pairing mode", long = true)
            else toast("Couldn't look for devices")
            render()
        }
        if (!on) { clearList("Turn Bluetooth on to see your devices."); return }

        clearList(if (bonded.isEmpty()) "No devices paired yet." else null)
        bonded.forEach { d ->
            val isOn = d.address in connected
            addRow(name(d), if (isOn) "Connected" else "Paired", null,
                highlight = isOn, onLong = { forget(d) }) { onTapPaired(d, isOn) }
        }
        val nearby = found.values.filter { it.bondState != BluetoothDevice.BOND_BONDED }
        if (scanning || nearby.isNotEmpty()) {
            addSubsection("New devices nearby")
            if (nearby.isEmpty()) clearListHintOnly("Looking…")
            nearby.forEach { d ->
                addRow(name(d), if (d.address == pairing?.address) "Pairing…" else "Tap to pair", null) { pair(d) }
            }
        }
    }

    private fun clearListHintOnly(text: String) = addRow(text, null, null) { }

    private fun toggle(on: Boolean) {
        val a = adapter ?: return
        @Suppress("DEPRECATION")
        val ok = runCatching { if (on) a.disable() else a.enable() }.getOrDefault(false)
        if (!ok) toast("Couldn't turn Bluetooth ${if (on) "off" else "on"}. Grown-ups can use More options.", long = true)
        render()
    }

    private fun onTapPaired(d: BluetoothDevice, isOn: Boolean) {
        if (isOn) choose(name(d), listOf("Disconnect" to { disconnect(d) }, "Forget this device" to { forget(d) }))
        else choose(name(d), listOf("Connect" to { connect(d, quiet = false) }, "Forget this device" to { forget(d) }))
    }

    /** A2DP/headset connect is a hidden API; it works on older players (the G7). Elsewhere headphones reconnect on their own. */
    private fun connect(d: BluetoothDevice, quiet: Boolean) {
        runCatching { adapter?.cancelDiscovery() }
        val ok = proxies.values.map { p ->
            runCatching { p.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(p, d) as Boolean }.getOrDefault(false)
        }.any { it }
        if (!ok && !quiet) toast("Turn ${name(d)} off and on again. It should connect by itself.", long = true)
        render()
    }

    private fun disconnect(d: BluetoothDevice) {
        val ok = proxies.values.map { p ->
            runCatching { p.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(p, d) as Boolean }.getOrDefault(false)
        }.any { it }
        if (!ok) toast("Turn ${name(d)} off to disconnect it.", long = true)
        render()
    }

    /** Grown-ups only, like forgetting a Wi-Fi network. */
    private fun forget(d: BluetoothDevice) = pins.unlock("Forget ${name(d)}") {
        val ok = runCatching { d.javaClass.getMethod("removeBond").invoke(d) as Boolean }.getOrDefault(false)
        if (!ok) toast("Couldn't forget it here. Use More options.", long = true)
        render()
    }

    private fun pair(d: BluetoothDevice) {
        runCatching { adapter?.cancelDiscovery() }
        // Android's pairing popup (for devices that show a code) is part of the Settings app.
        Kiosk.setSettingsAllowed(this, true)
        pairing = d
        handler.removeCallbacks(endPairing)
        handler.postDelayed(endPairing, 60_000)
        if (!runCatching { d.createBond() }.getOrDefault(false)) {
            stopPairingWindow()
            toast("Couldn't start pairing with ${name(d)}")
        }
        render()
    }

    private fun stopPairingWindow() {
        handler.removeCallbacks(endPairing)
        if (pairing != null) Kiosk.setSettingsAllowed(this, false)
        pairing = null
    }
}
