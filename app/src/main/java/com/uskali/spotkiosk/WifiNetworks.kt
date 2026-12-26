package com.uskali.spotkiosk

import android.content.Context
import android.net.wifi.ScanResult
import android.net.wifi.SupplicantState
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build

/**
 * The player's Wi-Fi, for the Wi-Fi page and for the parent's phone.
 * Uses the device-owner exemption for WifiManager's network APIs (deprecated for normal apps
 * since Android 10, still allowed for the device owner).
 */
@Suppress("DEPRECATION")
class WifiNetworks(ctx: Context) {
    enum class Sec { OPEN, WEP, PSK, SAE, EAP }

    val wifi: WifiManager = ctx.applicationContext.getSystemService(WifiManager::class.java)

    fun current(): String? {
        val info = wifi.connectionInfo ?: return null
        if (info.networkId == -1 || info.supplicantState != SupplicantState.COMPLETED) return null
        return info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != WifiManager.UNKNOWN_SSID }
    }

    fun saved(): List<WifiConfiguration> =
        runCatching { wifi.configuredNetworks.orEmpty() }.getOrDefault(emptyList())

    fun savedFor(ssid: String) = saved().firstOrNull { it.SSID?.removeSurrounding("\"") == ssid }

    fun savedNames(): Set<String> = saved().mapNotNull { it.SSID?.removeSurrounding("\"") }.toSet()

    /** One per name, the strongest: the connected one first, then the saved ones. */
    fun nearby(): List<ScanResult> {
        val current = current()
        val saved = savedNames()
        return runCatching { wifi.scanResults.orEmpty() }.getOrDefault(emptyList())
            .filter { !it.SSID.isNullOrBlank() }
            .groupBy { it.SSID }
            .map { (_, v) -> v.maxBy { it.level } }
            .sortedWith(compareByDescending<ScanResult> { it.SSID == current }
                .thenByDescending { it.SSID in saved }
                .thenByDescending { it.level })
    }

    fun security(r: ScanResult): Sec {
        val c = r.capabilities ?: ""
        return when {
            c.contains("EAP") && !c.contains("PSK") && !c.contains("SAE") -> Sec.EAP
            c.contains("PSK") -> Sec.PSK          // includes WPA2/WPA3 transition networks
            c.contains("SAE") -> Sec.SAE
            c.contains("WEP") -> Sec.WEP
            else -> Sec.OPEN
        }
    }

    /** 1 to 4. */
    fun bars(level: Int): Int = WifiManager.calculateSignalLevel(level, 4) + 1

    fun canJoin(sec: Sec) = sec != Sec.EAP && !(sec == Sec.SAE && Build.VERSION.SDK_INT < 29)

    /** Saves a network, in place of an older copy (a changed password, say). Its id, or -1. */
    fun save(ssid: String, sec: Sec, password: String?): Int {
        if (!canJoin(sec)) return -1
        val cfg = WifiConfiguration().apply {
            SSID = "\"$ssid\""
            when (sec) {
                Sec.WEP -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    val hex = password!!.length in setOf(10, 26, 58) && password.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
                    wepKeys[0] = if (hex) password else "\"$password\""
                    wepTxKeyIndex = 0
                }
                Sec.PSK -> preSharedKey = "\"$password\""
                Sec.SAE -> {
                    if (Build.VERSION.SDK_INT >= 30) setSecurityParams(WifiConfiguration.SECURITY_TYPE_SAE)
                    else allowedKeyManagement.set(WifiConfiguration.KeyMgmt.SAE)
                    preSharedKey = "\"$password\""
                }
                else -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            }
        }
        savedFor(ssid)?.let { wifi.removeNetwork(it.networkId) }
        return wifi.addNetwork(cfg)
    }

    fun connect(id: Int) {
        wifi.enableNetwork(id, true)
        wifi.reconnect()
    }

    companion object {
        fun minPassword(sec: Sec) = if (sec == Sec.WEP) 5 else 8
    }
}
