package com.eviandalestudios.mustache.link

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Tolerant on purpose: phone and player are updated at different times. A value this side doesn't
 * know yet (a new reason for a block, say) reads as "not given" where the field allows that.
 */
val LinkJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; coerceInputValues = true }

/**
 * What a grown-up can let an app use, and what to call it. Off for every app until they do.
 * Plain words on the wire, not an enum: a side that doesn't know one yet just leaves it out.
 */
val APP_PERMISSIONS: Map<String, String> = linkedMapOf(
    "microphone" to "Microphone",
    "camera" to "Camera",
    "files" to "Photos, music and files",
    "nearby" to "Finding nearby devices",
    "location" to "Location",
    "contacts" to "Contacts",
    "calendar" to "Calendar",
    "phone" to "Phone calls",
    "messages" to "Text messages",
    "body" to "Movement and body sensors",
)

@Serializable
sealed interface Request {
    /** First call after scanning the QR code. [phone] is what the player lists this phone as. */
    @Serializable @SerialName("hello") data class Hello(val phone: String) : Request
    @Serializable @SerialName("status") data object GetStatus : Request
    /** [rules].rev must be the rev the phone last saw; the player answers [Reply.Conflict] otherwise. */
    @Serializable @SerialName("rules") data class SetRules(val rules: Rules) : Request
    /** Limits and bedtime off for [minutes] from now. 0 ends extra time. */
    @Serializable @SerialName("time") data class GiveTime(val minutes: Int) : Request
    /** Loudest volume in percent, 100 = no limit. Only for players that send [PlayerStatus.volumeLimit].
     *  Not in [Rules]: an older app that doesn't know it would erase it with its next change. */
    @Serializable @SerialName("volume") data class SetVolumeLimit(val percent: Int) : Request
    /** Everything [pkg] may use from [APP_PERMISSIONS]. Only for players that send [AppInfo.asks]. */
    @Serializable @SerialName("permissions") data class SetAppPermissions(val pkg: String, val may: List<String>) : Request
    /** Put the player's clock in this time zone ("America/Chicago"). Only for players that send [PlayerStatus.zone]. */
    @Serializable @SerialName("zone") data class SetTimeZone(val zone: String) : Request
    @Serializable @SerialName("log") data object GetLog : Request

    // Maintenance from the phone. Only for players that send [PlayerStatus.maintenance].
    // Each says how it should be, not "the other way round": the phone may have to send it twice.

    /** Out of the lock for 10 minutes, or locked again now. */
    @Serializable @SerialName("unlock") data class Unlock(val on: Boolean) : Request
    /** Installing from the Play Store, which opens on the player. Ends by itself after 30 minutes. */
    @Serializable @SerialName("installs") data class AllowInstalls(val on: Boolean) : Request
    /** Whether a PC may connect. On also unlocks, or Android's own question can't show. */
    @Serializable @SerialName("pc") data class AllowPc(val on: Boolean) : Request
    @Serializable @SerialName("restart") data object Restart : Request
    @Serializable @SerialName("update-check") data object CheckUpdate : Request
    /** Installs [version], which the player found ([UpdateStep.READY]). */
    @Serializable @SerialName("update") data class InstallUpdate(val version: String) : Request
    @Serializable @SerialName("look") data class SetLook(val light: Boolean) : Request
    /** Home opens the main app straight away instead of showing the home screen. */
    @Serializable @SerialName("straight") data class SetOpenStraight(val on: Boolean) : Request
    @Serializable @SerialName("main-app") data class SetMainApp(val pkg: String) : Request
    @Serializable @SerialName("find") data class SetFindMyPlayer(val on: Boolean) : Request
    /** A new 6-digit PIN for Maintenance. */
    @Serializable @SerialName("pin") data class SetPin(val pin: String) : Request
    /** The networks around the player. Turns its Wi-Fi on. Answered with [Reply.Wifi]. */
    @Serializable @SerialName("wifi") data object GetWifi : Request
    /** [password] null = open, or a network the player already knows. */
    @Serializable @SerialName("wifi-join") data class JoinWifi(val ssid: String, val security: String, val password: String? = null) : Request

    /** This phone lets go of the player. */
    @Serializable @SerialName("unpair") data object Unpair : Request
}

@Serializable
sealed interface Reply {
    @Serializable @SerialName("status") data class Status(val status: PlayerStatus) : Reply
    @Serializable @SerialName("conflict") data class Conflict(val status: PlayerStatus) : Reply
    @Serializable @SerialName("log") data class Log(val events: List<LogEvent>) : Reply
    @Serializable @SerialName("wifi") data class Wifi(val networks: List<WifiNetwork>) : Reply
    /** Not done, and why, in words for the parent. Only for Maintenance: older phones don't know it. */
    @Serializable @SerialName("refused") data class Refused(val message: String, val status: PlayerStatus) : Reply
    @Serializable @SerialName("done") data object Done : Reply
    @Serializable @SerialName("error") data class Error(val message: String) : Reply
}

