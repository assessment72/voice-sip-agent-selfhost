package io.github.sparkcyf.voicesipagent.sip

import io.github.sparkcyf.voicesipagent.voice.LegState
import io.github.sparkcyf.voicesipagent.voice.Party
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class DirectOutboundTest {
    @Test
    fun directSipUriValidationRejectsUnimplementedTransportsAndBadPorts() {
        assertEquals("sip:test-user@example.test:5060;transport=udp",
            DirectSipTarget.parse("sip:test-user@EXAMPLE.test:5060;transport=UDP").uri)
        assertEquals(5060, DirectSipTarget.parse("sip:example.test").port)
        assertRejected("sips:test-user@example.test")
        assertRejected("sip:test-user@example.test:70000")
        assertRejected("sip:test-user@example.test:nope")
        assertRejected("sip:test-user@example.test;transport=tcp")
        assertRejected("sip:test-user@example.test;lr")
    }

    @Test
    fun directModeSendsInviteNotRegisterAndAnswersDigestChallengeThenSurfacesFailure() {
        val server = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).apply { soTimeout = 5_000 }
        val ua = userAgent(server)
        try {
            ua.start()
            await { ua.status.detail.startsWith("DNS_RESOLVED") }
            assertTrue("DNS-resolved direct trunk should be able to originate", ua.status.ready)
            server.soTimeout = 150
            val unexpected = ByteArray(4096)
            try {
                server.receive(DatagramPacket(unexpected, unexpected.size))
                throw AssertionError("direct outbound mode must not send REGISTER before a call")
            } catch (_: SocketTimeoutException) {
                // No registrar transaction is expected in direct-outbound mode.
            }
            server.soTimeout = 5_000

            val leg = ua.dial("sip:test-user@127.0.0.1:${server.localPort}", Party("+15551234567"))
            val first = receiveRequest(server, "INVITE")
            assertEquals("INVITE", first.method)
            assertEquals("sip:test-user@127.0.0.1:${server.localPort}", first.uri)
            assertTrue(first.contentType == "application/sdp")
            respond(server, first, 401, "Unauthorized", "WWW-Authenticate: Digest realm=\"cloudonix-test\", nonce=\"n-1\", algorithm=MD5, qop=\"auth\"\r\n")

            val retry = receiveRequest(server, "INVITE")
            assertTrue("retry should contain SIP Digest Authorization", retry.headers["Authorization"].orEmpty().startsWith("Digest "))
            assertTrue(retry.headers["Authorization"].orEmpty().contains("username=\"acct\""))
            respond(server, retry, 403, "Forbidden")
            await { leg.state == LegState.ENDED && ua.status.detail.startsWith("SIP_FAILED") }
            assertEquals("SIP_FAILED (403 Forbidden)", ua.status.detail)
            assertFalse("failed direct trunk must not be reported ready", ua.status.ready)
        } finally {
            ua.stop()
            server.close()
        }
    }

    @Test
    fun successfulDirectInviteNegotiatesG711AndUsesAckAndBye() {
        val server = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).apply { soTimeout = 5_000 }
        val ua = userAgent(server)
        try {
            ua.start()
            await { ua.status.detail.startsWith("DNS_RESOLVED") }
            val leg = ua.dial("sip:test-user@127.0.0.1:${server.localPort}", Party("+15551234567"))
            val invite = receiveRequest(server, "INVITE")
            assertEquals("application/sdp", invite.contentType)
            assertTrue(invite.bodyText.contains("RTP/AVP 0"))
            respond(server, invite, 200, "OK", "Contact: <sip:cloudonix@127.0.0.1:${server.localPort}>\r\n", ANSWER_SDP)

            receiveRequest(server, "ACK")
            await { leg.state == LegState.CONNECTED && ua.status.detail.startsWith("SIP_CALL_ESTABLISHED") }
            assertTrue(ua.status.detail.contains("PCMU"))

            leg.hangup()
            val bye = receiveRequest(server, "BYE")
            respond(server, bye, 200, "OK")
            await { leg.state == LegState.ENDED && ua.status.detail.startsWith("DNS_RESOLVED") }
            assertFalse(ua.status.detail.contains("registered"))
        } finally {
            ua.stop()
            server.close()
        }
    }

    private fun userAgent(server: DatagramSocket) = SipUserAgent(
        SipConfig(
            account = SipAccount(
                server = "127.0.0.1", port = server.localPort, username = "acct", password = "secret",
                authUsername = "acct", domain = "127.0.0.1",
            ),
            localPort = 0,
            directOutboundUri = "sip:test-user@127.0.0.1:${server.localPort};transport=udp",
            ringTimeoutMs = 4_000,
        ),
        log = object : SipLog {
            override fun info(msg: String) {}
            override fun warn(msg: String, t: Throwable?) {}
        },
        localAddressProvider = { InetAddress.getLoopbackAddress() },
    )

    private fun receiveRequest(socket: DatagramSocket, method: String): SipRequest {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val data = ByteArray(65_535)
            val packet = DatagramPacket(data, data.size)
            socket.receive(packet)
            val parsed = SipParser.parse(packet.data, packet.length) as? SipRequest ?: continue
            if (parsed.method == method) return parsed
        }
        throw AssertionError("timed out waiting for $method")
    }

    private fun respond(socket: DatagramSocket, request: SipRequest, code: Int, reason: String,
        extraHeaders: String = "", body: String = "") {
        val response = buildString {
            append("SIP/2.0 $code $reason\r\n")
            request.headers.getAll("Via").forEach { append("Via: $it\r\n") }
            append("From: ${request.headers["From"]}\r\n")
            val to = request.headers["To"]!!
            append("To: $to${if (code in 200..299 && !to.contains(";tag=")) ";tag=remote-tag" else ""}\r\n")
            append("Call-ID: ${request.callId}\r\n")
            append("CSeq: ${request.headers["CSeq"]}\r\n")
            append(extraHeaders)
            if (body.isNotEmpty()) append("Content-Type: application/sdp\r\n")
            append("Content-Length: ${body.toByteArray(StandardCharsets.UTF_8).size}\r\n\r\n")
            append(body)
        }.toByteArray(StandardCharsets.UTF_8)
        socket.send(DatagramPacket(response, response.size, requestSource(request)))
    }

    /** The remote UA port is encoded in its top Via sent-by field for this loopback test. */
    private fun requestSource(request: SipRequest): InetSocketAddress {
        val via = Regex("SIP/2.0/UDP 127\\.0\\.0\\.1:(\\d+)", RegexOption.IGNORE_CASE)
            .find(request.headers.getAll("Via").first())
        return InetSocketAddress(InetAddress.getLoopbackAddress(), via?.groupValues?.get(1)?.toInt()
            ?: throw AssertionError("could not read UA sent-by port"))
    }

    private fun await(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < end) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("condition timed out", condition())
    }

    private fun assertRejected(value: String) {
        assertTrue("expected rejection for $value", runCatching { DirectSipTarget.parse(value) }.isFailure)
    }

    private val ANSWER_SDP = "v=0\r\n" +
        "o=- 1 1 IN IP4 127.0.0.1\r\n" +
        "s=Cloudonix test endpoint\r\n" +
        "c=IN IP4 127.0.0.1\r\n" +
        "t=0 0\r\n" +
        "m=audio 40000 RTP/AVP 0\r\n" +
        "a=rtpmap:0 PCMU/8000\r\n" +
        "a=sendrecv\r\n"
}
