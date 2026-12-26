package com.eviandalestudios.mustache.link

import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelTest {
    private val id = "0123456789abcdef"
    private val key = "11".repeat(32)
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Request>())
    private val answerer = Answerer({ if (it == id) key else null }) { _, r ->
        seen += r
        Reply.Log(List(500) { LogEvent(5L + it, LogEvent.Kind.USED, "music", 60) })
    }
    private val server = PlayerServer(0, answerer)

    @After fun close() = server.close()

    @Test fun `request and reply arrive`() {
        val rules = Rules(rev = 3, apps = mapOf("a" to AppRule(true, 10)), bedtime = Bedtime(1200, 420))
        val reply = PlayerClient("127.0.0.1", server.port, id, key).call(Request.SetRules(rules))
        assertEquals(listOf<Request>(Request.SetRules(rules)), seen)
        assertEquals(60, (reply as Reply.Log).events[499].seconds)
    }

    @Test fun `unknown phone and wrong key get nothing`() {
        assertThrows(NotPairedException::class.java) {
            PlayerClient("127.0.0.1", server.port, "ffffffffffffffff", key).call(Request.GetStatus)
        }
        assertThrows(Exception::class.java) { PlayerClient("127.0.0.1", server.port, id, "22".repeat(32)).call(Request.GetStatus) }
        assertEquals(0, seen.size)
    }

    /** A listener on the Wi-Fi records a call, then replays it, and also tries it with one bit changed. */
    @Test fun `recorded or changed calls are refused`() {
        for (flip in listOf(false, true)) {
            seen.clear()
            val proxy = ServerSocket(0)
            var recorded = ByteArray(0)
            thread {
                proxy.accept().use { c -> Socket("127.0.0.1", server.port).use { s ->
                    val hello = ByteArray(44).also { DataInputStream(c.getInputStream()).readFully(it) }
                    s.getOutputStream().write(hello)
                    c.getOutputStream().write(ByteArray(32).also { DataInputStream(s.getInputStream()).readFully(it) })
                    val din = DataInputStream(c.getInputStream())
                    val size = din.readInt()
                    val body = ByteArray(size).also(din::readFully)
                    if (flip) body[3] = (body[3].toInt() xor 1).toByte()
                    val frame = java.nio.ByteBuffer.allocate(4 + size).putInt(size).put(body).array()
                    recorded = hello + frame
                    s.getOutputStream().write(frame)
                    runCatching { s.getInputStream().copyTo(c.getOutputStream()) }
                } }
            }
            val call = runCatching { PlayerClient("127.0.0.1", proxy.localPort, id, key).call(Request.GiveTime(30)) }
            assertEquals(!flip, call.isSuccess)
            assertEquals(if (flip) 0 else 1, seen.size)
            Socket("127.0.0.1", server.port).use { s ->
                s.getOutputStream().write(recorded)
                assertEquals(32, s.getInputStream().readBytes().size) // only the player's random, no reply
            }
            assertEquals(if (flip) 0 else 1, seen.size)
        }
    }

    /** Bluetooth's small pieces, including the smallest there are. */
    @Test fun `the same call works in pieces`() {
        for (mtu in listOf(23, 185, 517)) {
            val toPlayer = ChunkInput(); val toPhone = ChunkInput()
            thread { answerer.answer(toPlayer, ChunkOutput({ Ble.pieceSize(mtu) }) { toPhone.add(it); true }); toPhone.end() }
            val reply = callOver(toPhone, ChunkOutput({ Ble.pieceSize(mtu) }) { toPlayer.add(it); true }, id, key, Request.GetLog)
            assertEquals(500, (reply as Reply.Log).events.size)
        }
        val toPlayer = ChunkInput(); val toPhone = ChunkInput()
        thread { answerer.answer(toPlayer, ChunkOutput({ 20 }) { toPhone.add(it); true }); toPhone.end() }
        assertThrows(NotPairedException::class.java) {
            callOver(toPhone, ChunkOutput({ 20 }) { toPlayer.add(it); true }, "f".repeat(16), key, Request.GetLog)
        }
    }

    /** Phone and player are updated at different times. */
    @Test fun `a side that knows less still understands`() {
        val status = PlayerStatus("G7", "0.6.0", 50, false, Rules(), emptyList(), now = 1, maintenance = Maintenance("9", "music"))
        val text = LinkJson.encodeToString(PlayerStatus.serializer(), status)
        // A later player with one more update step, and one more thing to say.
        val later = text.replace("\"IDLE\"", "\"PAUSED\"").replace("\"android\"", "\"new\":1,\"android\"")
        assertEquals(status, LinkJson.decodeFromString(PlayerStatus.serializer(), later))
        // A player from before Maintenance.
        val old = LinkJson.encodeToString(PlayerStatus.serializer(), status.copy(maintenance = null))
        assertTrue("maintenance" !in old)
        assertNull(LinkJson.decodeFromString(PlayerStatus.serializer(), old).maintenance)
    }

    @Test fun `hkdf matches RFC 5869 test 1`() {
        assertArrayEquals(
            unhex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"),
            hkdf(unhex("0b".repeat(22)), unhex("000102030405060708090a0b0c"), unhex("f0f1f2f3f4f5f6f7f8f9")),
        )
    }

    @Test fun `pairing code round trip`() {
        val p = Pairing(id, key, "00c0ffee", "SM-T220", listOf("192.168.1.5", "10.0.255.1"), DEFAULT_PORT)
        assertEquals(p, Pairing.decode(p.encode()))
        assertNull(Pairing.decode("https://example.com"))
        assertNull(Pairing.decode("MUSTACHEOS1:nope"))
        assertNull(Pairing.decode(p.encode().take(60)))
        assertTrue(p.encode().length <= 106) // fits QR version 6 with medium error correction
    }
}
