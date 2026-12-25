package com.uskali.spotkiosk

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.eviandalestudios.mustache.link.LogEvent
import com.eviandalestudios.mustache.link.Maintenance
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.UpdateStep
import com.eviandalestudios.mustache.link.WifiNetwork
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Maintenance from the parent's phone: the same things the Maintenance screen (AdminActivity) does,
 * with the paired phone's key in place of the PIN. Uninstalling Mustache OS isn't among them: it
 * can't be taken back from a distance.
 *
 * Called on connection threads, without the lock of [Controls].
 */
object RemoteMaintenance {
    private val main = Handler(Looper.getMainLooper())

    /** Why something wasn't done, in words for the parent. */
    private class Refusal(message: String) : Exception(message)

    /** null = not a Maintenance request. */
    fun answer(ctx: Context, phone: String, request: Request): Reply? = try {
        if (request == Request.GetWifi) Reply.Wifi(nearby(ctx))
        else if (act(ctx, phone, request)) Reply.Status(Controls.afterChange(ctx))
        else null
    } catch (e: Refusal) {
        Reply.Refused(e.message!!, Controls.afterChange(ctx))
    } catch (e: Exception) {
        Log.w(AdminReceiver.TAG, "maintenance from a phone: $e")
        Reply.Refused("That didn't work on the player.", Controls.afterChange(ctx))
    }

    /** False when [r] isn't about Maintenance. */
    private fun act(ctx: Context, phone: String, r: Request): Boolean {
        fun log(what: String) = Controls.log(ctx, LogEvent.Kind.MAINTENANCE, phone, what)
        fun setting() = Controls.log(ctx, LogEvent.Kind.RULES_CHANGED, phone)
        val prefs = Prefs(ctx)
        when (r) {
            is Request.Unlock -> {
                onMain {
                    if (r.on) unlock(ctx, KioskActivity.Opening.UNLOCKED) else SettingsAccess.relock(ctx)
                }
                log(if (r.on) "unlock" else "lock")
            }
            is Request.AllowInstalls -> {
                onMain {
                    Kiosk.setSetupMode(ctx, r.on)
                    if (r.on) KioskActivity.openUp(ctx, KioskActivity.Opening.PLAY_STORE)
                    else SettingsAccess.relock(ctx) // also closes the Play Store
                }
                log(if (r.on) "installs-on" else "installs-off")
            }
            is Request.AllowPc -> {
                onMain {
                    Kiosk.setAdbLocked(ctx, !r.on)
                    // Android's "Allow USB debugging?" question can't show while the player is locked.
                    if (r.on) unlock(ctx, KioskActivity.Opening.UNLOCKED)
                }
                log(if (r.on) "pc-on" else "pc-off")
            }
            Request.Restart -> {
                log("restart")
                // First the answer has to reach the phone.
                main.postDelayed({
                    runCatching { Kiosk.dpm(ctx).reboot(AdminReceiver.component(ctx)) }
                        .onFailure { Log.w(AdminReceiver.TAG, "restart: ${it.message}") }
                }, 1_500)
            }
            Request.CheckUpdate -> onMain { Updater.check() }
            is Request.InstallUpdate -> {
                val found = (Updater.state as? Updater.State.Available)?.release
                // Sent twice because the first answer got lost: it is already on its way.
                if (!Updater.busy) {
                    if (found == null || found.version != r.version) throw Refusal("Check for an update again first.")
                    onMain { Updater.install(ctx, found) }
                    log("update")
                }
            }
            is Request.SetLook -> { prefs.lightLook = r.light; setting() }
            is Request.SetOpenStraight -> {
                prefs.mode = if (r.on) Prefs.Mode.PASSTHROUGH else Prefs.Mode.SHELL
                setting()
            }
            is Request.SetMainApp -> {
                // The same apps Maintenance offers, so not the ways out of the lock.
                if (Controls.installedApps(ctx).none { it.pkg == r.pkg }) throw Refusal("That app isn't on the player.")
                onMain {
                    prefs.targetPackage = r.pkg // clears the policy stamp
                    Kiosk.applyPolicy(ctx)
                }
                setting()
            }
            is Request.SetFindMyPlayer -> {
                prefs.findMyPlayer = r.on
                Kiosk.applyLocation(ctx, r.on)
                setting()
            }
            is Request.SetPin -> {
                if (r.pin.length != PinDialogs.PIN_LENGTH || r.pin.any { it !in '0'..'9' }) throw Refusal("The PIN has to be 6 digits.")
                PinStore.set(ctx, r.pin)
                log("pin")
            }
            is Request.JoinWifi -> { join(ctx, r); log("wifi") }
            else -> return false
        }
        return true
    }

