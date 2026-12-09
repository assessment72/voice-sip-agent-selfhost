package io.github.sparkcyf.voicesipagent.gateway

import io.github.sparkcyf.voicesipagent.voice.HangupCause
import io.github.sparkcyf.voicesipagent.voice.LegState
import io.github.sparkcyf.voicesipagent.voice.Party
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class VoicemailEndpointTest {
    private fun connected(endpoint: VoicemailEndpoint) = endpoint.dial("x", Party("+967700000000")).also { leg ->
        val until = System.currentTimeMillis() + 2_000
        while (leg.media == null && System.currentTimeMillis() < until) Thread.sleep(5)
        assertNotNull(leg.media)
    }

    @Test fun recordsOnlyAfterThePromptAndStopsAtTheLimit() {
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        VoicemailEndpoint({ ShortArray(1600) }, { saved.add(it) }, answerDelayMs = 1, maxRecordMs = 100).use { vm ->
            val leg = connected(vm)
            val port = leg.media!!
            val voice = ShortArray(160) { 1000 }
            var guard = 0
            while (leg.state != LegState.ENDED && guard++ < 1_000) {
                port.readFrame()
                port.writeFrame(voice)
            }
            assertEquals(LegState.ENDED, leg.state)
            assertEquals(1, saved.size)
            assertEquals(800, saved[0].message.size)
            assertEquals("+967700000000", saved[0].number)
        }
    }

    private fun dtmfFrame(low: Int, high: Int, start: Int) = ShortArray(160) {
        val t = (start + it) / 8000.0
        (3000 * (Math.sin(2 * Math.PI * low * t) + Math.sin(2 * Math.PI * high * t))).toInt().toShort()
    }

    @Test fun callerKeyPressIsReportedEvenWhileTheGreetingStillPlays() {
        val digits = CopyOnWriteArrayList<Char>()
        VoicemailEndpoint({ ShortArray(80_000) }, { }, answerDelayMs = 1, onDigit = { digits.add(it) }).use { vm ->
            val leg = connected(vm)
            val port = leg.media!!
            repeat(20) { port.readFrame(); port.writeFrame(dtmfFrame(697, 1209, it * 160)) } // key "1", greeting far from done
            repeat(10) { port.readFrame(); port.writeFrame(ShortArray(160)) }
            assertEquals(listOf('1'), digits.toList())
            leg.hangup()
        }
    }

    @Test fun aThrowingDigitHandlerCannotBreakTheCall() {
        VoicemailEndpoint({ ShortArray(80_000) }, { }, answerDelayMs = 1, onDigit = { error("boom") }).use { vm ->
            val leg = connected(vm)
            val port = leg.media!!
            repeat(20) { port.readFrame(); port.writeFrame(dtmfFrame(770, 1336, it * 160)) }
            assertEquals(LegState.CONNECTED, leg.state)
            leg.hangup()
        }
    }

    @Test fun hangupBeforeAnswerLeavesNoMessage() {
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        VoicemailEndpoint({ ShortArray(0) }, { saved.add(it) }, answerDelayMs = 60_000).use { vm ->
            val leg = vm.dial("x", Party(null))
            leg.hangup()
            assertNull(leg.media)
            assertEquals(0, saved.size)
        }
    }

    @Test fun bridgedCellularCallIsAnsweredRecordedAndHungUp() {
        val cell = FakeEndpoint("cellular")
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        VoicemailEndpoint({ ShortArray(160) { 7 } }, { saved.add(it) }, answerDelayMs = 20).use { vm ->
            val bridge = CallBridge(cell, vm, { "voicemail" }, { null }, GatewayConfig(cellularInboundTarget = "voicemail"))
            bridge.start()
            val a = cell.incoming("+967711111111")
            val until = System.currentTimeMillis() + 2_000
            while (a.state != LegState.CONNECTED && System.currentTimeMillis() < until) Thread.sleep(5)
            assertEquals(LegState.CONNECTED, a.state)
            val port = FakePort(isClockSource = true, fill = 500)
            a.mediaUp(port)
            while (port.clock == null && System.currentTimeMillis() < until) Thread.sleep(5)
            repeat(200) { port.clock!!.onFrame() }
            a.remoteEnded(HangupCause.NORMAL)
            repeat(3) { bridge.drain() }
            assertEquals(1, saved.size)
            assertEquals(500.toShort(), saved[0].message.first())
            assertEquals(null, bridge.session)
            bridge.stop()
        }
    }

    @Test fun wavRoundTripAndResampling() {
        val pcm = ShortArray(480) { (it % 100).toShort() }
        assertEquals(pcm.toList(), WavAudio.decode(WavAudio.encode(pcm, 8000), 8000)!!.toList())
        assertEquals(160, WavAudio.decode(WavAudio.encode(pcm, 24000), 8000)!!.size)
        assertNull(WavAudio.decode(ByteArray(10), 8000))
    }
}
