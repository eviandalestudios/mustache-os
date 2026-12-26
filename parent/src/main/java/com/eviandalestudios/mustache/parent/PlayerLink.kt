package com.eviandalestudios.mustache.parent

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import com.eviandalestudios.mustache.link.LinkJson
import com.eviandalestudios.mustache.link.NotPairedException
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.PlayerClient
import com.eviandalestudios.mustache.link.PlayerStatus
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.Rules
import com.eviandalestudios.mustache.link.SERVICE_TYPE
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A paired player, with the last thing it told us so the app has something to show while it sleeps. */
@Serializable
data class Player(
    val pairing: Pairing,
    val name: String,
    val status: PlayerStatus? = null,
    val seenAt: Long = 0,
    /** Changes the player hasn't got yet. Its rev is the player's rev they were made on. */
    val waiting: Rules? = null,
) {
    val rules: Rules get() = waiting ?: status?.rules ?: Rules()
}

/** Everything the app remembers. It stays on this phone. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("players", Context.MODE_PRIVATE)
    private val list = ListSerializer(Player.serializer())

    fun load(): List<Player> =
        sp.getString("players", null)?.let { runCatching { LinkJson.decodeFromString(list, it) }.getOrNull() } ?: emptyList()

    fun save(players: List<Player>) =
        sp.edit().putString("players", LinkJson.encodeToString(list, players.filter { !it.isSample })).apply()
}

/** Finds a player on the Wi-Fi, or over Bluetooth if the parent turned that on, and asks it something. */
class PlayerLink(private val ctx: Context) {
    val bluetooth = BluetoothPhone(ctx)
    private var bluetoothAt = NEVER
    /** The pretend player, once somebody looks at it. */
    var sample: SamplePlayer? = null
    /** The last call went over Bluetooth. */
    val isBluetooth get() = bluetoothAt != NEVER

    /** The reply, and the pairing with the address that worked first in line. */
    suspend fun call(p: Pairing, request: Request, useBluetooth: Boolean): Pair<Reply, Pairing> = withContext(Dispatchers.IO) {
        if (p.id == SamplePlayer.PAIRING.id) {
            bluetoothAt = NEVER
            return@withContext (sample ?: throw IOException("no sample")).answer(request) to p
        }
        // Away from the Wi-Fi, don't wait for it to fail before every single call.
        val lately = SystemClock.elapsedRealtime() - bluetoothAt < 60_000
        if (useBluetooth && lately) overBluetooth(p, request)?.let { return@withContext it }
        for (host in p.hosts) attempt(p, host, p.port, request)?.let { return@withContext it }
        // The router may have given the player another address since.
        val found = withTimeoutOrNull(4_000) { discover(p.player) }
        if (found != null) attempt(p, found.first, found.second, request)?.let { return@withContext it }
        if (useBluetooth && !lately) overBluetooth(p, request)?.let { return@withContext it }
        throw IOException("not reachable")
    }

    private fun overBluetooth(p: Pairing, request: Request): Pair<Reply, Pairing>? {
        val reply = bluetooth.call(p, request)
        bluetoothAt = if (reply != null) SystemClock.elapsedRealtime() else NEVER
        return reply?.let { it to p }
    }

    private fun attempt(p: Pairing, host: String, port: Int, request: Request): Pair<Reply, Pairing>? = try {
        val reply = PlayerClient(host, port, p.id, p.key).call(request)
        bluetoothAt = NEVER
        reply to p.copy(hosts = (listOf(host) + p.hosts).distinct().take(4), port = port)
    } catch (e: NotPairedException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun discover(playerId: String): Pair<String, Int>? {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val found = CompletableDeferred<Pair<String, Int>?>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) {
                if (!s.serviceName.startsWith("MustacheOS-$playerId")) return
                @Suppress("DEPRECATION")
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        found.complete((s.host?.hostAddress ?: return) to s.port)
                    }
                })
            }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { found.complete(null) }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        return try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            found.await()
        } catch (_: RuntimeException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    private companion object { const val NEVER = -1_000_000L }
}