@Serializable
data class PlayerStatus(
    val model: String,
    val version: String,
    val batteryPercent: Int,
    val charging: Boolean,
    val rules: Rules,
    val apps: List<AppInfo>,
    /** The app being used or playing right now. */
    val inUse: String? = null,
    /** Newest first, today included. */
    val usage: List<DayUsage> = emptyList(),
    val freeUntil: Long = 0,
    val now: Long,
    /** True while the player itself is unlocked from Maintenance, so rules don't apply. */
    val unlocked: Boolean = false,
    /** Why Bluetooth can't be used on this player right now, in words for the parent. null = it can. */
    val bluetoothProblem: String? = null,
    /** Loudest volume in percent, 100 = no limit. null = this player's Mustache OS is too old for it. */
    val volumeLimit: Int? = null,
    /** The time zone of the player's clock, which bedtime and the daily limit go by. null = too old to say. */
    val zone: String? = null,
    /** What Maintenance shows. null = this player can't be maintained from a phone yet. */
    val maintenance: Maintenance? = null,
)

@Serializable
data class Maintenance(
    val android: String,
    /** The app behind the big button. */
    val mainApp: String,
    val openStraight: Boolean = false,
    val light: Boolean = false,
    val findMyPlayer: Boolean = false,
    /** A PC can connect. */
    val pc: Boolean = false,
    /** Minutes that installing stays on; 0 = off. */
    val installMin: Int = 0,
    /** Minutes that the player stays unlocked; 0 = locked. */
    val unlockMin: Int = 0,
    val wifiConnected: Boolean = false,
    /** The network, if Android tells: it often keeps the name to itself while location is off. */
    val wifi: String? = null,
    /** The network it is trying to join right now. */
    val joining: String? = null,
    val wifiProblem: String? = null,
    val update: UpdateStep = UpdateStep.IDLE,
    /** The newer version, once found. */
    val updateVersion: String? = null,
    val updatePercent: Int = 0,
    val updateProblem: String? = null,
)

@Serializable
enum class UpdateStep { IDLE, CHECKING, LATEST, READY, DOWNLOADING, INSTALLING, FAILED }

@Serializable
data class WifiNetwork(
    val ssid: String,
    /** [OPEN], "wep", "psk", "sae", or [WORK]. */
    val security: String,
    /** 1 to 4. */
    val bars: Int,
    val saved: Boolean = false,
    val current: Boolean = false,
) {
    companion object {
        const val OPEN = "open"
        /** A work or school sign-in: only from Android's own settings. */
        const val WORK = "eap"
    }
}

@Serializable
data class AppInfo(
    val pkg: String, val label: String, val allowed: Boolean, val block: Block? = null,
    /** What this app would like to use, from [APP_PERMISSIONS]. null = not on the home screen, or the player is too old. */
    val asks: List<String>? = null,
    /** What a grown-up let it use. */
    val may: List<String>? = null,
)

@Serializable
data class LogEvent(val at: Long, val kind: Kind, val app: String? = null, val seconds: Long = 0, val by: String? = null,
    /** For [Kind.MAINTENANCE] done from a phone: which part of it. */
    val what: String? = null,
) {
    @Serializable
    enum class Kind { USED, BLOCKED, RULES_CHANGED, TIME_GIVEN, MAINTENANCE, WRONG_PIN, PHONE_ADDED, PHONE_REMOVED, STARTED }
}

/**
 * What the QR code on the player says. Whoever has [key] controls the player, so it is shown only there.
 * [hosts] are IPv4 addresses. Packed as bytes, because every character makes the code harder to scan:
 * id (8), key (32), player (4), port (2), number of hosts (1), hosts (4 each), name (the rest).
 */
@Serializable
data class Pairing(val id: String, val key: String, val player: String, val name: String, val hosts: List<String>, val port: Int) {
    fun encode(): String {
        val out = ByteArrayOutputStream()
        out.write(unhex(id)); out.write(unhex(key)); out.write(unhex(player))
        out.write(port shr 8); out.write(port)
        val some = hosts.take(MAX_HOSTS)
        out.write(some.size)
        for (h in some) h.split('.').forEach { out.write(it.toInt()) }
        out.write(name.take(MAX_NAME).toByteArray())
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    companion object {
        private const val PREFIX = "MUSTACHEOS1:"
        private const val MAX_HOSTS = 3
        private const val MAX_NAME = 24

        fun decode(text: String): Pairing? = runCatching {
            require(text.startsWith(PREFIX))
            val b = ByteBuffer.wrap(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX)))
            fun take(n: Int) = ByteArray(n).also { b.get(it) }
            val id = hex(take(8)); val key = hex(take(32)); val player = hex(take(4))
            val port = b.short.toInt() and 0xffff
            require(port != 0)
            val count = b.get().toInt()
            require(count in 0..MAX_HOSTS)
            val hosts = List(count) { take(4).joinToString(".") { x -> (x.toInt() and 0xff).toString() } }
            Pairing(id, key, player, String(take(b.remaining())), hosts, port)
        }.getOrNull()
    }
}

fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
fun unhex(s: String): ByteArray {
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
