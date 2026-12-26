package com.uskali.spotkiosk

import android.Manifest
import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.Executors

/**
 * All device-owner policy in one place. Every call is safe to repeat.
 * If we are NOT device owner (e.g. first run on an emulator before
 * `dpm set-device-owner`), everything degrades to a plain launcher so the
 * UI can still be exercised.
 */
object Kiosk {
    const val SPOTIFY = "com.spotify.music"
    const val PLAY_STORE = "com.android.vending"
    /** Twirl for MustacheOS: the FM-1's songs (github.com/eviandalestudios/FM1-TWIRL, android/). Allowed beside the target. */
    const val TWIRL = "com.uskali.twirl"
    /** Yoto: the Yoto app (stories, music, cards library). Allowed beside the target, like Twirl. */
    const val YOTO = "com.yotoplay.yoto"
    private const val GMS = "com.google.android.gms"
    private const val GSF = "com.google.android.gsf"
    private const val SETTINGS = "com.android.settings"
    private const val SETUP_MS = 30 * 60 * 1000L

    /** Slow package-manager loops (hide / unhide) and boot work run here, off the main thread. */
    val executor = Executors.newSingleThreadExecutor()

    /** The single app the device is locked to. Spotify by default; changeable from Maintenance. */
    fun target(ctx: Context): String = Prefs(ctx).targetPackage

    /** Packages that may run while we're in lock-task mode. Settings is NOT here: it is
     *  allow-listed only for the moment the kiosk itself opens it (see setSettingsAllowed),
     *  otherwise the gear on the SystemUI volume popup is a way out into Settings. */
    fun allowedPackages(ctx: Context) = (listOf(ctx.packageName) + Controls.usableApps(ctx)).toTypedArray()

    /** The apps a player has without a parent phone saying otherwise. */
    fun defaultApps(ctx: Context) = setOf(target(ctx), TWIRL, YOTO)

    /** Put the current allow-list in force (the parent's rules or the clock changed it). */
    fun refreshLockTask(ctx: Context) {
        dpm(ctx).setLockTaskPackages(AdminReceiver.component(ctx), lockTaskPackages(ctx, settings = false))
    }

    private fun lockTaskPackages(ctx: Context, settings: Boolean): Array<String> {
        var list = allowedPackages(ctx).toList()
        // When an app asks for a permission, Android's permission screen starts inside that app and
        // answers by itself (see applyPolicy: the answer is no unless a grown-up allowed it). Where
        // other apps' screens are blocked inside an allowed app, that one must get through, or every
        // such question ends in an "App is not available" message.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) permissionScreen(ctx)?.let { list = list + it }
        if (settings) list = list + SETTINGS
        if (Prefs(ctx).setupMode) list = list + SETTINGS + PLAY_STORE + GMS
        return list.distinct().toTypedArray()
    }

    /** The system app that answers an app's permission question. Its name differs between makers. */
    private fun permissionScreen(ctx: Context): String? = runCatching {
        ctx.packageManager.queryIntentActivities(
            Intent("android.content.pm.action.REQUEST_PERMISSIONS"), PackageManager.MATCH_SYSTEM_ONLY
        ).firstOrNull()?.activityInfo?.packageName
    }.getOrNull()

    /** Temporarily let com.android.settings run inside lock task (Wi-Fi / Bluetooth buttons).
     *  KioskActivity.onResume turns it back off, which also finishes any Settings task. */
    fun setSettingsAllowed(ctx: Context, on: Boolean) {
        if (!isOwner(ctx)) return
        runCatching { dpm(ctx).setLockTaskPackages(AdminReceiver.component(ctx), lockTaskPackages(ctx, on)) }
            .onFailure { Log.w(AdminReceiver.TAG, "settings allow=$on: ${it.message}") }
    }

    fun dpm(ctx: Context): DevicePolicyManager =
        ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isOwner(ctx: Context): Boolean = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

    fun isSpotifyInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(target(ctx), 0); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    /** Setup mode is on and hasn't hit its 30-minute deadline. Expiry re-locks the device. */
    fun setupActive(ctx: Context): Boolean {
        val p = Prefs(ctx)
        if (!p.setupMode) return false
        // The deadline counts from when the player started. After a restart it means nothing, and
        // read as it is it would leave the player open for up to another 30 minutes.
        val left = p.setupUntil - SystemClock.elapsedRealtime()
        if (p.setupBoot == bootCount(ctx) && left > 0 && left <= SETUP_MS) return true
        Log.i(AdminReceiver.TAG, "Setup mode expired")
        setSetupMode(ctx, false)
        return false
    }

