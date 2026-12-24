package com.uskali.spotkiosk

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.eviandalestudios.mustache.link.Answerer
import com.eviandalestudios.mustache.link.DEFAULT_PORT
import com.eviandalestudios.mustache.link.PlayerServer
import com.eviandalestudios.mustache.link.SERVICE_TYPE
import kotlin.math.abs

/**
 * Runs only while a parent phone is paired (or being paired). Keeps the time, applies the rules
 * when the clock says so, and answers the parent's phone on the home Wi-Fi. No wake locks: with
 * the screen off and nothing playing it does nothing but wait.
 */
class GuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { onTick() }
    private var server: PlayerServer? = null
    private var nsd: NsdManager.RegistrationListener? = null
    private var bluetooth: BluetoothLink? = null
    private var alarmAt = 0L

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Bluetooth switched off or on takes our service with it.
            if (i.action == BluetoothAdapter.ACTION_STATE_CHANGED) bluetooth?.stop()
            onTick()
        }
    }
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) = onTick()
    }
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { handler.post { announce() } }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("guard", "Parent phone", NotificationManager.IMPORTANCE_MIN))
        val note = Notification.Builder(this, "guard").setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("A grown-up's phone looks after this player").build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(1, note)

        val app = applicationContext
        val answerer = Answerer({ Controls.keyOf(app, it) }, { id, r -> Controls.handle(app, id, r) })
        server = runCatching { PlayerServer(DEFAULT_PORT, answerer) }.recoverCatching { PlayerServer(0, answerer) }
            .onFailure { Log.w(AdminReceiver.TAG, "parent link: ${it.message}") }.getOrNull()
        port = server?.port ?: 0
        bluetooth = BluetoothLink(app, Answerer({ Controls.keyOf(app, it) }, { id, r -> Controls.handle(app, id, r, bluetooth = true) }))

        registerReceiver(events, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        })
        getSystemService(AudioManager::class.java).registerAudioPlaybackCallback(playback, handler)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        running = this
        onTick()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        onTick()
        return START_STICKY
    }

    override fun onDestroy() {
        running = null; port = 0
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(events) }
        getSystemService(AudioManager::class.java).unregisterAudioPlaybackCallback(playback)
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        nsd?.let { l -> runCatching { getSystemService(NsdManager::class.java).unregisterService(l) } }
        getSystemService(AlarmManager::class.java).cancel(alarmIntent())
        runCatching { server?.close() }
        bluetooth?.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onTick() {
        handler.removeCallbacks(tick)
        val next = Controls.tick(applicationContext)
        if (Controls.isPairing || Controls.rules(applicationContext).bluetooth) bluetooth?.start() else bluetooth?.stop()
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        // Close to a limit, look again right when it is reached.
        if (Controls.isActive || screenOn) handler.postDelayed(tick, minOf(TICK_MS, next + 200))
        // The handler sleeps with the player; the alarm doesn't.
        val at = SystemClock.elapsedRealtime() + next + 500
        if (abs(at - alarmAt) > 5_000) {
            alarmAt = at
            val alarms = getSystemService(AlarmManager::class.java)
            runCatching { alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarmIntent()) }
                .onFailure { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarmIntent()) }
        }
    }

    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        this, 2, Intent(this, GuardReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Lets the phone find the player again after the router gave it another address. */
    private fun announce() {
        val manager = getSystemService(NsdManager::class.java)
        nsd?.let { l -> runCatching { manager.unregisterService(l) } }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w(AdminReceiver.TAG, "announce failed: $e") }
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        nsd = listener
        val info = NsdServiceInfo().apply {
            serviceName = "MustacheOS-" + Controls.playerId(applicationContext)
            serviceType = SERVICE_TYPE
            port = GuardService.port
        }
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { nsd = null; Log.w(AdminReceiver.TAG, "announce: ${it.message}") }
    }

    companion object {
        private const val TICK_MS = 15_000L
        @Volatile private var running: GuardService? = null
        /** Where the phone connects; 0 while the service isn't up. */
        @Volatile var port = 0; private set

        /** Something started or stopped: count and check now. */
        fun poke() { running?.let { it.handler.post(it.tick) } }

        /** Start or stop, whichever fits the paired phones. */
        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            val i = Intent(app, GuardService::class.java)
            val needed = Kiosk.isOwner(app) && (Controls.phones(app).isNotEmpty() || Controls.isPairing)
            if (!needed) { app.stopService(i); return }
            if (running == null) runCatching { app.startForegroundService(i) }
                .onFailure { Log.w(AdminReceiver.TAG, "guard: ${it.message}") }
        }
    }
}

/** The alarm at the end of a limit, the start or end of bedtime, or midnight. */
class GuardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        GuardService.sync(context)
        GuardService.poke()
        Controls.tick(context.applicationContext)
    }
}
