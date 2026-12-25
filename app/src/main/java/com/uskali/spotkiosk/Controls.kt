package com.uskali.spotkiosk

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.eviandalestudios.mustache.link.AppInfo
import com.eviandalestudios.mustache.link.AppRule
import com.eviandalestudios.mustache.link.Block
import com.eviandalestudios.mustache.link.DayUsage
import com.eviandalestudios.mustache.link.LinkJson
import com.eviandalestudios.mustache.link.LogEvent
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.PlayerStatus
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.Rules
import com.eviandalestudios.mustache.link.Verdict
import com.eviandalestudios.mustache.link.hex
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A phone that may control this player. */
@Serializable
data class Phone(val id: String, val key: String, val name: String, val added: Long)

/**
 * Parental controls: the parent's rules, how long each app was used, the activity log, and making
 * Android follow the rules. Everything is kept and enforced here on the player, so it works with
 * the parent's phone away. Without a paired phone nothing here does anything.
 *
 * All state is behind one lock: the calls come from the main thread and from connection threads.
 */
object Controls {
    private const val DAYS_KEPT = 14
    private const val MAX_LOG_LINES = 2_000
    private const val PAIRING_MS = 10 * 60_000L
    private const val SESSION_GAP_MS = 2 * 60_000L
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())

    /** The home screen, while it shows, redraws on this. */
    @Volatile var onChange: (() -> Unit)? = null

    private fun sp(ctx: Context): SharedPreferences = ctx.getSharedPreferences("controls", Context.MODE_PRIVATE)
    private fun changed() { main.post { onChange?.invoke() } }

    // ---- Stored state ----

    fun phones(ctx: Context): List<Phone> = synchronized(lock) {
        sp(ctx).getString("phones", null)?.let { LinkJson.decodeFromString(ListSerializer(Phone.serializer()), it) } ?: emptyList()
    }

    private fun savePhones(ctx: Context, v: List<Phone>) =
        sp(ctx).edit().putString("phones", LinkJson.encodeToString(ListSerializer(Phone.serializer()), v)).commit()

    fun rules(ctx: Context): Rules = synchronized(lock) {
        val saved = sp(ctx).getString("rules", null) ?: return@synchronized Rules()
        // Rules that can't be read must not stop the player; without rules the usual apps play.
        runCatching { LinkJson.decodeFromString(Rules.serializer(), saved).sane() }
            .onFailure { Log.w(AdminReceiver.TAG, "rules unreadable: ${it.message}") }.getOrDefault(Rules())
    }

    private fun saveRules(ctx: Context, v: Rules) =
        sp(ctx).edit().putString("rules", LinkJson.encodeToString(Rules.serializer(), v)).commit()

    private fun usage(ctx: Context): List<DayUsage> =
        sp(ctx).getString("usage", null)?.let {
            runCatching { LinkJson.decodeFromString(ListSerializer(DayUsage.serializer()), it) }.getOrNull()
        } ?: emptyList()

    private fun freeUntil(ctx: Context) = sp(ctx).getLong("free_until", 0L)
    private fun lastApp(ctx: Context) = sp(ctx).getString("last_app", null)

    // ---- What may run ----

    private fun verdict(ctx: Context): Verdict {
        val now = ZonedDateTime.now()
        val today = now.toLocalDate().toString()
        return Verdict(rules(ctx), Kiosk.defaultApps(ctx), now, usage(ctx).find { it.date == today }, freeUntil(ctx))
    }

    /** Apps that are, or were, part of this player: the usual ones and any a parent decided about. */
    fun knownApps(ctx: Context): Set<String> = Kiosk.defaultApps(ctx) + rules(ctx).apps.keys

    /** Apps that may run right now. */
    fun usableApps(ctx: Context): List<String> = synchronized(lock) {
        val v = verdict(ctx)
        knownApps(ctx).filter { v.block(it) == null }
    }

    fun block(ctx: Context, pkg: String): Block? = synchronized(lock) { verdict(ctx).block(pkg) }

    /** Maintenance adds or removes an app. The same rule the parent phone changes, so both always agree. */
    fun setAllowed(ctx: Context, pkg: String, on: Boolean) { synchronized(lock) {
        val r = rules(ctx)
        saveRules(ctx, r.copy(rev = r.rev + 1, apps = r.apps + (pkg to AppRule(on, r.apps[pkg]?.limitMin))))
        log(ctx, LogEvent.Kind.RULES_CHANGED, "Maintenance")
        enforce(ctx)
        AppPermissions.apply(ctx) // a new app on the home screen gets what playing needs
        GuardService.poke()
        changed()
    } }

    /** Allowed by a parent on top of the usual ones: they get their own tiles. */
    fun extraApps(ctx: Context): List<String> {
        val usual = Kiosk.defaultApps(ctx)
        return rules(ctx).apps.filter { it.value.allowed && it.key !in usual }.keys.sorted()
    }

    fun blockText(ctx: Context, block: Block): String = when (block) {
        Block.NOT_ALLOWED -> "Not on this player"
        Block.PAUSED -> "Paused by a grown-up"
        Block.BEDTIME -> {
            val to = Math.floorMod(rules(ctx).bedtime?.to ?: 0, 24 * 60)
            "Bedtime. Back at " + LocalTime.of(to / 60, to % 60).format(DateTimeFormatter.ofPattern("h:mm"))
        }
        Block.DAY_LIMIT, Block.APP_LIMIT -> "That's all for today"
    }

    // ---- Time ----

    private var active: String? = null
    private var lastTick = 0L
    private var carryMs = 0L
    private var session: Session? = null
    private class Session(val pkg: String, val startedAt: Long, var lastSeen: Long, var ms: Long = 0)

    fun opening(ctx: Context, pkg: String) = synchronized(lock) {
        sp(ctx).edit().putString("last_app", pkg).commit(); Unit
    }

    private fun unlocked(ctx: Context) = Kiosk.setupActive(ctx) || SettingsAccess.isWindowOpen(ctx)

    /**
     * The app in use: on screen, or playing music with the screen off (that is most of a music
     * player's day). Only the home screen can start apps, so the last one it started is the one.
     */
    private fun inUse(ctx: Context): String? {
        val last = lastApp(ctx) ?: return null
        if (unlocked(ctx)) return null
        val music = ctx.getSystemService(AudioManager::class.java).isMusicActive
        val onScreen = !KioskApp.ownScreenShowing && ctx.getSystemService(PowerManager::class.java).isInteractive
        return last.takeIf { music || onScreen }
    }

    /**
     * Counts the time since the last call and applies the rules. GuardService calls this whenever
     * something starts or stops, every few seconds during use, and when the clock changes the answer.
     * Returns the milliseconds until the answer can change by itself.
     */
    fun tick(ctx: Context): Long = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        active?.let { pkg ->
            val delta = (now - lastTick).coerceAtLeast(0)
            session?.let { it.ms += delta; it.lastSeen = now }
            carryMs += delta
            if (carryMs >= 1000) { addUsage(ctx, pkg, carryMs / 1000); carryMs %= 1000 }
        }
        lastTick = now
        forget(ctx)
        active = inUse(ctx)
        val s = session
        if (s != null && (if (active == null) now - s.lastSeen > SESSION_GAP_MS else active != s.pkg)) endSession(ctx)
        active?.let { if (session == null) session = Session(it, System.currentTimeMillis(), now) }
        enforce(ctx)
        verdict(ctx).nextChangeMs(active)
    }

    val isActive get() = active != null

    private fun addUsage(ctx: Context, pkg: String, seconds: Long) {
        val today = LocalDate.now().toString()
        val all = usage(ctx)
        val day = all.find { it.date == today } ?: DayUsage(today)
        val new = day.copy(seconds = day.seconds + (pkg to (day.seconds[pkg] ?: 0L) + seconds))
        val list = (listOf(new) + all.filter { it.date != today }).take(DAYS_KEPT)
        sp(ctx).edit().putString("usage", LinkJson.encodeToString(ListSerializer(DayUsage.serializer()), list)).apply()
    }

    /**
     * Once a day, drops what is older than [DAYS_KEPT] days from the use per day and from the log,
     * whether or not the player was used or a phone looked in the meantime.
     */
    private fun forget(ctx: Context) {
        val today = LocalDate.now()
        val p = sp(ctx)
        if (p.getString("forgot", null) == today.toString()) return
        if (today.year < 2026) return // a clock that fell back to 1970 says nothing about age
        val oldestDay = today.minusDays(DAYS_KEPT - 1L).toString()
        val all = usage(ctx)
        val kept = all.filter { it.date >= oldestDay } // yyyy-MM-dd sorts like text
        val edit = p.edit().putString("forgot", today.toString())
        if (kept.size != all.size) edit.putString("usage", LinkJson.encodeToString(ListSerializer(DayUsage.serializer()), kept))
        edit.commit()
        val f = logFile(ctx)
        if (!f.exists()) return
        runCatching {
            val oldest = System.currentTimeMillis() - DAYS_KEPT * 86_400_000L
            val lines = f.readLines()
            val fresh = lines.filter { line ->
                runCatching { LinkJson.decodeFromString(LogEvent.serializer(), line).at >= oldest }.getOrDefault(false)
            }.takeLast(MAX_LOG_LINES)
            if (fresh.size != lines.size) f.writeText(fresh.joinToString("") { it + "\n" })
        }.onFailure { Log.w(AdminReceiver.TAG, "log: ${it.message}") }
    }

    private fun endSession(ctx: Context) {
        val s = session ?: return
        session = null
        if (s.ms >= 10_000) write(ctx, LogEvent(s.startedAt, LogEvent.Kind.USED, s.pkg, s.ms / 1000))
    }

    // ---- Making Android follow the rules ----

    /** Whether "suspended" was checked against Android since this process started. */
    private var compared = false

    fun enforce(ctx: Context) { synchronized(lock) {
        if (!Kiosk.isOwner(ctx) || !Kiosk.userSetupComplete(ctx)) return
        val p = sp(ctx)
        val noted = p.getStringSet("suspended", emptySet())!!.toSet()
        if (phones(ctx).isEmpty() && noted.isEmpty() && rules(ctx).apps.isEmpty()) return
        val dpm = Kiosk.dpm(ctx); val admin = AdminReceiver.component(ctx); val pm = ctx.packageManager
        val v = verdict(ctx)

        // A newly allowed app may still be hidden as vendor bloat.
        val known = knownApps(ctx)
        known.filter { v.allowed(it) }.forEach { pkg ->
            runCatching { if (dpm.isApplicationHidden(admin, pkg)) dpm.setApplicationHidden(admin, pkg, false) }
        }
        val installed = known.filter { runCatching { pm.getPackageInfo(it, 0) }.isSuccess }
        // Android saves a suspension some 10 seconds late, so switching the player off right after a
        // change undoes it. Look at what is really suspended once after every start.
        val suspended = if (compared) noted
            else installed.filter { runCatching { dpm.isPackageSuspended(admin, it) }.getOrDefault(it in noted) }.toSet()
        val blocked = installed.filter { v.block(it) != null }.toSet()
        val usable = usableApps(ctx).sorted().joinToString("|")

        if (blocked != suspended || blocked != noted || usable != p.getString("usable", null)) {
            runCatching { dpm.setPackagesSuspended(admin, (suspended - blocked).toTypedArray(), false) }
                .onFailure { Log.w(AdminReceiver.TAG, "unsuspend: ${it.message}") }
            // Suspended: can't open, can't start sound, can't notify. Its data and sign-in stay.
            runCatching { dpm.setPackagesSuspended(admin, (blocked - suspended).toTypedArray(), true) }
                .onFailure { Log.w(AdminReceiver.TAG, "suspend: ${it.message}") }
            // Off the allow-list: Android closes it if it's on screen.
            runCatching { Kiosk.refreshLockTask(ctx) }
                .onFailure { Log.w(AdminReceiver.TAG, "lock task list: ${it.message}") }
            p.edit().putStringSet("suspended", blocked).putString("usable", usable).commit()
            changed()
        }

        compared = true

        val running = active ?: return
        if (running !in blocked || unlocked(ctx)) return
        if (running !in suspended) write(ctx, LogEvent(System.currentTimeMillis(), LogEvent.Kind.BLOCKED, running, by = v.block(running)?.name))
        stopSound(ctx)
        if (!KioskApp.ownScreenShowing) Kiosk.launchHome(ctx)
        endSession(ctx); active = null
    } }

    /** Ask the app to pause, then take the sound away for good if it didn't. */
    private fun stopSound(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        if (!audio.isMusicActive) return
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            audio.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE))
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setOnAudioFocusChangeListener({ }, main).build()
        audio.requestAudioFocus(focus)
        main.postDelayed({ audio.abandonAudioFocusRequest(focus) }, 1_500)
    }

    /** Mustache OS is being removed, or the last parent phone was: everything back to normal. */
    fun clear(ctx: Context) = synchronized(lock) {
        val suspended = sp(ctx).getStringSet("suspended", emptySet())!!
        if (Kiosk.isOwner(ctx)) runCatching {
            Kiosk.dpm(ctx).setPackagesSuspended(AdminReceiver.component(ctx), suspended.toTypedArray(), false)
        }
        sp(ctx).edit().clear().putBoolean("cleared", true).commit()
        logFile(ctx).delete()
        active = null; session = null
        if (Kiosk.isOwner(ctx)) runCatching { Kiosk.refreshLockTask(ctx) }
        GuardService.sync(ctx)
        changed()
    }

    /** After a restart: the same late saving can leave apps suspended with no phone left to free them. */
    fun onBoot(ctx: Context) { synchronized(lock) {
        if (!sp(ctx).getBoolean("cleared", false)) return
        if (phones(ctx).isEmpty() && Kiosk.isOwner(ctx)) runCatching {
            val dpm = Kiosk.dpm(ctx); val admin = AdminReceiver.component(ctx)
            val stuck = ctx.packageManager.getInstalledPackages(0).map { it.packageName }
                .filter { runCatching { dpm.isPackageSuspended(admin, it) }.getOrDefault(false) }
            if (stuck.isNotEmpty()) dpm.setPackagesSuspended(admin, stuck.toTypedArray(), false)
        }.onFailure { Log.w(AdminReceiver.TAG, "free apps: ${it.message}"); return }
        sp(ctx).edit().remove("cleared").commit()
    } }

    // ---- Activity log ----

    private fun logFile(ctx: Context) = File(ctx.filesDir, "activity.jsonl")

    /** Only kept while a parent phone is paired: nobody else can read it. */
    fun log(ctx: Context, kind: LogEvent.Kind, by: String? = null, what: String? = null) = synchronized(lock) {
        if (phones(ctx).isNotEmpty()) write(ctx, LogEvent(System.currentTimeMillis(), kind, by = by, what = what))
    }

    private fun write(ctx: Context, e: LogEvent) {
        runCatching { logFile(ctx).appendText(LinkJson.encodeToString(LogEvent.serializer(), e) + "\n") }
    }

    private fun readLog(ctx: Context): List<LogEvent> {
        val f = logFile(ctx)
        if (!f.exists()) return emptyList()
        val oldest = System.currentTimeMillis() - DAYS_KEPT * 86_400_000L
        val kept = f.readLines().mapNotNull { runCatching { LinkJson.decodeFromString(LogEvent.serializer(), it) }.getOrNull() }
            .filter { it.at >= oldest }.takeLast(MAX_LOG_LINES)
        val now = session?.takeIf { it.ms >= 10_000 }?.let { LogEvent(it.startedAt, LogEvent.Kind.USED, it.pkg, it.ms / 1000) }
        return (kept + listOfNotNull(now)).sortedByDescending { it.at }
    }

    // ---- Pairing ----

    private var offered: Phone? = null
    private var offeredUntil = 0L

    /** A fresh code with a fresh key. It works for one phone, while the pairing screen is open. */
    fun offerPairing(ctx: Context, port: Int): Pairing = synchronized(lock) {
        val rnd = SecureRandom()
        val id = hex(ByteArray(8).also(rnd::nextBytes))
        val key = hex(ByteArray(32).also(rnd::nextBytes))
        offered = Phone(id, key, "", 0)
        offeredUntil = SystemClock.elapsedRealtime() + PAIRING_MS
        Pairing(id, key, playerId(ctx), Build.MODEL, addresses(), port)
    }

    fun endPairing() = synchronized(lock) { offered = null }
    val isPairing get() = synchronized(lock) { offered != null && SystemClock.elapsedRealtime() < offeredUntil }

    fun playerId(ctx: Context): String = synchronized(lock) {
        sp(ctx).getString("player_id", null)
            ?: hex(ByteArray(4).also(SecureRandom()::nextBytes)).also { sp(ctx).edit().putString("player_id", it).commit() }
    }

    fun keyOf(ctx: Context, id: String): String? = synchronized(lock) {
        phones(ctx).find { it.id == id }?.key ?: offered?.takeIf { it.id == id && isPairing }?.key
    }

    fun removePhone(ctx: Context, id: String) = synchronized(lock) {
        val left = phones(ctx).filter { it.id != id }
        if (left.isEmpty()) clear(ctx)
        else {
            log(ctx, LogEvent.Kind.PHONE_REMOVED, phones(ctx).find { it.id == id }?.name)
            savePhones(ctx, left)
        }
    }

    private fun addresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().map { it.hostAddress!! }
    }.getOrDefault(emptyList())

    // ---- Answering the phone ----

    fun handle(ctx: Context, id: String, request: Request, bluetooth: Boolean = false): Reply {
        // Maintenance waits for the main thread, which may be waiting for our lock: so without the lock.
        phones(ctx).find { it.id == id }?.let { phone ->
            RemoteMaintenance.answer(ctx, phone.name, request)?.let { return it }
        }
        return synchronized(lock) { answer(ctx, id, request, bluetooth) }
    }

    private fun answer(ctx: Context, id: String, request: Request, bluetooth: Boolean): Reply {
        if (request is Request.Hello) {
            offered?.takeIf { it.id == id }?.let { o ->
                val name = request.phone.trim().take(40).ifEmpty { "Phone" }
                savePhones(ctx, phones(ctx) + o.copy(name = name, added = System.currentTimeMillis()))
                offered = null
                // Added without Wi-Fi: Bluetooth has to stay on, or the phone could never call again.
                if (bluetooth) rules(ctx).let { saveRules(ctx, it.copy(rev = it.rev + 1, bluetooth = true)) }
                log(ctx, LogEvent.Kind.PHONE_ADDED, name)
                changed(); main.post { ParentPhoneActivity.refresh?.invoke() }
            }
        }
        val phone = phones(ctx).find { it.id == id } ?: return Reply.Error("This phone isn't paired")
        return when (request) {
            is Request.Hello, Request.GetStatus -> Reply.Status(status(ctx))
            is Request.SetRules -> {
                if (request.rules.rev != rules(ctx).rev) return Reply.Conflict(status(ctx))
                // Only apps this player offered to choose from, and every number where it can be:
                // the phone's app decides what is sent, and a paired phone isn't always a careful one.
                val offered = installedApps(ctx).map { it.pkg }.toSet() + knownApps(ctx)
                val apps = request.rules.apps.filterKeys { it in offered && it !in neverAllowed(ctx) }
                saveRules(ctx, request.rules.sane().copy(rev = request.rules.rev + 1, apps = apps))
                log(ctx, LogEvent.Kind.RULES_CHANGED, phone.name)
                AppPermissions.apply(ctx)
                applied(ctx)
            }
            is Request.GiveTime -> {
                val ms = request.minutes.coerceIn(0, 24 * 60) * 60_000L
                sp(ctx).edit().putLong("free_until", if (ms == 0L) 0L else System.currentTimeMillis() + ms).commit()
                write(ctx, LogEvent(System.currentTimeMillis(), LogEvent.Kind.TIME_GIVEN, seconds = ms / 1000, by = phone.name))
                applied(ctx)
            }
            is Request.SetVolumeLimit -> {
                VolumeLimit.set(ctx, request.percent)
                log(ctx, LogEvent.Kind.RULES_CHANGED, phone.name)
                Reply.Status(status(ctx))
            }
            is Request.SetAppPermissions -> {
                // Something that isn't on the home screen gets nothing, whatever the phone sends.
                if (request.pkg in knownApps(ctx) && request.pkg !in neverAllowed(ctx)) {
                    AppPermissions.set(ctx, request.pkg, request.may)
                    log(ctx, LogEvent.Kind.RULES_CHANGED, phone.name)
                }
                Reply.Status(status(ctx))
            }
            is Request.SetTimeZone -> {
                if (Kiosk.setTimeZone(ctx, request.zone)) log(ctx, LogEvent.Kind.RULES_CHANGED, phone.name)
                applied(ctx)
            }
            Request.GetLog -> Reply.Log(readLog(ctx))
            Request.Unpair -> { removePhone(ctx, id); Reply.Done }
            else -> Reply.Error("Unknown request") // the rest is RemoteMaintenance's
        }
    }

    private fun applied(ctx: Context): Reply = Reply.Status(afterChange(ctx))

    /** Applies the rules to what has just changed, and says how things are now. */
    fun afterChange(ctx: Context): PlayerStatus = synchronized(lock) {
        tick(ctx)
        GuardService.poke() // new alarm times
        changed()
        status(ctx)
    }

    /** Ways out of the kiosk. A phone can't allow these, whatever it sends. */
    fun neverAllowed(ctx: Context) =
        setOf(ctx.packageName, Kiosk.PLAY_STORE, "com.android.settings", "com.google.android.gms", "com.google.android.packageinstaller")

    /** Every app a grown-up can choose from. */
    fun installedApps(ctx: Context): List<AppInfo> = synchronized(lock) {
        val v = verdict(ctx); val pm = ctx.packageManager
        // MATCH_UNINSTALLED_PACKAGES: also the installed apps Mustache OS keeps hidden.
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launcher, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName !in neverAllowed(ctx) }
            .map {
                val pkg = it.activityInfo.packageName
                val allowed = v.allowed(pkg)
                AppInfo(pkg, it.loadLabel(pm).toString(), allowed, v.block(pkg),
                    asks = if (allowed) AppPermissions.asked(ctx, pkg) else null,
                    may = if (allowed) AppPermissions.allowed(ctx, pkg) else null)
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun status(ctx: Context): PlayerStatus {
        val battery = ctx.getSystemService(BatteryManager::class.java)
        return PlayerStatus(
            model = Build.MODEL, version = BuildConfig.VERSION_NAME,
            batteryPercent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = battery.isCharging,
            rules = rules(ctx), apps = installedApps(ctx), inUse = active, usage = usage(ctx),
            freeUntil = freeUntil(ctx), now = System.currentTimeMillis(), unlocked = unlocked(ctx),
            bluetoothProblem = BluetoothLink.problem(ctx),
            volumeLimit = VolumeLimit.percent(ctx),
            zone = ZoneId.systemDefault().id,
            maintenance = RemoteMaintenance.state(ctx),
        )
    }
}
