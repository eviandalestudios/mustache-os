package com.yotoplay.yoto

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.PowerManager
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.sin

class MusicActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TextView(this).apply { text = "Test music playing"; textSize = 24f })
        startForegroundService(Intent(this, MusicService::class.java))
        // Like an app that wants more than it needs. On a Mustache OS player nobody is asked.
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
    }
}

/**
 * An allowed app trying to show a screen of an app that isn't allowed, inside its own window:
 * the share sheet ("how" = share) or a page of Android's Settings ("how" = settings).
 */
class LeaveActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TextView(this).apply { text = "Trying to leave"; textSize = 24f })
        val out = if (intent.getStringExtra("how") == "settings") Intent(android.provider.Settings.ACTION_DATE_SETTINGS)
            else Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello"), "Share")
        runCatching { startActivity(out) }
    }
}

class MusicService : Service() {
    private var track: AudioTrack? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("m", "Music", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "m").setSmallIcon(android.R.drawable.ic_media_play).build())
        if (track != null) return START_NOT_STICKY
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        getSystemService(AudioManager::class.java).requestAudioFocus(
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(media)
                .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS) stopSelf() }.build())
        val rate = 44_100
        val tone = ShortArray(rate) { (sin(2 * PI * 440 * it / rate) * 3000).toInt().toShort() }
        track = AudioTrack.Builder().setAudioAttributes(media).setTransferMode(AudioTrack.MODE_STATIC)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(tone.size * 2).build().apply { write(tone, 0, tone.size); setLoopPoints(0, tone.size, -1); play() }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "test:music").apply { acquire(600_000) }
        return START_NOT_STICKY
    }

    override fun onDestroy() { track?.release(); track = null; wake?.release(); super.onDestroy() }
}
