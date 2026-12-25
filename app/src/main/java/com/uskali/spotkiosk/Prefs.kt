package com.uskali.spotkiosk

import android.content.Context

class Prefs(ctx: Context) {
    enum class Mode { PASSTHROUGH, SHELL }

    private val sp = ctx.getSharedPreferences("kiosk", Context.MODE_PRIVATE)

    var mode: Mode
        get() = Mode.valueOf(sp.getString("mode", Mode.SHELL.name)!!)
        set(v) = sp.edit().putString("mode", v.name).apply()

    /** Package the kiosk is locked to. Default Spotify. Changing it forces a full policy re-apply. */
    var targetPackage: String
        get() = sp.getString("target", Kiosk.SPOTIFY)!!
        set(v) { sp.edit().putString("target", v).remove("policy_stamp").commit() }

    /** Loudest volume in percent; 100 = no limit (VolumeLimit). */
    var volumeLimit: Int
        get() = sp.getInt("volume_limit", VolumeLimit.NONE)
        set(v) { sp.edit().putInt("volume_limit", v).commit() }

    /** Light screens instead of the usual black ones (KioskScreen). */
    var lightLook: Boolean
        get() = sp.getBoolean("light_look", false)
        set(v) { sp.edit().putBoolean("light_look", v).commit() }

    var setupMode: Boolean
        get() = sp.getBoolean("setup", false)
        set(v) { sp.edit().putBoolean("setup", v).commit() }

    /** elapsedRealtime() deadline of setup mode. */
    var setupUntil: Long
        get() = sp.getLong("setup_until", 0L)
        set(v) { sp.edit().putLong("setup_until", v).commit() }

    /** Which start of the player [setupUntil] belongs to: elapsedRealtime() begins again at every start. */
    var setupBoot: Int
        get() = sp.getInt("setup_boot", 0)
        set(v) { sp.edit().putInt("setup_boot", v).commit() }

    /** elapsedRealtime() deadline of the current Settings maintenance window; 0 = closed. */
    var maintenanceUntil: Long
        get() = sp.getLong("maint_until", 0L)
        set(v) { sp.edit().putLong("maint_until", v).commit() }

    /** "versionCode|target|setup" of the last full applyPolicy(); null forces a re-apply. */
    var policyStamp: String?
        get() = sp.getString("policy_stamp", null)
        set(v) = sp.edit().putString("policy_stamp", v).apply()

    /** Location on for Google Find My Device. Off by default to save battery. */
    var findMyPlayer: Boolean
        get() = sp.getBoolean("find_my_player", false)
        set(v) { sp.edit().putBoolean("find_my_player", v).remove("policy_stamp").commit() }

    /** "package/what" for everything a grown-up allowed an app to use (AppPermissions). */
    var appPermissions: Set<String>
        get() = sp.getStringSet("app_permissions", emptySet())!!.toSet()
        set(v) { sp.edit().putStringSet("app_permissions", v).commit() }

    /** Device notes the parent already dismissed (their text joined); the popup shows again if they change. */
    var deviceNotesSeen: String?
        get() = sp.getString("device_notes_seen", null)
        set(v) = sp.edit().putString("device_notes_seen", v).apply()

    // PIN state, owned by PinStore.
    var pinHash: String?
        get() = sp.getString("pin_hash", null)
        set(v) { sp.edit().putString("pin_hash", v).remove("pin").commit() }

    var pinSalt: String?
        get() = sp.getString("pin_salt", null)
        set(v) { sp.edit().putString("pin_salt", v).commit() }

    var fails: Int
        get() = sp.getInt("pin_fails", 0)
        set(v) { sp.edit().putInt("pin_fails", v).commit() }

    /** elapsedRealtime() until which PIN entry is refused. */
    var lockUntil: Long
        get() = sp.getLong("pin_lock_until", 0L)
        set(v) { sp.edit().putLong("pin_lock_until", v).commit() }
}
