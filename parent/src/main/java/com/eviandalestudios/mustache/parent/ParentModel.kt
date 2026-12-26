package com.eviandalestudios.mustache.parent

import android.app.Application
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eviandalestudios.mustache.link.LogEvent
import com.eviandalestudios.mustache.link.NotPairedException
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.PlayerStatus
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.Rules
import com.eviandalestudios.mustache.link.WifiNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Reach { LOOKING, OK, AWAY, REMOVED }

class ParentModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val link = PlayerLink(app)
    private val oneAtATime = Mutex()

    var players by mutableStateOf(store.load()); private set
    var selected by mutableStateOf(players.firstOrNull()?.pairing?.id); private set
    var reach by mutableStateOf(Reach.LOOKING); private set
    var log by mutableStateOf<List<LogEvent>?>(null); private set
    /** One line for the bottom of the screen. */
    var message by mutableStateOf<String?>(null)
    /** A scanned code that didn't work over Wi-Fi: ask whether to try Bluetooth. */
    var bluetoothOffer by mutableStateOf<String?>(null)
    val bluetoothAllowed get() = link.bluetooth.allowed()
    var overBluetooth by mutableStateOf(false); private set

    /** The networks around the player, once it has looked. */
    var wifi by mutableStateOf<List<WifiNetwork>?>(null); private set

    val player: Player? get() = players.find { it.pairing.id == selected }

    fun select(id: String) { selected = id; reach = Reach.LOOKING; log = null; wifi = null; refresh() }

    fun pair(code: String, bluetooth: Boolean = false) {
        val p = Pairing.decode(code)
        if (p == null) { message = "That isn't a Mustache OS pairing code."; return }
        reach = Reach.LOOKING
        viewModelScope.launch {
            try {
                val (reply, where) = link.call(p, Request.Hello(phoneName()), bluetooth)
                val status = (reply as? Reply.Status)?.status ?: throw IllegalStateException()
                // Scanning the same player again replaces the old pairing.
                val old = players.find { it.pairing.player == p.player }
                val new = Player(where, old?.name ?: p.name, status, System.currentTimeMillis())
                keep(players.filter { it.pairing.player != p.player && !it.isSample } + new)
                selected = p.id; reach = Reach.OK
            } catch (e: CancellationException) {
                throw e
            } catch (_: NotPairedException) {
                message = "That code has expired. Scan the one on the player's screen now."
            } catch (_: Exception) {
                if (!BluetoothPhone.POSSIBLE) message = "Couldn't reach the player. Check that this phone is on the same Wi-Fi, then scan again."
                else if (!bluetooth) bluetoothOffer = code
                else message = "Couldn't reach the player. Check that this phone is on the same Wi-Fi, or close to the player with Bluetooth on, then scan again."
            }
        }
    }

    /** A pretend player to look around with. Nothing it does reaches a real one. */
    fun trySample() {
        val sample = SamplePlayer(phoneName())
        link.sample = sample
        val status = (sample.answer(Request.GetStatus) as Reply.Status).status
        val p = SamplePlayer.PAIRING
        keep(players.filter { !it.isSample } + Player(p, p.name, status, System.currentTimeMillis()))
        selected = p.id; reach = Reach.OK; log = null; wifi = null
    }

    /** Changes the rules here at once and on the player as soon as it answers. */
    fun change(edit: (Rules) -> Rules) {
        val p = player ?: return
        update(p.pairing.id) { it.copy(waiting = edit(it.rules)) }
        refresh()
    }

    fun giveTime(minutes: Int) = ask(Request.GiveTime(minutes)) {
        message = "Couldn't reach the player, so no extra time was given. Wake it up and try again."
    }

    fun limitVolume(percent: Int) = ask(Request.SetVolumeLimit(percent)) {
        message = "Couldn't reach the player, so the volume limit didn't change. Wake it up and try again."
    }

    /** Everything [pkg] may use on the player, by the names in APP_PERMISSIONS. */
    fun allowToUse(pkg: String, may: List<String>) = ask(Request.SetAppPermissions(pkg, may)) {
        message = "Couldn't reach the player, so nothing changed. Wake it up and try again."
    }

    /** Bedtime and limits go by the player's clock: put it in the time zone this phone is in. */
    fun useThisTimeZone() = ask(Request.SetTimeZone(java.time.ZoneId.systemDefault().id)) {
        message = "Couldn't reach the player, so its clock didn't change. Wake it up and try again."
    }

    /** Something from Maintenance. Never kept for later: unlocking should happen now or not at all. */
    fun maintain(request: Request, done: String? = null) = ask(request, { done?.let { message = it } }) {
        message = "Couldn't reach the player, so nothing changed. Wake it up and try again."
    }

    fun lookForWifi() {
        val p = player ?: return
        wifi = null
        viewModelScope.launch {
            oneAtATime.withLock {
                try {
                    // Wi-Fi that was off needs more time to find something than the player may take for one answer.
                    var reply = link.call(p.pairing, Request.GetWifi, p.rules.bluetooth).first
                    var more = 2
                    while (more-- > 0 && (reply as? Reply.Wifi)?.networks?.isEmpty() == true)
                        reply = link.call(p.pairing, Request.GetWifi, p.rules.bluetooth).first
                    if (selected != p.pairing.id) return@withLock
                    if (reply is Reply.Refused) message = reply.message
                    wifi = (reply as? Reply.Wifi)?.networks ?: emptyList()
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    if (selected == p.pairing.id) { wifi = emptyList(); message = "Couldn't reach the player. Wake it up and try again." }
                }
            }
        }
    }

    /** Sends waiting changes, or just asks how things are. */
    fun refresh() = ask(null) {}

    /** The regular check. A slow one isn't overtaken by the next. */
    fun poll() { if (!oneAtATime.isLocked) refresh() }

    fun loadLog() {
        val p = player ?: return
        viewModelScope.launch {
            oneAtATime.withLock {
                try {
                    val reply = link.call(p.pairing, Request.GetLog, p.rules.bluetooth).first
                    if (reply is Reply.Log && selected == p.pairing.id) log = reply.events
                } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            }
        }
    }

    fun rename(name: String) { player?.let { p -> update(p.pairing.id) { it.copy(name = name.trim().ifEmpty { it.name }) } } }

    fun forget() {
        val p = player ?: return
        viewModelScope.launch {
            val told = runCatching { link.call(p.pairing, Request.Unpair, p.rules.bluetooth) }.isSuccess
            keep(players.filter { it.pairing.id != p.pairing.id })
            selected = players.firstOrNull()?.pairing?.id
            if (!told && reach != Reach.REMOVED)
                message = "Removed here. The player couldn't be reached, so also remove this phone there: Maintenance, Parent phone."
            reach = Reach.LOOKING
        }
    }

    private fun ask(request: Request?, onDone: () -> Unit = {}, onAway: () -> Unit) {
        val id = selected ?: return
        viewModelScope.launch {
            oneAtATime.withLock {
                val p = players.find { it.pairing.id == id } ?: return@withLock
                // The player's own setting counts too: until it hears "off", it still answers.
                val bt = p.rules.bluetooth || p.status?.rules?.bluetooth == true
                try {
                    // Waiting changes always go first, so extra time lands on the newest rules.
                    p.waiting?.let { take(id, it, link.call(p.pairing, Request.SetRules(it), bt)) }
                    if (request != null || p.waiting == null) {
                        val answer = link.call(p.pairing, request ?: Request.GetStatus, bt)
                        take(id, null, answer)
                        if (answer.first is Reply.Status) onDone()
                    }
                    if (selected == id) { reach = Reach.OK; overBluetooth = link.isBluetooth }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: NotPairedException) {
                    if (selected == id) reach = Reach.REMOVED
                } catch (_: Exception) {
                    if (selected == id) { reach = Reach.AWAY; onAway() }
                }
            }
        }
    }

    private fun take(id: String, sent: Rules?, answer: Pair<Reply, Pairing>) {
        val (reply, where) = answer
        val status: PlayerStatus = when (reply) {
            is Reply.Status -> reply.status
            is Reply.Conflict -> {
                message = "The rules were changed on another phone. This is what the player has now."
                reply.status
            }
            is Reply.Refused -> { message = reply.message; reply.status }
            is Reply.Error -> throw NotPairedException()
            else -> return
        }
        update(id) {
            val waiting = when {
                it.waiting == null || reply is Reply.Conflict || it.waiting == sent -> null
                // Changed again while the last change was on its way.
                else -> it.waiting.copy(rev = status.rules.rev)
            }
            it.copy(pairing = where, status = status, seenAt = System.currentTimeMillis(), waiting = waiting)
        }
    }

    private fun update(id: String, f: (Player) -> Player) = keep(players.map { if (it.pairing.id == id) f(it) else it })
    private fun keep(v: List<Player>) { players = v; store.save(v) }

    private fun phoneName(): String =
        Settings.Global.getString(getApplication<Application>().contentResolver, "device_name") ?: Build.MODEL
}
