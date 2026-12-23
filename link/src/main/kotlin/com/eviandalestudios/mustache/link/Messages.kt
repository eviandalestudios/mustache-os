package com.eviandalestudios.mustache.link

import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Tolerant on purpose: phone and player are updated at different times. */
val LinkJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

@Serializable
sealed interface Request {
    /** First call after scanning the QR code. [phone] is what the player lists this phone as. */
    @Serializable @SerialName("hello") data class Hello(val phone: String) : Request
    @Serializable @SerialName("status") data object GetStatus : Request
    /** [rules].rev must be the rev the phone last saw; the player answers [Reply.Conflict] otherwise. */
    @Serializable @SerialName("rules") data class SetRules(val rules: Rules) : Request
    /** Limits and bedtime off for [minutes] from now. 0 ends extra time. */
    @Serializable @SerialName("time") data class GiveTime(val minutes: Int) : Request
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
)

@Serializable
data class AppInfo(val pkg: String, val label: String, val allowed: Boolean, val block: Block? = null)

@Serializable
data class LogEvent(val at: Long, val kind: Kind, val app: String? = null, val seconds: Long = 0, val by: String? = null) {
    @Serializable
    enum class Kind { USED, BLOCKED, RULES_CHANGED, TIME_GIVEN, MAINTENANCE, WRONG_PIN, PHONE_ADDED, PHONE_REMOVED, STARTED }
}

/** What the QR code on the player says. Whoever has [key] controls the player, so it is shown only there. */
@Serializable
data class Pairing(val id: String, val key: String, val player: String, val name: String, val hosts: List<String>, val port: Int) {
    fun encode(): String = PREFIX + Base64.getUrlEncoder().withoutPadding()
        .encodeToString(LinkJson.encodeToString(serializer(), this).toByteArray())

    companion object {
        private const val PREFIX = "MUSTACHEOS1:"
        fun decode(text: String): Pairing? = runCatching {
            require(text.startsWith(PREFIX))
            LinkJson.decodeFromString(serializer(), String(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX))))
                .also { require(it.id.length == 16 && unhex(it.key).size == 32 && it.port in 1..65535) }
        }.getOrNull()
    }
}

fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
fun unhex(s: String): ByteArray {
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
