package com.uskali.spotkiosk

import android.content.Context
import android.media.AudioManager
import android.util.Log

/**
 * The loudest the volume can go, set by a grown-up in Maintenance or from the parent phone.
 * Android has no such setting, so GuardService watches the volume and turns it back down here.
 * It limits the player: headphones with their own volume buttons can still be turned up themselves.
 */
object VolumeLimit {
    const val NONE = 100
    val CHOICES = listOf(NONE, 80, 70, 60, 50, 40, 30) // all fit on the G7 without scrolling

    fun percent(ctx: Context) = Prefs(ctx).volumeLimit
    fun isOn(ctx: Context) = percent(ctx) < NONE

    fun set(ctx: Context, percent: Int) {
        Prefs(ctx).volumeLimit = percent.coerceIn(CHOICES.last(), NONE)
        enforce(ctx)
        GuardService.sync(ctx)
    }

    /** Android's volume has few steps (often 15). Never 0: a limit isn't mute. */
    fun step(max: Int, percent: Int) = (max * percent / 100).coerceIn(1, max)

    fun enforce(ctx: Context) {
        if (!isOn(ctx) || !Kiosk.isOwner(ctx)) return
        val audio = ctx.getSystemService(AudioManager::class.java)
        val top = step(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), percent(ctx))
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) <= top) return
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, top, 0) }
            .onFailure { Log.w(AdminReceiver.TAG, "volume limit: ${it.message}") }
    }
}