    private fun unlock(ctx: Context, what: KioskActivity.Opening) {
        SettingsAccess.beginWindow(ctx)
        KioskActivity.openUp(ctx, what)
    }

    /** Screens, alarms and the updater belong to the main thread. */
    private fun onMain(work: () -> Unit) {
        val task = FutureTask(work, Unit)
        main.post(task)
        task.get(5, TimeUnit.SECONDS)
    }

    fun state(ctx: Context): Maintenance {
        val prefs = Prefs(ctx)
        val update = Updater.state
        val connected = onWifi(ctx)
        return Maintenance(
            android = Build.VERSION.RELEASE,
            mainApp = prefs.targetPackage,
            openStraight = prefs.mode == Prefs.Mode.PASSTHROUGH,
            light = prefs.lightLook,
            findMyPlayer = prefs.findMyPlayer,
            pc = Kiosk.isAdbOn(ctx),
            installMin = minutes(Kiosk.setupRemainingMs(ctx)),
            unlockMin = minutes(SettingsAccess.remainingMs(ctx)),
            wifiConnected = connected,
            wifi = if (connected) runCatching { WifiNetworks(ctx).current() }.getOrNull() else null,
            joining = joining,
            wifiProblem = wifiProblem,
            update = when (update) {
                Updater.State.Idle -> UpdateStep.IDLE
                Updater.State.Checking -> UpdateStep.CHECKING
                Updater.State.UpToDate -> UpdateStep.LATEST
                is Updater.State.Available -> UpdateStep.READY
                is Updater.State.Downloading -> UpdateStep.DOWNLOADING
                Updater.State.Installing -> UpdateStep.INSTALLING
                is Updater.State.Failed -> UpdateStep.FAILED
            },
            updateVersion = (update as? Updater.State.Available)?.release?.version,
            updatePercent = (update as? Updater.State.Downloading)?.percent ?: 0,
            updateProblem = (update as? Updater.State.Failed)?.message,
        )
    }

    private fun minutes(ms: Long) = ((ms + 59_999) / 60_000).toInt()

    // ---- Wi-Fi ----

    private const val JOIN_MS = 30_000L
    private val wifiBusy = AtomicBoolean(false)
    @Volatile private var joining: String? = null
    @Volatile private var wifiProblem: String? = null

    @Suppress("DEPRECATION")
    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /** One at a time, with location on: without it Android neither lists networks nor names the current one. */
    private fun beginWifi(ctx: Context) {
        if (!wifiBusy.compareAndSet(false, true)) throw Refusal("The player is still busy with its Wi-Fi. Try again in a moment.")
        Kiosk.grantSelf(ctx)
        Kiosk.setScanLocation(ctx, true)
    }

    private fun endWifi(ctx: Context) {
        Kiosk.setScanLocation(ctx, false)
        wifiBusy.set(false)
    }

