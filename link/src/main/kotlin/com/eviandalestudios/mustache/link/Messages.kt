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
    /** This phone lets go of the player. */
    @Serializable @SerialName("unpair") data object Unpair : Request
}

@Serializable
sealed interface Reply {
    @Serializable @SerialName("status") data class Status(val status: PlayerStatus) : Reply
    @Serializable @SerialName("conflict") data class Conflict(val status: PlayerStatus) : Reply
    @Serializable @SerialName("log") data class Log(val events: List<LogEvent>) : Reply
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
)

@Serializable
data class AppInfo(
    val pkg: String, val label: String, val allowed: Boolean, val block: Block? = null,
    /** What this app would like to use, from [APP_PERMISSIONS]. null = not on the home screen, or the player is too old. */
    val asks: List<String>? = null,
    /** What a grown-up let it use. */
    val may: List<String>? = null,
)

@Serializable
data class LogEvent(val at: Long, val kind: Kind, val app: String? = null, val seconds: Long = 0, val by: String? = null) {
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
