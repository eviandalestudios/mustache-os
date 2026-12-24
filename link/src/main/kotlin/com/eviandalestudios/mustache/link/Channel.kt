package com.eviandalestudios.mustache.link

import java.io.Closeable
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/*
 * The connection between phone and player: a socket on the home Wi-Fi, or Bluetooth (Chunks.kt).
 *
 * Both sides know one random 256-bit key per phone, handed over by the QR code. Nothing readable
 * goes over the network:
 *   phone  -> "MOS1", phone id (8 bytes), random (32 bytes)
 *   player -> random (32 bytes)
 * Both randoms and the key give one fresh AES-256-GCM key per direction and connection (HKDF-SHA256).
 * Then messages: length (4 bytes), ciphertext. The nonce is a counter, so a message that is
 * changed, repeated, reordered or recorded from another connection fails to decrypt, and the
 * connection ends. Without the key the player answers nothing.
 */

const val DEFAULT_PORT = 47321
const val SERVICE_TYPE = "_mustacheos._tcp."
private val MAGIC = "MOS1".toByteArray()
private const val MAX_FRAME = 1 shl 20
private const val TIMEOUT_MS = 8_000

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

/** HKDF-SHA256, one block (32 bytes) of output. */
internal fun hkdf(key: ByteArray, salt: ByteArray, info: ByteArray) = hmac(hmac(salt, key), info + 1)

/** Compressed, because Bluetooth is slow and the activity log is long and repetitive. */
private fun pack(text: String): ByteArray =
    ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()

private fun unpack(data: ByteArray): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    InflaterInputStream(data.inputStream()).use { input ->
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > 8 * MAX_FRAME) throw IOException("too long")
        }
    }
    return out.toByteArray().decodeToString()
}

private class Pipe(input: InputStream, output: OutputStream, sendKey: ByteArray, receiveKey: ByteArray) {
    private val input = DataInputStream(input)
    private val output = DataOutputStream(output.buffered())
    private val sendKey = SecretKeySpec(sendKey, "AES")
    private val receiveKey = SecretKeySpec(receiveKey, "AES")
    private var sent = 0L
    private var received = 0L

    fun send(text: String) {
        val data = crypt(Cipher.ENCRYPT_MODE, sendKey, sent++, pack(text))
        output.writeInt(data.size); output.write(data); output.flush()
    }

    fun receive(): String {
        val size = input.readInt()
        if (size !in 16..MAX_FRAME) throw IOException("bad frame")
        val data = ByteArray(size).also(input::readFully)
        return unpack(crypt(Cipher.DECRYPT_MODE, receiveKey, received++, data))
    }

    private fun crypt(mode: Int, key: SecretKeySpec, count: Long, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, key, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(count).array()))
            doFinal(data)
        }
}

private fun pipe(
    input: InputStream, output: OutputStream, key: ByteArray, id: ByteArray,
    phoneRandom: ByteArray, playerRandom: ByteArray, isPhone: Boolean,
): Pipe {
    val salt = phoneRandom + playerRandom
    val toPlayer = hkdf(key, salt, "mos1 to player".toByteArray() + id)
    val toPhone = hkdf(key, salt, "mos1 to phone".toByteArray() + id)
    return if (isPhone) Pipe(input, output, toPlayer, toPhone) else Pipe(input, output, toPhone, toPlayer)
}

private fun random32() = ByteArray(32).also { SecureRandom().nextBytes(it) }

/** The player is there but doesn't know this phone (any more). */
class NotPairedException : IOException("The player doesn't know this phone")

/** Phone side of one call, over any connection. */
fun callOver(input: InputStream, output: OutputStream, id: String, key: String, request: Request): Reply {
    val mine = random32()
    output.write(MAGIC + unhex(id) + mine); output.flush()
    val theirs = ByteArray(32)
    try { DataInputStream(input).readFully(theirs) } catch (_: EOFException) { throw NotPairedException() }
    val pipe = pipe(input, output, unhex(key), unhex(id), mine, theirs, isPhone = true)
    pipe.send(LinkJson.encodeToString(Request.serializer(), request))
    return LinkJson.decodeFromString(Reply.serializer(), pipe.receive())
}

/** Phone side on the Wi-Fi. One connection per call: the player is usually asleep, so none is kept open. */
class PlayerClient(private val host: String, private val port: Int, private val id: String, private val key: String) {
    fun call(request: Request, connectMs: Int = 2_500): Reply = Socket().use { s ->
        s.connect(InetSocketAddress(host, port), connectMs)
        s.soTimeout = TIMEOUT_MS
        callOver(s.getInputStream(), s.getOutputStream(), id, key, request)
    }
}

/** Player side of one call, over any connection. [keyOf] gives the key of a phone id, or null. */
class Answerer(private val keyOf: (id: String) -> String?, private val handle: (id: String, Request) -> Reply) {
    /** Returns without a word if the caller isn't a paired phone. Throws when the connection breaks. */
    fun answer(input: InputStream, output: OutputStream) {
        val hello = ByteArray(MAGIC.size + 8 + 32)
        DataInputStream(input).readFully(hello)
        if (!hello.copyOf(MAGIC.size).contentEquals(MAGIC)) return
        val id = hello.copyOfRange(MAGIC.size, MAGIC.size + 8)
        val key = keyOf(hex(id)) ?: return
        val mine = random32()
        output.write(mine); output.flush()
        val pipe = pipe(input, output, unhex(key), id, hello.copyOfRange(MAGIC.size + 8, hello.size), mine, isPhone = false)
        val request = LinkJson.decodeFromString(Request.serializer(), pipe.receive())
        val reply = runCatching { handle(hex(id), request) }
            .getOrElse { Reply.Error(it.message ?: it.javaClass.simpleName) }
        pipe.send(LinkJson.encodeToString(Reply.serializer(), reply))
    }
}

/** Player side on the Wi-Fi. Each connection gets a thread; [Answerer] does the talking. */
class PlayerServer(port: Int, private val answerer: Answerer) : Closeable {
    private val server = ServerSocket(port)
    private val slots = Semaphore(8)
    val port: Int get() = server.localPort

    init {
        thread(name = "parent-link", isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: continue
                if (!slots.tryAcquire()) { runCatching { s.close() }; continue }
                thread(name = "parent-link-call", isDaemon = true) {
                    try {
                        s.use { it.soTimeout = TIMEOUT_MS; answerer.answer(it.getInputStream(), it.getOutputStream()) }
                    } catch (_: Exception) {
                    } finally { slots.release() }
                }
            }
        }
    }

    override fun close() = server.close()
}
