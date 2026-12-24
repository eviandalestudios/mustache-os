package com.eviandalestudios.mustache.link

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/*
 * Bluetooth Low Energy moves small pieces, not a stream. The phone writes pieces to one
 * characteristic, the player notifies pieces on another, and these two classes make a stream of it.
 * The player advertises only the service, never an id: a fixed id would let anyone nearby
 * recognise a child's player. The phone tries the players it finds; only its own can answer.
 */
object Ble {
    const val SERVICE = "6d757374-6163-4865-8f73-000000000001"
    const val TO_PLAYER = "6d757374-6163-4865-8f73-000000000002"
    const val TO_PHONE = "6d757374-6163-4865-8f73-000000000003"
    /** The standard "send me notifications" switch of a characteristic. */
    const val NOTIFY_SWITCH = "00002902-0000-1000-8000-00805f9b34fb"
    const val MTU = 517
    /** Bytes that fit in one piece: 3 are overhead, and 512 is the most a characteristic holds. */
    fun pieceSize(mtu: Int) = (mtu - 3).coerceIn(20, 512)
}

class ChunkInput(private val timeoutMs: Long = 8_000) : InputStream() {
    private val pieces = LinkedBlockingQueue<ByteArray>(4_096)
    private var piece = ByteArray(0)
    private var at = 0
    private var ended = false

    fun add(data: ByteArray) { if (data.isNotEmpty()) pieces.offer(data) }
    /** The other side is gone: what has arrived can still be read. */
    fun end() { pieces.offer(END) }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (ended) return -1
        if (at == piece.size) {
            piece = pieces.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: throw IOException("timed out")
            at = 0
            if (piece === END) { ended = true; return -1 }
        }
        val n = minOf(len, piece.size - at)
        piece.copyInto(b, off, at, at + n)
        at += n
        return n
    }

    private companion object { val END = ByteArray(0) }
}

/** [send] hands over one piece and returns once the other side can take the next, or false if it's gone. */
class ChunkOutput(private val pieceSize: () -> Int, private val send: (ByteArray) -> Boolean) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        var i = off
        while (i < off + len) {
            val n = minOf(pieceSize(), off + len - i)
            if (!send(b.copyOfRange(i, i + n))) throw IOException("connection lost")
            i += n
        }
    }
}