    /** Goes up by one every time the player starts. */
    private fun bootCount(ctx: Context): Int =
        runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0)

    fun setupRemainingMs(ctx: Context): Long =
        if (setupActive(ctx)) Prefs(ctx).setupUntil - SystemClock.elapsedRealtime() else 0L

    private val ALWAYS_RESTRICTIONS = listOf(
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_USB_FILE_TRANSFER,
        UserManager.DISALLOW_CONFIG_CREDENTIALS,
        UserManager.DISALLOW_APPS_CONTROL,
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS
    )

    // Restrictions are sticky; make sure nothing (an older build, a test) left behind one
    // that would break installs, SD-card use, or the Wi-Fi / Bluetooth / add-account paths.
    private val CLEARED_RESTRICTIONS = listOf(
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
        UserManager.DISALLOW_CONFIG_WIFI,
        UserManager.DISALLOW_CONFIG_BLUETOOTH,
        UserManager.DISALLOW_BLUETOOTH,
        UserManager.DISALLOW_MODIFY_ACCOUNTS
    )

    /** Lifted while setup mode is on. */
    private val INSTALL_RESTRICTIONS = listOf(
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_APPS_CONTROL,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES
    )

    fun applyPolicy(ctx: Context) {
        if (!isOwner(ctx)) { Log.w(AdminReceiver.TAG, "Not device owner; policy skipped"); return }
        // QR-code setup makes us device owner while the setup wizard is still running. Locking
        // down now (persistent HOME, lock task, hiding) would cut the wizard short, so wait: when
        // it finishes it sends HOME, which lands on KioskActivity, which calls us again.
        if (!userSetupComplete(ctx)) { Log.i(AdminReceiver.TAG, "Setup wizard still running; policy deferred"); return }
        val setup = setupActive(ctx)
        if (setup) { Log.i(AdminReceiver.TAG, "Setup mode on; policy not re-applied"); return }
        val prefs = Prefs(ctx)
        val target = target(ctx)
        // Policy is persistent; a full re-apply is only needed when its inputs change.
        val stamp = "${BuildConfig.VERSION_CODE}|$target|$setup|find=${prefs.findMyPlayer}|twirl=${isTwirlInstalled(ctx)}|yoto=${isYotoInstalled(ctx)}"
        if (prefs.policyStamp == stamp) return
        val dpm = dpm(ctx)
        val admin = AdminReceiver.component(ctx)

        // 1. Only these packages can be in the foreground.
        dpm.setLockTaskPackages(admin, lockTaskPackages(ctx, settings = false))

        // 2. What the system UI still offers inside lock task. Notifications stay so Spotify's
        //    media controls work. No Recents. No global-actions (power) menu: on the G7 it
        //    carries a Screenshot entry; power-off is "hold power ~10 s" instead.
        //    The keyguard is disabled outright.
        //    FEATURE_HOME is mandatory: DPM throws IllegalArgumentException for
        //    FEATURE_NOTIFICATIONS without it. Home is harmless here because the
        //    persistent HOME is KioskActivity, so it is also the way back out of Settings.
        //    From Android 11 an allowed app also can't open a screen of an app that isn't allowed
        //    inside its own window (a web page in the browser, Settings, a share sheet). Android 9
        //    and 10 have no switch for that.
        var features = DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
            DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            features = features or DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
        dpm.setLockTaskFeatures(admin, features)
        runCatching { dpm.setKeyguardDisabled(admin, true) }
            .onFailure { Log.w(AdminReceiver.TAG, "keyguard: ${it.message}") }

        // 3. Make us the one and only HOME; Home button always lands here.
        val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, homeFilter, ComponentName(ctx, KioskActivity::class.java))

        // 4. User restrictions. Nothing here blocks Spotify's own operation.
        //    NOTE: DISALLOW_INSTALL_APPS is deliberately NOT set: it also blocks `adb install`,
        //    i.e. updating this launcher, and Play auto-updates of Spotify. Lock task already
        //    keeps Play Store off-screen, unknown sources stay blocked, and USB debugging is
        //    switched off from Maintenance once the device is final.
        //    DISALLOW_DEBUGGING_FEATURES is applied from AdminActivity on demand.
        ALWAYS_RESTRICTIONS.forEach { dpm.addUserRestriction(admin, it) }
        CLEARED_RESTRICTIONS.forEach { dpm.clearUserRestriction(admin, it) }

        // 5. The target can't be force-stopped / cleared. No app stalls on a permission question,
        //    and no child answers one: Android says no by itself, and AppPermissions hands out
        //    what a grown-up decided.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            dpm.setUserControlDisabledPackages(admin, listOf(target))
        dpm.setPermissionPolicy(admin, DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY)

        // 6. Battery. The screen is the biggest drain on these players (the G7 has a 2000 mAh
        //    battery; its maker quotes ~5 h screen-on), and music needs no screen. So: screen off
        //    after 1 minute, auto-brightness where the player has a light sensor. Awake while
        //    charging (dock appliance).
        dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7") // AC|USB|wireless
        runCatching { dpm.setSystemSetting(admin, Settings.System.SCREEN_OFF_TIMEOUT, "60000") }
            .onFailure { Log.w(AdminReceiver.TAG, "screen timeout: ${it.message}") }
        if (ctx.packageManager.hasSystemFeature("android.hardware.sensor.light"))
            runCatching { dpm.setSystemSetting(admin, Settings.System.SCREEN_BRIGHTNESS_MODE, "1") }

        // 7. Location, for Google Find My Device. Off by default: GPS and Wi-Fi scans for it cost
        //    battery, and a player that never leaves the house doesn't need it. Grown-ups can
        //    turn it on in Maintenance ("Find my player"). Find My Device also needs a Google account.
        applyLocation(ctx, prefs.findMyPlayer)
        grantSelf(ctx)


        // 7. Hide the vendor bloat so it can't be reached from Spotify's share sheet etc.
        runCatching { dpm.setApplicationHidden(admin, target, false) }
        runCatching { dpm.setApplicationHidden(admin, TWIRL, false) }
        runCatching { dpm.setApplicationHidden(admin, YOTO, false) }
        val app = ctx.applicationContext
        executor.execute { hideEverythingExceptAllowed(app) }
        AppPermissions.apply(app)

        prefs.policyStamp = stamp
        Log.i(AdminReceiver.TAG, "Policy applied ($stamp)")
    }

    /**
     * Hide every launchable app that isn't on the allow-list or needed by the system.
     * Reversible via unhideAll(). Never hidden: launchers (HOME), enabled IMEs (or you can't
     * type a Wi-Fi password), enabled accessibility services, active device admins, Play Store
     * and GMS/GSF (updates, Integrity, billing), and anything under com.android.
     */
    private fun hideEverythingExceptAllowed(ctx: Context) {
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx); val pm = ctx.packageManager
        val imm = ctx.getSystemService(InputMethodManager::class.java)
        val a11y = ctx.getSystemService(AccessibilityManager::class.java)
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }
        // An app a parent switched off is suspended, not hidden: hiding can sign it out.
        val keep = Controls.knownApps(ctx) + ctx.packageName + PLAY_STORE + GMS + GSF + homes +
            imm.enabledInputMethodList.map { it.packageName } +
            a11y.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .map { it.resolveInfo.serviceInfo.packageName } +
            dpm.activeAdmins.orEmpty().map { it.packageName }
        runCatching { dpm.setApplicationHidden(admin, PLAY_STORE, false) } // undo older builds
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
            .filter { it !in keep && !it.startsWith("com.android") }
            .forEach { pkg ->
                runCatching { dpm.setApplicationHidden(admin, pkg, true) }
                    .onFailure { Log.w(AdminReceiver.TAG, "hide $pkg: ${it.message}") }
            }
    }

    fun unhideAll(ctx: Context) {
        val app = ctx.applicationContext
        executor.execute { unhideAllNow(app) }
    }

    private fun unhideAllNow(ctx: Context) {
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        ctx.packageManager.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .forEach { runCatching { dpm.setApplicationHidden(admin, it.packageName, false) } }
    }

    /**
     * Setup mode (30 min max): lifts install restrictions and un-hides Play Store so Spotify can
     * be installed/updated and accounts added. Turning it off (or expiry) re-applies policy.
     */
    fun setSetupMode(ctx: Context, on: Boolean) {
        val p = Prefs(ctx)
        p.setupMode = on
        p.setupUntil = if (on) SystemClock.elapsedRealtime() + SETUP_MS else 0L
        p.setupBoot = if (on) bootCount(ctx) else 0
        p.policyStamp = null
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        scheduleSetupExpiry(ctx, on)
        if (on) {
            INSTALL_RESTRICTIONS.forEach { dpm.clearUserRestriction(admin, it) }
            runCatching { dpm.setApplicationHidden(admin, PLAY_STORE, false) }
            dpm.setLockTaskPackages(admin, lockTaskPackages(ctx, settings = true))
        } else {
            applyPolicy(ctx)
        }
    }

    /**
     * Setup mode ends by itself after 30 minutes even if nobody comes back to the home screen
     * (e.g. a kid wandered off into the Play Store): an alarm brings the locked home screen back.
     */
    private fun scheduleSetupExpiry(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        val alarms = app.getSystemService(android.app.AlarmManager::class.java)
        val pi = android.app.PendingIntent.getBroadcast(
            app, 1, Intent(app, RelockReceiver::class.java).setAction(RelockReceiver.ACTION_SETUP_EXPIRED),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (on) alarms.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, Prefs(app).setupUntil + 1_000, pi)
        else alarms.cancel(pi)
    }

    /** Location is on for Find my player, or because a grown-up let an app on the home screen use it. */
    fun locationWanted(ctx: Context) = Prefs(ctx).findMyPlayer || AppPermissions.locationAllowed(ctx)

    /**
     * Location on and locked on, or off. [on] = Find my player: then Play services may use it too,
     * for Google Find My Device.
     */
    fun applyLocation(ctx: Context, on: Boolean) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        setLocationMode(ctx, on || AppPermissions.locationAllowed(ctx), highAccuracy = true)
        val grant = if (on) DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED else DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
        listOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ).forEach { perm -> runCatching { dpm.setPermissionGrantState(admin, GMS, perm, grant) } }
    }

    /**
     * Android lists nearby Wi-Fi networks and Bluetooth devices only while location is on, so the
     * Wi-Fi and Bluetooth pages turn it on while they're open. Nothing to do if Find my player
     * already keeps it on. Device-only mode, so Google's location-consent popup never appears.
     */
    fun setScanLocation(ctx: Context, on: Boolean) {
        if (!isOwner(ctx) || locationWanted(ctx)) return
        setLocationMode(ctx, on, highAccuracy = false)
    }

    private fun setLocationMode(ctx: Context, on: Boolean, highAccuracy: Boolean) {
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { dpm.setLocationEnabled(admin, on) }
                .onFailure { Log.w(AdminReceiver.TAG, "location: ${it.message}") }
        } else {
            @Suppress("DEPRECATION")
            val mode = when {
                !on -> Settings.Secure.LOCATION_MODE_OFF
                highAccuracy -> Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
                else -> Settings.Secure.LOCATION_MODE_SENSORS_ONLY
            }
            @Suppress("DEPRECATION")
            runCatching { dpm.setSecureSetting(admin, Settings.Secure.LOCATION_MODE, mode.toString()) }
                .onFailure { Log.w(AdminReceiver.TAG, "location mode: ${it.message}") }
        }
        // Locked either way so nothing else on the player can change it.
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_LOCATION)
    }

    /**
     * Bedtime and the daily limit go by this player's clock. A player that only has Wi-Fi can't tell
     * where it is, so it keeps the time zone it was set up with until a grown-up's phone says otherwise.
     */
    fun setTimeZone(ctx: Context, zone: String): Boolean {
        if (!isOwner(ctx) || zone !in java.time.ZoneId.getAvailableZoneIds()) return false
        if (zone == java.time.ZoneId.systemDefault().id) return false
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        return runCatching {
            // Android refuses a zone while it is set to pick one itself.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dpm.setAutoTimeZoneEnabled(admin, false)
            else @Suppress("DEPRECATION") dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME_ZONE, "0")
            dpm.setTimeZone(admin, zone).also { done ->
                // This app hears about the new zone a moment later; look it up again right now.
                if (done) java.util.TimeZone.setDefault(null)
            }
        }.onFailure { Log.w(AdminReceiver.TAG, "time zone: ${it.message}") }.getOrDefault(false)
    }

    /** Runtime permissions our own Wi-Fi and Bluetooth pages need. Granted silently as device owner. */
    private val SELF_PERMISSIONS = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        "android.permission.ACCESS_BACKGROUND_LOCATION", // lists networks for the parent phone with no page open
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_ADVERTISE", // the parent phone over Bluetooth
        "android.permission.NEARBY_WIFI_DEVICES"
    )

    fun grantSelf(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        SELF_PERMISSIONS.forEach { perm ->
            runCatching { dpm.setPermissionGrantState(admin, ctx.packageName, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
        }
    }

    fun isAdbLocked(ctx: Context): Boolean =
        ctx.getSystemService(UserManager::class.java).hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)

    /** Whether a PC can really connect: not blocked here, and debugging is on in Android itself. */
    fun isAdbOn(ctx: Context): Boolean = !isAdbLocked(ctx) &&
        listOf(Settings.Global.ADB_ENABLED, "adb_wifi_enabled").any { name ->
            runCatching { Settings.Global.getInt(ctx.contentResolver, name, 0) == 1 }.getOrDefault(false)
        }

    fun setAdbLocked(ctx: Context, locked: Boolean) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        if (locked) dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
        else {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
            // Setting the restriction turned USB debugging off; lifting it doesn't turn it back on.
            runCatching { dpm.setGlobalSetting(admin, Settings.Global.ADB_ENABLED, "1") }
                .onFailure { Log.w(AdminReceiver.TAG, "adb on: ${it.message}") }
        }
    }

    /** Bring KioskActivity to the front, already in lock task unless setup mode is on. */
    /** Oldest Android the current Play Store Yoto supports (Yoto 3.33+ needs Android 10; 3.32 is the last for 9). */
    const val YOTO_CURRENT_MIN_SDK = 29
    const val YOTO_LAST_FOR_OLD = "3.32"

    /**
     * Parent-facing notes about this *player*, shown in Maintenance. Empty on newer players, so
     * the warning only appears where it applies. These are limits of the device and its Android
     * version, not of Mustache OS.
     */
    fun deviceNotes(ctx: Context): List<String> {
        val notes = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT < YOTO_CURRENT_MIN_SDK) {
            notes += "This player runs Android ${android.os.Build.VERSION.RELEASE}. That's the player, not Mustache OS. " +
                "The current Yoto app needs Android 10, so the Play Store won't install it here. " +
                "Install Yoto $YOTO_LAST_FOR_OLD or older instead (the setup guide on GitHub shows how)."
        }
        val spotify = runCatching { ctx.packageManager.getApplicationInfo(SPOTIFY, 0) }.getOrNull()
        if (spotify != null) {
            val flags = spotify.flags
            val preloaded = (flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (preloaded) {
                notes += "Spotify on this player was preinstalled by its maker, and that copy may be too old to sign in. " +
                    "The Play Store often can't update a maker's copy. If sign-in fails, install the latest Spotify " +
                    "over it (the setup guide on GitHub shows how). Current Spotify itself works on Android 7 and newer."
            }
        }
        return notes
    }

    fun userSetupComplete(ctx: Context): Boolean =
        android.provider.Settings.Secure.getInt(ctx.contentResolver, "user_setup_complete", 1) == 1

    fun launchHome(ctx: Context, locked: Boolean = true) {
        // The same way the Home button starts it. Named directly, Android would open a second copy
        // in a task of its own, and unlocking one copy leaves the player locked by the other.
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setPackage(ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            if (locked && isOwner(ctx) && !setupActive(ctx))
                ctx.startActivity(intent, ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle())
            else ctx.startActivity(intent)
        }.onFailure { Log.w(AdminReceiver.TAG, "launchHome: ${it.message}") }
    }

    /** Full teardown so the device can be re-provisioned or sold. */
    fun relinquish(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val admin = AdminReceiver.component(ctx)
        VolumeLimit.set(ctx, VolumeLimit.NONE)
        Controls.clear(ctx)
        (ALWAYS_RESTRICTIONS + CLEARED_RESTRICTIONS + INSTALL_RESTRICTIONS + UserManager.DISALLOW_DEBUGGING_FEATURES)
            .distinct().forEach { dpm.clearUserRestriction(admin, it) }
        dpm.setLockTaskFeatures(admin, 0)
        dpm.setLockTaskPackages(admin, emptyArray())
        dpm.setPermissionPolicy(admin, DevicePolicyManager.PERMISSION_POLICY_PROMPT)
        runCatching { AppPermissions.release(ctx) }
        runCatching { dpm.setKeyguardDisabled(admin, false) }
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            dpm.setUserControlDisabledPackages(admin, emptyList())
        dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "0")
        dpm.clearPackagePersistentPreferredActivities(admin, ctx.packageName)
        unhideAllNow(ctx)
        Prefs(ctx).policyStamp = null
        @Suppress("DEPRECATION")
        dpm.clearDeviceOwnerApp(ctx.packageName)
    }

    fun isTwirlInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(TWIRL, 0); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    fun twirlLaunchIntent(ctx: Context): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(TWIRL)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun isYotoInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(YOTO, 0); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    fun yotoLaunchIntent(ctx: Context): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(YOTO)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    fun spotifyLaunchIntent(ctx: Context): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(target(ctx))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
}
