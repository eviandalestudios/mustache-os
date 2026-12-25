package com.uskali.spotkiosk

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.util.Log
import com.eviandalestudios.mustache.link.APP_PERMISSIONS

/**
 * What the apps on this player may use. Android would ask whoever holds the player, and here that
 * is a child, so Android never asks. Every app on the home screen gets what playing needs
 * (notifications for its controls, Bluetooth headphones). The rest a grown-up decides per app, in
 * Maintenance or from their phone, and it is off until they do. What isn't listed here at all
 * (location while the app is closed, for one) no app gets.
 */
object AppPermissions {
    /** The ids and their names are in [APP_PERMISSIONS], shared with the parent's phone. */
    private val GROUPS: Map<String, List<String>> = mapOf(
        "microphone" to listOf(Manifest.permission.RECORD_AUDIO),
        "camera" to listOf(Manifest.permission.CAMERA),
        "files" to listOf(
            Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE,
            "android.permission.READ_MEDIA_AUDIO", "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.ACCESS_MEDIA_LOCATION",
        ),
        "nearby" to listOf(
            "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.NEARBY_WIFI_DEVICES", "android.permission.UWB_RANGING",
        ),
        // Only while the app is open. Location itself is switched on for as long as an app has this (Kiosk.locationWanted).
        LOCATION to listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        "contacts" to listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.GET_ACCOUNTS),
        "calendar" to listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
        "phone" to listOf(
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS, Manifest.permission.CALL_PHONE,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.ADD_VOICEMAIL, Manifest.permission.USE_SIP,
        ),
        "messages" to listOf(
            Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_WAP_PUSH, Manifest.permission.RECEIVE_MMS,
        ),
        "body" to listOf(Manifest.permission.BODY_SENSORS, "android.permission.ACTIVITY_RECOGNITION"),
    )
    private const val LOCATION = "location"

    /** Every app on the home screen: its notification with the play controls, and Bluetooth headphones. */
    private val ALWAYS = setOf("android.permission.POST_NOTIFICATIONS", "android.permission.BLUETOOTH_CONNECT")

    /** What the usual apps need to do their job, without a grown-up having to find a switch first. */
    private fun builtIn(ctx: Context, pkg: String): Set<String> = when (pkg) {
        // Twirl writes its songs to Music/Twirl, and the main app (Spotify: Local Files) plays them from there.
        Kiosk.TWIRL -> setOf(
            Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE, "android.permission.READ_MEDIA_AUDIO",
        )
        Kiosk.target(ctx) -> setOf(Manifest.permission.READ_EXTERNAL_STORAGE, "android.permission.READ_MEDIA_AUDIO")
        else -> emptySet()
    }

    /** The choices [pkg] has: a grown-up can only allow what the app itself says it uses. */
    fun asked(ctx: Context, pkg: String): List<String> {
        val pm = ctx.packageManager
        val requested = requested(pm, pkg).toSet()
        val fixed = ALWAYS + builtIn(ctx, pkg)
        return GROUPS.filter { (_, permissions) -> permissions.any { it in requested && it !in fixed && isDangerous(pm, it) } }.keys.toList()
    }

    /** What a grown-up allowed [pkg]. */
    fun allowed(ctx: Context, pkg: String): List<String> {
        val ticked = Prefs(ctx).appPermissions
        return GROUPS.keys.filter { "$pkg/$it" in ticked }
    }

    fun set(ctx: Context, pkg: String, groups: Collection<String>) {
        val prefs = Prefs(ctx)
        prefs.appPermissions = prefs.appPermissions.filterNot { it.startsWith("$pkg/") }.toSet() +
            groups.filter { it in GROUPS }.map { "$pkg/$it" }
        if (Kiosk.isOwner(ctx)) Kiosk.applyLocation(ctx, prefs.findMyPlayer) // on or off with the first or last app that may use it
        apply(ctx)
    }

    /** An app on the home screen may use the player's location, so location has to be on. */
    fun locationAllowed(ctx: Context): Boolean {
        val known = Controls.knownApps(ctx)
        return Prefs(ctx).appPermissions.any { it.substringAfter('/') == LOCATION && it.substringBefore('/') in known }
    }

    /** How many apps a grown-up allowed something. */
    fun count(ctx: Context): Int {
        val known = Controls.knownApps(ctx)
        return Prefs(ctx).appPermissions.map { it.substringBefore('/') }.filter { it in known }.toSet().size
    }

    /** Make Android match. Safe to repeat: only what differs is changed. */
    fun apply(ctx: Context) {
        if (!Kiosk.isOwner(ctx)) return
        val app = ctx.applicationContext
        Kiosk.executor.execute {
            runCatching { applyNow(app) }.onFailure { Log.w(AdminReceiver.TAG, "permissions: ${it.message}") }
        }
    }

    private fun applyNow(ctx: Context) {
        val dpm = Kiosk.dpm(ctx); val admin = AdminReceiver.component(ctx); val pm = ctx.packageManager
        val known = Controls.knownApps(ctx)
        val ticked = Prefs(ctx).appPermissions
        for (info in pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
            val pkg = info.packageName
            if (pkg == ctx.packageName) continue // Kiosk.grantSelf
            val ours = pkg in known
            val system = ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
            // What came with the player (Google's own services among it) is left as Android set it up.
            if (!ours && system) continue
            // Parts of Android that share one identity share their permissions too: taking one
            // away here would take it from all of them. Those only ever get, never lose.
            val shared = info.sharedUserId != null
            val wanted = if (!ours) emptySet() else ALWAYS + builtIn(ctx, pkg) +
                GROUPS.filter { "$pkg/${it.key}" in ticked }.values.flatten()
            val asked = info.requestedPermissions.orEmpty().filter { isDangerous(pm, it) }
            // Taking away first, giving second. From Android 10 a no to one permission is also a no
            // to those Android derives from it (writing files takes reading files with it), so a
            // yes has to come after it to stand.
            for (giving in listOf(false, true)) for (permission in asked) {
                if ((permission in wanted) != giving) continue
                runCatching {
                    val now = dpm.getPermissionGrantState(admin, pkg, permission)
                    val to = when {
                        giving -> DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                        shared -> now
                        ours -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                        // Not on the home screen, but handed this without anyone asking by Mustache OS 0.4.0 or older.
                        now == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                        else -> now
                    }
                    if (to != now && !dpm.setPermissionGrantState(admin, pkg, permission, to))
                        Log.w(AdminReceiver.TAG, "permission $pkg $permission: Android refused")
                }.onFailure { Log.w(AdminReceiver.TAG, "permission $pkg $permission: ${it.message}") }
            }
        }
    }

    /** Mustache OS is being removed: hand every decision back to Android's own settings. */
    fun release(ctx: Context) {
        val dpm = Kiosk.dpm(ctx); val admin = AdminReceiver.component(ctx); val pm = ctx.packageManager
        for (info in pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
            for (permission in info.requestedPermissions.orEmpty()) {
                if (!isDangerous(pm, permission)) continue
                runCatching {
                    if (dpm.getPermissionGrantState(admin, info.packageName, permission) != DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
                        dpm.setPermissionGrantState(admin, info.packageName, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
                }
            }
        }
        Prefs(ctx).appPermissions = emptySet()
    }

    private fun requested(pm: PackageManager, pkg: String): List<String> = runCatching {
        pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES).requestedPermissions.orEmpty().toList()
    }.getOrDefault(emptyList())

    private val dangerous = HashMap<String, Boolean>()

    /** Only these does Android ever ask about; the others an app has from the moment it is installed. */
    private fun isDangerous(pm: PackageManager, permission: String): Boolean = synchronized(dangerous) {
        dangerous.getOrPut(permission) {
            runCatching { pm.getPermissionInfo(permission, 0).protection == PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)
        }
    }
}
