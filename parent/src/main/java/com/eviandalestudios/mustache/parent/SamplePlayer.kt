package com.eviandalestudios.mustache.parent

import com.eviandalestudios.mustache.link.AppInfo
import com.eviandalestudios.mustache.link.AppRule
import com.eviandalestudios.mustache.link.Bedtime
import com.eviandalestudios.mustache.link.DayUsage
import com.eviandalestudios.mustache.link.LogEvent
import com.eviandalestudios.mustache.link.Maintenance
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.PlayerStatus
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.Rules
import com.eviandalestudios.mustache.link.Verdict
import com.eviandalestudios.mustache.link.WifiNetwork
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A pretend player inside this app, to look around before there is a real one. Google's reviewers
 * use it too: they have no player to scan. It answers like Mustache OS does, touches no network and
 * is gone when the app closes.
 */
class SamplePlayer(private val phone: String) {
    private val zone = ZoneId.systemDefault()
    private var rules = Rules(
        rev = 1, weekdayLimitMin = 90, weekendLimitMin = 120, bedtime = Bedtime(20 * 60, 7 * 60),
        apps = mapOf(MUSIC to AppRule(true), STORIES to AppRule(true, 45), PODCASTS to AppRule(true)),
    )
    private var freeUntil = 0L
    private var volume = 70
    private var unlockedUntil = 0L
    private var installsUntil = 0L
    private var maintenance = Maintenance("13", MUSIC, wifiConnected = true, wifi = HOME_WIFI)
    private val may = mutableMapOf<String, List<String>>()
    private val log = mutableListOf<LogEvent>()

    init {
        val today = LocalDate.now(zone)
        fun yesterday(hour: Int, min: Int) = today.minusDays(1).atTime(LocalTime.of(hour, min)).atZone(zone).toInstant().toEpochMilli()
        log += listOf(
            LogEvent(yesterday(7, 30), LogEvent.Kind.STARTED),
            LogEvent(yesterday(7, 41), LogEvent.Kind.USED, MUSIC, 41 * 60),
            LogEvent(yesterday(16, 5), LogEvent.Kind.USED, STORIES, 45 * 60),
            LogEvent(yesterday(16, 50), LogEvent.Kind.BLOCKED, STORIES, by = "APP_LIMIT"),
            LogEvent(System.currentTimeMillis() - 100 * 60_000, LogEvent.Kind.USED, MUSIC, 28 * 60),
            LogEvent(System.currentTimeMillis() - 55 * 60_000, LogEvent.Kind.USED, STORIES, 19 * 60),
        )
    }

    @Synchronized
    fun answer(request: Request): Reply {
        val now = System.currentTimeMillis()
        when (request) {
            is Request.SetRules -> { rules = request.rules.sane().copy(rev = rules.rev + 1); note(LogEvent.Kind.RULES_CHANGED) }
            is Request.GiveTime -> {
                freeUntil = if (request.minutes == 0) 0 else now + request.minutes * 60_000L
                note(LogEvent.Kind.TIME_GIVEN, seconds = request.minutes * 60L)
            }
            is Request.SetVolumeLimit -> { volume = request.percent; note(LogEvent.Kind.RULES_CHANGED) }
            is Request.SetAppPermissions -> { may[request.pkg] = request.may; note(LogEvent.Kind.RULES_CHANGED) }
            is Request.Unlock -> { unlockedUntil = if (request.on) now + 10 * 60_000 else 0; note(what = if (request.on) "unlock" else "lock") }
            is Request.AllowInstalls -> {
                installsUntil = if (request.on) now + 30 * 60_000 else 0
                note(what = if (request.on) "installs-on" else "installs-off")
            }
            is Request.AllowPc -> {
                maintenance = maintenance.copy(pc = request.on)
                if (request.on) unlockedUntil = now + 10 * 60_000
                note(what = if (request.on) "pc-on" else "pc-off")
            }
            Request.Restart -> { unlockedUntil = 0; installsUntil = 0; note(what = "restart") }
            is Request.SetPin -> note(what = "pin")
            is Request.JoinWifi -> { maintenance = maintenance.copy(wifi = request.ssid); note(what = "wifi") }
            is Request.SetMainApp -> { maintenance = maintenance.copy(mainApp = request.pkg); note(LogEvent.Kind.RULES_CHANGED) }
            is Request.SetOpenStraight -> { maintenance = maintenance.copy(openStraight = request.on); note(LogEvent.Kind.RULES_CHANGED) }
            is Request.SetLook -> { maintenance = maintenance.copy(light = request.light); note(LogEvent.Kind.RULES_CHANGED) }
            is Request.SetFindMyPlayer -> { maintenance = maintenance.copy(findMyPlayer = request.on); note(LogEvent.Kind.RULES_CHANGED) }
            Request.GetLog -> return Reply.Log(log.sortedByDescending { it.at })
            Request.GetWifi -> return Reply.Wifi(NETWORKS.map { it.copy(current = it.ssid == maintenance.wifi) })
            Request.Unpair -> return Reply.Done
            else -> {}
        }
        return Reply.Status(status(now))
    }

