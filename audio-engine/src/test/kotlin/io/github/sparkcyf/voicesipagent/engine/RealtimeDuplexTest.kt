package io.github.sparkcyf.voicesipagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RealtimeDuplexTest {
    private val clock = ManualClock()
    private val transport = FakeModelTransport()
    private fun engine(frames: Int = 1_500) =
        RealtimeAudioEngine(transport, clock, RealtimeAudioConfig(maxPlayoutFrames = frames)).also { it.start() }

    private fun talk(e: RealtimeAudioEngine, frames: Int) = Sim.run(clock, frames) { e.processInput(Sim.tone(5_000)) }
    private fun quiet(e: RealtimeAudioEngine, frames: Int) = Sim.run(clock, frames) { e.processInput(Sim.silence()) }

    private fun drain(e: RealtimeAudioEngine): Int {
        var n = 0
        while (e.pullOutput() != null) { n++; check(n < 5_000) }
        return n
    }

    @Test fun `a reply delivered as one fast burst is played in full`() {
        val e = engine()
        transport.events!!.onAudio(Sim.pcm24k(10_000))
        transport.events!!.onTurnComplete()
        val played = drain(e)
        assertEquals(0L, e.stats().droppedFrames)
        assertTrue("played=$played", played in 498..501)
    }

    @Test fun `barge-in empties a long backlog at once`() {
        val e = engine()
        transport.events!!.onAudio(Sim.pcm24k(10_000))
        talk(e, 2)
        assertEquals(0, e.pendingPlayoutFrames())
        assertNull(e.pullOutput())
        assertEquals(20L, e.latency().bargeInStopMs.last)
    }

    @Test fun `barge-in between chunks of a streaming turn blocks the late chunk`() {
        val e = engine()
        transport.events!!.onAudio(Sim.pcm24k(60))
        drain(e)
        talk(e, 2)
        transport.events!!.onAudio(Sim.pcm24k(100))
        assertNull(e.pullOutput())
        assertEquals(1L, e.stats().localInterruptions)
    }

    @Test fun `unconfirmed barge-in releases the gate after caller silence`() {
        val e = engine()
        transport.events!!.onAudio(Sim.pcm24k(200))
        talk(e, 2)
        quiet(e, 50)
        transport.events!!.onAudio(Sim.pcm24k(200))
        assertNotNull(e.pullOutput())
    }

    @Test fun `barge-in on a finished turn does not mute the next reply`() {
        val e = engine()
        transport.events!!.onAudio(Sim.pcm24k(2_000))
        transport.events!!.onTurnComplete()
        talk(e, 2)
        assertNull(e.pullOutput())
        transport.events!!.onAudio(Sim.pcm24k(200))
        assertNotNull(e.pullOutput())
    }

    @Test fun `playback and model audio keep flowing while an uplink send is stalled`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stalled = object : ModelTransport by transport {
            override fun sendAudio(pcm: ByteArray): Boolean {
                entered.countDown(); release.await(5, TimeUnit.SECONDS); return true
            }
        }
        val e = RealtimeAudioEngine(stalled, clock).also { it.start() }
        val uplink = thread { e.processInput(Sim.silence()) }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val played = CountDownLatch(1)
        thread { e.onAudio(Sim.pcm24k(100)); if (e.pullOutput() != null) played.countDown() }
        val ok = played.await(2, TimeUnit.SECONDS)
        release.countDown(); uplink.join()
        assertTrue(ok)
    }

    @Test fun `monitor measures response, first play, gaps and confirmation`() {
        val e = engine()
        talk(e, 3)
        clock.advance(280) // 300 ms after the last speech frame started
        transport.events!!.onAudio(Sim.pcm24k(100))
        clock.advance(40)
        e.pullOutput()
        transport.events!!.onAudio(Sim.pcm24k(100))
        quiet(e, 1)
        talk(e, 2)
        clock.advance(80)
        transport.events!!.onInterrupted()
        val l = e.latency()
        assertEquals(300L, l.responseMs.last)
        assertEquals(40L, l.firstPlayMs.last)
        assertEquals(40L, l.downlinkGapMs.last)
        assertEquals(100L, l.bargeInConfirmMs.last)
        assertTrue(l.summary().contains("responseMs=300/300/300(n=1)"))
    }

    private fun buffered() = RealtimeAudioEngine(
        transport, clock, RealtimeAudioConfig(maxPlayoutFrames = 1_500, prebufferFrames = 10),
    ).also { it.start() }

    @Test fun `slow delivery is gathered before it is played`() {
        val e = buffered()
        // The field log's pattern: 40 ms of audio roughly every 100 ms.
        val pattern = StringBuilder()
        Sim.run(clock, 60) { tick ->
            if (tick % 5 == 0) transport.events!!.onAudio(Sim.pcm24k(40))
            pattern.append(if (e.pullOutput() != null) '1' else '0')
        }
        assertTrue(pattern.toString(), pattern.startsWith("0".repeat(20)))
        val bursts = Regex("1+").findAll(pattern).map { it.value.length }.toList()
        assertTrue(pattern.toString(), bursts.dropLast(1).all { it >= 5 })
    }

    @Test fun `a short complete reply is not held back by the prebuffer`() {
        val e = buffered()
        transport.events!!.onAudio(Sim.pcm24k(60))
        transport.events!!.onTurnComplete()
        assertNotNull(e.pullOutput())
    }

    @Test fun `an unfinished short chunk plays after the maximum wait`() {
        val e = buffered()
        transport.events!!.onAudio(Sim.pcm24k(80))
        assertNull(e.pullOutput())
        clock.advance(400)
        assertNotNull(e.pullOutput())
    }

    @Test fun `large capacity buffer sounds identical to a small one`() {
        for (rate in listOf(0.8, 1.0, 1.25)) {
            val small = PlayoutBuffer(Sim.FRAME, 40)
            val large = PlayoutBuffer(Sim.FRAME, 1_500)
            repeat(40) { val f = Sim.tone(3_000 + it * 100, it * Sim.FRAME); small.offer(f); large.offer(f) }
            small.finish(); large.finish()
            while (true) {
                val a = small.read(rate); val b = large.read(rate)
                if (a == null) { assertNull(b); break }
                org.junit.Assert.assertArrayEquals(a, b)
            }
        }
    }
}
