package io.github.sparkcyf.voicesipagent.gateway

import io.github.sparkcyf.voicesipagent.voice.HangupCause
import io.github.sparkcyf.voicesipagent.voice.LegState
import io.github.sparkcyf.voicesipagent.voice.Party
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun hangupBeforeAnswerLeavesNoMessage() {
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        VoicemailEndpoint({ ShortArray(0) }, { saved.add(it) }, answerDelayMs = 60_000).use { vm ->
            val leg = vm.dial("x", Party(null))
            leg.hangup()
            assertNull(leg.media)
            assertEquals(0, saved.size)
        }
    }

    @Test fun configuredDigitRequestsHandoffAndOtherDigitsAreIgnored() {
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        val selected = CopyOnWriteArrayList<Char>()
        VoicemailEndpoint(
            greeting = { ShortArray(1600) },
            onMessage = { saved.add(it) },
            answerDelayMs = 1,
            menuDigit = { '5' },
            onMenuSelection = { selected.add(it); true },
        ).use { vm ->
            val leg = connected(vm)
            leg.media!!.readFrame()
            leg.sendDtmf('2')
            assertEquals(emptyList<Char>(), selected.toList())
            leg.sendDtmf('5')
            leg.sendDtmf('5')
            assertEquals(listOf('5'), selected.toList())
            leg.hangup(HangupCause.CANCELLED)
            assertEquals("successful handoff must not be saved as voicemail", 0, saved.size)
        }
    }

    @Test fun rejectedMenuSelectionFallsBackToRecording() {
        val saved = CopyOnWriteArrayList<VoicemailMessage>()
        VoicemailEndpoint(
            greeting = { ShortArray(1600) },
            onMessage = { saved.add(it) },
            answerDelayMs = 1,
            menuDigit = { '1' },
            onMenuSelection = { false },
        ).use { vm ->
            val leg = connected(vm)
            val port = leg.media!!
            leg.sendDtmf('1')
            val voice = ShortArray(160) { 1000 }
            repeat(100) { port.readFrame(); port.writeFrame(voice) }
            leg.hangup()
            assertEquals(1, saved.size)
            assertTrue(saved.single().message.isNotEmpty())
        }
    }

    @Test fun inBandDtmfFromCallerAudioSelectsTheMenuOption() {
        val selected = CopyOnWriteArrayList<Char>()
        VoicemailEndpoint(
            greeting = { ShortArray(1600) },
            onMessage = {},
            answerDelayMs = 1,
            menuDigit = { '5' },
            onMenuSelection = { selected.add(it); true },
        ).use { vm ->
            val leg = connected(vm)
            val tone = ShortArray(160) { index ->
                val low = kotlin.math.sin(2.0 * Math.PI * 770.0 * index / 8_000.0) * 2_500.0
                val high = kotlin.math.sin(2.0 * Math.PI * 1_336.0 * index / 8_000.0) * 2_500.0
                (low + high).toInt().toShort()
            }
            leg.media!!.writeFrame(tone)
            leg.media!!.writeFrame(tone)
            assertEquals(listOf('5'), selected.toList())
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
