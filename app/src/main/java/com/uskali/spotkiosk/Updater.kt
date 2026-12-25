package com.uskali.spotkiosk

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Updates Mustache OS itself from the latest GitHub release, started by a grown-up in Maintenance.
 * Nothing runs in the background. A device owner may install without Android's own prompt, and
 * Android refuses an APK that isn't signed with the key this player was set up with.
 */
object Updater {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val percent: Int) : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private const val TIMEOUT_MS = 20_000
    private const val MAX_APK_BYTES = 100L * 1024 * 1024

    private val main = Handler(Looper.getMainLooper())
    // Not Kiosk.executor: a slow download there would hold up locking the player.
    private val worker = Executors.newSingleThreadExecutor()

    /** Set on the main thread only. Outlives AdminActivity, which finishes itself when the screen goes off. */
    @Volatile var state: State = State.Idle
        private set
    /** Told (on the main thread) about every change of [state]. */
    var listener: ((State) -> Unit)? = null

    val busy get() = state is State.Checking || state is State.Downloading || state is State.Installing

    fun check() {
        if (busy) return
        publish(State.Checking)
        run("Couldn't check. Is the player on Wi-Fi?") {
            val release = Release.parse(open(BuildConfig.UPDATE_URL).use { it.inputStream.reader().readText() })
            post(if (release != null && Release.isNewer(release.version, BuildConfig.VERSION_NAME))
                State.Available(release) else State.UpToDate)
        }
    }

    fun install(ctx: Context, release: Release) {
        if (busy) return
        val app = ctx.applicationContext
        if (!Kiosk.isOwner(app)) { publish(State.Failed("Mustache OS isn't set up as the device owner, so it can't update itself.")); return }
        publish(State.Downloading(0))
        run("The download stopped. Check the Wi-Fi and try again.") {
            val apk = File(app.cacheDir, "update.apk")
            // Started from a phone, the player's screen may be off: don't let it doze off halfway.
            val awake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MustacheOS:update")
            awake.acquire(10 * 60_000L)
            try {
                download(release, apk)
                val info = app.packageManager.getPackageArchiveInfo(apk.path, 0)
                if (info?.packageName != app.packageName) throw IOException("not a Mustache OS APK: ${info?.packageName}")
                post(State.Installing)
                commit(app, apk)
            } finally {
                apk.delete()
                if (awake.isHeld) awake.release()
            }
        }
    }

    private fun download(release: Release, to: File) {
        if (release.size !in 1..MAX_APK_BYTES) throw IOException("unexpected size ${release.size}")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var shown = 0
        open(release.apkUrl).use { c ->
            to.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = c.inputStream.read(buf)
                    if (n < 0) break
                    done += n
                    if (done > release.size) throw IOException("longer than the ${release.size} bytes expected")
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    val percent = (done * 100 / release.size).toInt()
                    if (percent != shown) { shown = percent; post(State.Downloading(percent)) }
                }
            }
        }
        if (done != release.size) throw IOException("got $done of ${release.size} bytes")
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256 != null && release.sha256 != sha) throw IOException("checksum mismatch: $sha")
    }

    /** On success Android kills this process and BootReceiver (MY_PACKAGE_REPLACED) brings the home screen back. */
    private fun commit(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("MustacheOS.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Mutable: Android adds the result to this intent.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    internal fun onInstallResult(status: Int, message: String?) {
        if (status == PackageInstaller.STATUS_SUCCESS) return
        Log.w(AdminReceiver.TAG, "update failed: $status $message")
        publish(State.Failed(when (status) {
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "This player was set up with a different signing key, so it can only be updated from the PC it was set up with."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space on the player."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This version doesn't work on this player."
            else -> "Android refused the update. The player still has the version it had."
        }))
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        c.setRequestProperty("User-Agent", "MustacheOS")
        if (c.responseCode != HttpURLConnection.HTTP_OK) {
            val code = c.responseCode
            c.disconnect()
            throw IOException("HTTP $code from $url")
        }
        return c
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T =
        try { block(this) } finally { disconnect() }

    private fun run(failure: String, work: () -> Unit) = worker.execute {
        runCatching(work).onFailure {
            Log.w(AdminReceiver.TAG, "update: $it")
            post(State.Failed(failure))
        }
    }

    private fun post(s: State) { main.post { publish(s) } }

    private fun publish(s: State) {
        state = s
        listener?.invoke(s)
    }
}

/** Android's answer to an update install. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onInstallResult(
        intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
    )
}
