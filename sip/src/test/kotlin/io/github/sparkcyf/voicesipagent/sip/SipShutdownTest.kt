package io.github.sparkcyf.voicesipagent.sip

import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramSocket
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SipShutdownTest {
    @Test fun stoppedUserAgentCanStartAgainAndOriginateAnInvite() {
        DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { peer ->
            peer.soTimeout = 5_000
            val ua = SipUserAgent(
                SipConfig(
                    account = SipAccount("127.0.0.1", peer.localPort, "acct", "secret", domain = "127.0.0.1"),
                    localPort = 0,
                    directOutboundUri = "sip:cloudonix@127.0.0.1:${peer.localPort};transport=udp",
                ),
                localAddressProvider = { InetAddress.getLoopbackAddress() },
            )
            try {
                ua.start()
                awaitSipReady(ua)
                ua.stop(timeoutMs = 100)
                awaitStopped(ua)

                ua.start()
                awaitSipReady(ua)
                val leg = ua.dial("sip:cloudonix@127.0.0.1:${peer.localPort}",
                    io.github.sparkcyf.voicesipagent.voice.Party("+15551234567"))
                val packet = DatagramPacket(ByteArray(8192), 8192)
                peer.receive(packet)
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                assertTrue(text.startsWith("INVITE sip:cloudonix@127.0.0.1:${peer.localPort}"))
                leg.hangup()
            } finally {
                ua.stop(timeoutMs = 100)
            }
        }
    }

    @Test fun unregisterTimeoutStillClosesSocketAndCancelsLongTransactionTimers() {
        DatagramSocket(0).use { peer ->
            val log = object : SipLog {
                override fun info(msg: String) {}
                override fun warn(msg: String, t: Throwable?) {}
            }
            val ua = SipUserAgent(SipConfig(SipAccount("127.0.0.1", peer.localPort, "test", "test"), localPort = 0), log)
            val ready = CountDownLatch(1)
            val thread = AtomicReference<Thread>()
            ua.addStatusListener { _, status ->
                if (status.detail == "SIP_REGISTERING") { thread.set(Thread.currentThread()); ready.countDown() }
            }
            try {
                ua.start()
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                val port = ua.transport.localPort
                val lateTask = AtomicInteger()
                ua.schedule(60_000) { lateTask.incrementAndGet() }
                // The local peer deliberately never answers either REGISTER.
                ua.stop(timeoutMs = 50)
                thread.get().join(2000)
                assertFalse(thread.get().isAlive)
                assertFalse(ua.status.ready)
                assertEquals("stopped", ua.status.detail)
                assertEquals(0, lateTask.get())
                // stop() has a bounded wait and schedules socket cleanup on the SIP
                // executor. Poll for release instead of racing that queued cleanup task.
                var rebound = false
                repeat(80) {
                    if (!rebound) {
                        try {
                            DatagramSocket(port).use { assertEquals(port, it.localPort) }
                            rebound = true
                        } catch (_: java.net.BindException) {
                            Thread.sleep(25)
                        }
                    }
                }
                assertTrue("SIP UDP socket was not released after stop", rebound)
            } finally {
                if (thread.get()?.isAlive == true) ua.stop(timeoutMs = 50)
            }
        }
    }

    private fun awaitSipReady(ua: SipUserAgent) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && !ua.status.detail.startsWith("DNS_RESOLVED")) {
            Thread.sleep(10)
        }
        assertTrue("SIP endpoint did not become ready: ${ua.status.detail}",
            ua.status.detail.startsWith("DNS_RESOLVED"))
    }

    private fun awaitStopped(ua: SipUserAgent) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && ua.status.detail != "stopped") {
            Thread.sleep(10)
        }
        assertEquals("stopped", ua.status.detail)
    }
}