    /** The phone waits 8 seconds for an answer, so this takes 5 at most. */
    @Suppress("DEPRECATION")
    private fun nearby(ctx: Context): List<WifiNetwork> {
        beginWifi(ctx)
        try {
            val networks = WifiNetworks(ctx)
            if (!networks.wifi.isWifiEnabled) networks.wifi.setWifiEnabled(true)
            val until = System.nanoTime() + 5_000_000_000
            var asked = false
            var found = networks.nearby()
            // What Android saw last can be old. Give a fresh look 2 seconds, and longer if there is nothing yet.
            while (System.nanoTime() < until && (found.isEmpty() || System.nanoTime() < until - 3_000_000_000)) {
                if (!asked) asked = runCatching { networks.wifi.startScan() }.getOrDefault(false)
                Thread.sleep(500)
                found = networks.nearby()
            }
            val current = networks.current()
            val saved = networks.savedNames()
            return found.take(30).map {
                WifiNetwork(it.SSID, networks.security(it).name.lowercase(), networks.bars(it.level), it.SSID in saved, it.SSID == current)
            }
        } finally { endWifi(ctx) }
    }

    /**
     * Joins in the background, because the phone may be talking to us over the Wi-Fi that is about
     * to go. If it doesn't work out, the player goes back to the network it was on.
     */
    @Suppress("DEPRECATION")
    private fun join(ctx: Context, r: Request.JoinWifi) {
        val sec = WifiNetworks.Sec.entries.find { it.name.equals(r.security, ignoreCase = true) }
        val networks = WifiNetworks(ctx)
        if (sec == null || !networks.canJoin(sec)) throw Refusal("The player can't join that kind of network from here.")
        if (r.ssid.isEmpty() || r.ssid.toByteArray().size > 32) throw Refusal("That isn't a network name.")
        val password = r.password
        if (password != null && sec != WifiNetworks.Sec.OPEN && password.length !in WifiNetworks.minPassword(sec)..63)
            throw Refusal("That password is too short or too long.")
        beginWifi(ctx)
        joining = r.ssid
        wifiProblem = null
        thread(name = "wifi-join", isDaemon = true) {
            try {
                Thread.sleep(1_500) // first the answer has to reach the phone
                wifiProblem = tryJoin(networks, r.ssid, sec, password)
            } catch (e: Exception) {
                Log.w(AdminReceiver.TAG, "join: $e")
                wifiProblem = "Couldn't join ${r.ssid}."
            } finally {
                joining = null
                endWifi(ctx)
            }
        }
    }

    /** null when it worked, or what to tell the parent. */
    @Suppress("DEPRECATION")
    private fun tryJoin(networks: WifiNetworks, ssid: String, sec: WifiNetworks.Sec, password: String?): String? {
        if (!networks.wifi.isWifiEnabled) { networks.wifi.setWifiEnabled(true); Thread.sleep(3_000) }
        val before = networks.current()
        if (before == ssid) return null
        val known = networks.savedFor(ssid)
        if (known == null && password == null && sec != WifiNetworks.Sec.OPEN) return "$ssid needs a password."
        val new = known == null || password != null
        val id = if (new) networks.save(ssid, sec, password) else known!!.networkId
        if (id == -1) return "Couldn't save $ssid."
        networks.wifi.disconnect()
        networks.connect(id)
        val until = System.nanoTime() + JOIN_MS * 1_000_000
        while (System.nanoTime() < until) {
            Thread.sleep(500)
            if (networks.current() == ssid) {
                // Joining one network switches the others off; home should still work when it is back in reach.
                enableOthers(networks, id)
                return null
            }
        }
        if (new) networks.wifi.removeNetwork(id)
        enableOthers(networks, id)
        val back = before?.let(networks::savedFor)
        if (back != null) networks.connect(back.networkId) else networks.wifi.reconnect()
        enableOthers(networks, back?.networkId ?: -1)
        return "Couldn't join $ssid. " + (if (new && sec != WifiNetworks.Sec.OPEN) "Check the password." else "It may be too far from the player.")
    }

    @Suppress("DEPRECATION")
    private fun enableOthers(networks: WifiNetworks, except: Int) =
        networks.saved().filter { it.networkId != except }.forEach { networks.wifi.enableNetwork(it.networkId, false) }
}
