package xendroid.compose.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SystemLinkRelayTest {

    @Test fun generateRoomCode_hasLength6AndUnambiguousAlphabet() {
        val codes = (1..32).map { SystemLink.generateRoomCode() }
        for (code in codes) {
            assertEquals(6, code.length)
            assertTrue("unexpected char in $code", code.all { it in SystemLink.ROOM_ALPHABET })
            assertFalse(code.contains('0'))
            assertFalse(code.contains('O'))
            assertFalse(code.contains('1'))
            assertFalse(code.contains('I'))
        }
        assertTrue("expected distinct codes", codes.toSet().size > 1)
    }

    @Test fun normalizeRoomCode_cleansUppercasesAndTruncates() {
        assertEquals("HALO3", SystemLink.normalizeRoomCode("  halo-3 "))
        assertEquals("AB12CD", SystemLink.normalizeRoomCode("ab_12!cd"))
        assertEquals("12345678", SystemLink.normalizeRoomCode("1234567890"))
        assertEquals("", SystemLink.normalizeRoomCode("---   "))
    }

    @Test fun parseRelayHostPort_handlesDefaultsAndValidation() {
        assertEquals("relay.example.com" to 30740, SystemLink.parseRelayHostPort("relay.example.com"))
        assertEquals("relay.example.com" to 30741, SystemLink.parseRelayHostPort("relay.example.com:30741"))
        assertEquals("127.0.0.1" to 40000, SystemLink.parseRelayHostPort("  \"udp://127.0.0.1:40000\" "))
        assertNull(SystemLink.parseRelayHostPort(""))
        assertNull(SystemLink.parseRelayHostPort(":30740"))
        assertNull(SystemLink.parseRelayHostPort("host:0"))
        assertNull(SystemLink.parseRelayHostPort("host:70000"))
        assertNull(SystemLink.parseRelayHostPort("host:abc"))
        assertNull(SystemLink.parseRelayHostPort("bad host:30740"))
    }

    @Test fun formatInvite_includesNormalizedRoomAndRelay() {
        val invite = SystemLink.formatInvite("relay.example.com", "ab-12cd")
        assertTrue(invite.contains("AB12CD"))
        assertTrue(invite.contains("relay.example.com:30740"))
    }

    @Test fun ipv6RelaySurvivesParseAndFormat() {
        for (relay in listOf("[2001:db8::1]:36000", "[2001:db8::1]", "2001:db8::1")) {
            val (host, port) = SystemLink.parseRelayHostPort(relay)!!
            assertEquals("2001:db8::1", host)
            assertEquals(host to port, SystemLink.parseRelayHostPort(SystemLink.formatRelayHostPort(host, port)))
        }
        val invite = SystemLink.parseJoinInput(SystemLink.formatInvite("[2001:db8::1]:36000", "ab12cd"))
        assertEquals(SystemLink.JoinInvite.RelayRoom("[2001:db8::1]:36000", "AB12CD"), invite)
        assertEquals("relay.example.com:36000", SystemLink.formatRelayHostPort("relay.example.com", 36000))
        assertNull("two ports, not an address", SystemLink.parseRelayHostPort("relay.example.com:1:2"))
    }

    @Test fun relayArgsBlankTheSavedRelayWhenP2pIsStagedInAuto() {
        val relay = "\"[2001:db8::1]:36000\""
        val given = listOf("--systemlink_relay=[2001:db8::1]:36000", "--systemlink_room=AB12CD")
        assertEquals(given, SystemLink.relayArgs(true, "auto", relay, "ab12cd", p2pStaged = false))
        assertEquals(given, SystemLink.relayArgs(true, "relay", relay, "ab12cd", p2pStaged = true))
        assertEquals(listOf("--systemlink_relay="), SystemLink.relayArgs(true, "auto", relay, "ab12cd", p2pStaged = true))
        assertEquals(emptyList<String>(), SystemLink.relayArgs(false, "auto", relay, "ab12cd", p2pStaged = true))
        assertEquals(emptyList<String>(), SystemLink.relayArgs(true, "p2p", relay, "ab12cd", p2pStaged = true))
        assertEquals(emptyList<String>(), SystemLink.relayArgs(true, "auto", relay, " ", p2pStaged = false))
        assertEquals(emptyList<String>(), SystemLink.relayArgs(true, "auto", null, "ab12cd", p2pStaged = false))
    }

    @Test fun relayProbe_pingPongCodecValidation() {
        val token = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val ping = RelayProbe.buildPingPacket(token)
        assertEquals(RelayProbe.PACKET_SIZE, ping.size)
        assertEquals('X'.code.toByte(), ping[0])
        assertEquals('D'.code.toByte(), ping[1])
        assertEquals('R'.code.toByte(), ping[2])
        assertEquals('1'.code.toByte(), ping[3])
        assertEquals(0x04.toByte(), ping[4])

        val pong = ping.copyOf()
        pong[4] = 0x05
        assertTrue(RelayProbe.parsePongPacket(pong, pong.size, token))
        assertFalse(RelayProbe.parsePongPacket(ping, ping.size, token))
        assertFalse(RelayProbe.parsePongPacket(pong, 12, token))
        val badToken = token.copyOf().also { it[7] = 99 }
        assertFalse(RelayProbe.parsePongPacket(pong, pong.size, badToken))
    }

    @Test fun relayProbe_loopbackUdpRoundTrip() = runBlocking {
        val ready = CountDownLatch(1)
        val serverSock = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port = serverSock.localPort
        val responder = Thread {
            serverSock.use { s ->
                s.soTimeout = 2000
                ready.countDown()
                val buf = ByteArray(64)
                val pkt = DatagramPacket(buf, buf.size)
                runCatching {
                    s.receive(pkt)
                    if (pkt.length >= 13 &&
                        buf[0] == 'X'.code.toByte() &&
                        buf[1] == 'D'.code.toByte() &&
                        buf[2] == 'R'.code.toByte() &&
                        buf[3] == '1'.code.toByte() &&
                        buf[4] == 0x04.toByte()
                    ) {
                        val reply = buf.copyOf(13)
                        reply[4] = 0x05
                        s.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                    }
                }
            }
        }
        responder.start()
        assertTrue(ready.await(2, TimeUnit.SECONDS))

        val res = RelayProbe.probe("127.0.0.1", port, timeoutMs = 1500)
        responder.join(2000)

        assertNotNull(res)
        assertTrue("Expected Ok, got $res", res is RelayProbe.ProbeResult.Ok)
        assertTrue((res as RelayProbe.ProbeResult.Ok).rttMs >= 0L)
    }
}
