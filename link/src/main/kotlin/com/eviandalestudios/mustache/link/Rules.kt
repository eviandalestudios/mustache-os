package com.eviandalestudios.mustache.link

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable

/** What a parent decided. The player keeps this copy and enforces it by itself, phone or no phone. */
@Serializable
data class Rules(
    /** Goes up by one with every change, so two parent phones can't silently overwrite each other. */
    val rev: Int = 0,
    val apps: Map<String, AppRule> = emptyMap(),
    /** Minutes for all apps together. null = no limit. */
    val weekdayLimitMin: Int? = null,
    val weekendLimitMin: Int? = null,
    val bedtime: Bedtime? = null,
    val paused: Boolean = false,
    /** Also reachable over Bluetooth. Off by default: it keeps the player's Bluetooth radio busy. */
    val bluetooth: Boolean = false,
) {
    /**
     * The same rules with every number where it can be. The player runs this on whatever a phone
     * sends before keeping it, so a broken or hostile phone app can't leave it with rules it chokes on.
     */
    fun sane(): Rules = copy(
        apps = apps.mapValues { (_, a) -> a.copy(limitMin = a.limitMin?.coerceIn(0, DAY_MIN)) },
        weekdayLimitMin = weekdayLimitMin?.coerceIn(0, DAY_MIN),
        weekendLimitMin = weekendLimitMin?.coerceIn(0, DAY_MIN),
        bedtime = bedtime?.let { Bedtime(Math.floorMod(it.from, DAY_MIN), Math.floorMod(it.to, DAY_MIN)) }?.takeIf { it.from != it.to },
    )
}

const val DAY_MIN = 24 * 60

@Serializable
data class AppRule(val allowed: Boolean, val limitMin: Int? = null)

/** Minutes after midnight. [from] later than [to] runs past midnight, e.g. 20:00 to 7:00. */
@Serializable
data class Bedtime(val from: Int, val to: Int)

/** Seconds of use per app on one day (yyyy-MM-dd). */
@Serializable
data class DayUsage(val date: String, val seconds: Map<String, Long> = emptyMap()) {
    val total: Long get() = seconds.values.sum()
}

/** Why an app can't be used right now. */
@Serializable
enum class Block { NOT_ALLOWED, PAUSED, BEDTIME, DAY_LIMIT, APP_LIMIT }

/** The rules applied to a moment. No clocks and no Android in here, so every case can be tested. */
class Verdict(
    private val rules: Rules,
    private val defaultApps: Set<String>,
    private val now: ZonedDateTime,
    usageToday: DayUsage?,
    /** Extra time a parent gave: until then, limits and bedtime don't count. Epoch ms. */
    private val freeUntil: Long,
) {
    private val used = usageToday?.takeIf { it.date == now.toLocalDate().toString() }
        ?: DayUsage(now.toLocalDate().toString())
    private val nowMs = now.toInstant().toEpochMilli()

    /** A cheap player that ran flat wakes up in 1970. Don't call that bedtime. */
    private val clockOk = now.year >= 2026
    private val free = nowMs < freeUntil

    val dayLimitMin: Int? = limitOn(now.toLocalDate())

    fun allowed(pkg: String) = rules.apps[pkg]?.allowed ?: (pkg in defaultApps)

    fun block(pkg: String): Block? {
        val appLimit = rules.apps[pkg]?.limitMin
        return when {
            !allowed(pkg) -> Block.NOT_ALLOWED
            rules.paused -> Block.PAUSED
            free -> null
            clockOk && rules.bedtime?.let(::inside) == true -> Block.BEDTIME
            dayLimitMin != null && used.total >= dayLimitMin * 60L -> Block.DAY_LIMIT
            appLimit != null && (used.seconds[pkg] ?: 0L) >= appLimit * 60L -> Block.APP_LIMIT
            else -> null
        }
    }

    /** Milliseconds until the answer of [block] can change by itself. [inUse] = the app running now. */
    fun nextChangeMs(inUse: String?): Long {
        val today = now.toLocalDate()
        val at = mutableListOf(today.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli())
        if (free) at += freeUntil
        rules.bedtime?.let { b ->
            for (min in listOf(b.from, b.to)) for (day in listOf(today, today.plusDays(1)))
                at += day.atTime(time(min)).atZone(now.zone).toInstant().toEpochMilli()
        }
        if (inUse != null) {
            dayLimitMin?.let { at += nowMs + it * 60_000L - used.total * 1000 }
            rules.apps[inUse]?.limitMin?.let { at += nowMs + it * 60_000L - (used.seconds[inUse] ?: 0L) * 1000 }
        }
        return (at.filter { it > nowMs }.minOrNull() ?: (nowMs + 60_000L)) - nowMs
    }

    private fun limitOn(day: LocalDate) =
        if (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) rules.weekendLimitMin
        else rules.weekdayLimitMin

    private fun inside(b: Bedtime): Boolean {
        val m = now.hour * 60 + now.minute
        return if (b.from <= b.to) m >= b.from && m < b.to else m >= b.from || m < b.to
    }

    private fun time(min: Int) = Math.floorMod(min, DAY_MIN).let { LocalTime.of(it / 60, it % 60) }
}