    private fun status(now: Long): PlayerStatus {
        val today = LocalDate.now(zone)
        val usage = MINUTES.mapIndexed { ago, (music, stories) ->
            DayUsage(today.minusDays(ago.toLong()).toString(), mapOf(MUSIC to music * 60L, STORIES to stories * 60L))
        }
        val verdict = Verdict(rules, emptySet(), ZonedDateTime.now(zone), usage[0], freeUntil)
        val apps = APPS.map { (pkg, label, asks) ->
            val on = verdict.allowed(pkg)
            AppInfo(pkg, label, on, verdict.block(pkg), if (on) asks else null, may[pkg])
        }
        return PlayerStatus(
            model = "Sample player", version = "0.6.0", batteryPercent = 82, charging = false, rules = rules, apps = apps,
            inUse = MUSIC.takeIf { verdict.block(it) == null }, usage = usage, freeUntil = freeUntil, now = now,
            unlocked = now < unlockedUntil, volumeLimit = volume, zone = zone.id,
            maintenance = maintenance.copy(unlockMin = minutesTo(unlockedUntil, now), installMin = minutesTo(installsUntil, now)),
        )
    }

    private fun minutesTo(at: Long, now: Long) = ((at - now + 59_999) / 60_000).coerceAtLeast(0).toInt()

    private fun note(kind: LogEvent.Kind = LogEvent.Kind.MAINTENANCE, seconds: Long = 0, what: String? = null) {
        log += LogEvent(System.currentTimeMillis(), kind, seconds = seconds, by = phone, what = what)
    }

    companion object {
        /** No real pairing has this id: those are random. */
        val PAIRING = Pairing("sample", "", "sample", "Sample player", emptyList(), 1)

        private const val MUSIC = "sample.music"
        private const val STORIES = "sample.stories"
        private const val PODCASTS = "sample.podcasts"
        private const val HOME_WIFI = "Home"
        private val APPS = listOf(
            Triple(MUSIC, "Music", listOf("microphone", "files")),
            Triple(STORIES, "Audiobooks", listOf("files")),
            Triple(PODCASTS, "Podcasts", emptyList<String>()),
            Triple("sample.camera", "Camera", listOf("camera", "microphone", "location")),
            Triple("sample.calculator", "Calculator", emptyList<String>()),
            Triple("sample.browser", "Web browser", listOf("camera", "microphone", "location")),
        )
        /** Music and stories per day, today first. */
        private val MINUTES = listOf(28 to 19, 41 to 45, 35 to 20, 62 to 30, 18 to 45, 50 to 0, 33 to 25)
        private val NETWORKS = listOf(
            WifiNetwork(HOME_WIFI, "psk", 4, saved = true),
            WifiNetwork("Grandma's house", "psk", 3, saved = true),
            WifiNetwork("Neighbors", "psk", 2),
            WifiNetwork("Library", WifiNetwork.OPEN, 1),
        )
    }
}

val Player.isSample get() = pairing.id == SamplePlayer.PAIRING.id
