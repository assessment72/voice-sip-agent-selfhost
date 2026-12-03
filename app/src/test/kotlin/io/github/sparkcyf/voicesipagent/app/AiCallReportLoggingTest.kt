package io.github.sparkcyf.voicesipagent.app

import io.github.sparkcyf.voicesipagent.voice.HangupCause
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCallReportLoggingTest {
    @Test
    fun finalLogIncludesTransportCountersAndTimingsWithoutPersonalOrTranscriptData() {
        val report = AiCallReport(
            number = "+967700000000",
            name = "اسم خاص",
            role = "وظيفة خاصة",
            company = "شركة خاصة",
            startedAt = 1_000L,
            endedAt = 8_000L,
            cause = HangupCause.NETWORK_ERROR,
            inputFrames = 7,
            outputFrames = 9,
            inputText = "نص عميل سري",
            outputText = "رد سري",
            failureDetail = "WebSocket transport failed (SocketTimeoutException)",
            inputAttempts = 10,
            inputSendFailures = 3,
            callId = "sim-test-id",
            aiPortInputFrames = 12,
            websocketPcmSendAttempts = 10,
            websocketPcmQueuedFrames = 7,
            websocketPcmNotSetupFrames = 1,
            websocketPcmClosedFrames = 1,
            websocketPcmNoSocketFrames = 1,
            websocketPcmBacklogDroppedFrames = 2,
            aiPortFirstFrameMs = 2_100,
            websocketFirstAttemptMs = 2_101,
            websocketFirstQueuedMs = 2_102,
            firstInputTranscriptMs = 3_400,
            geminiServerSetupEvents = 2,
            geminiServerContentMessages = 18,
            geminiServerSpeechStateEvents = 3,
            geminiServerInputTranscriptionEvents = 1,
            geminiServerInterimTranscriptionEvents = 4,
            geminiServerModelTurnEvents = 2,
            geminiServerOutputTranscriptionEvents = 1,
            geminiServerOutputAudioChunks = 8,
            geminiServerTurnCompleteEvents = 1,
            geminiServerLastSpeechState = "SPEECH_ACTIVITY",
            geminiServerFirstSpeechStateMs = 3_000,
            geminiServerFirstInputTranscriptionMs = 3_400,
            geminiServerFirstModelTurnMs = 3_900,
            geminiVoiceActivityEvents = 2,
            geminiLastVoiceActivity = "ACTIVITY_START",
            geminiFirstVoiceActivityMs = 2_900,
            geminiUsageMetadataEvents = 3,
            geminiPromptTokens = 49,
            geminiAudioPromptTokens = 37,
            geminiResponseTokens = 12,
            geminiTotalTokens = 61,
            geminiFirstAudioPromptTokensMs = 4_100,
        )

        val lines = report.finalLogLines().joinToString("\n")

        assertTrue(lines.contains("AI_CALL_FINAL callId=sim-test-id"))
        assertTrue(lines.contains("aiPortFrames=12"))
        assertTrue(lines.contains("pcmAttempts=10"))
        assertTrue(lines.contains("pcmQueuedLocal=7"))
        assertTrue(lines.contains("notSetup=1"))
        assertTrue(lines.contains("backlog=2"))
        assertTrue(lines.contains("websocketFirstQueuedMs=2102"))
        assertTrue(lines.contains("inputTranscriptions=1"))
        assertTrue(lines.contains("voiceActivityEvents=2"))
        assertTrue(lines.contains("audioPromptTokens=37"))
        assertTrue(lines.contains("firstAudioPromptTokensMs=4100"))
        assertFalse(lines.contains("+967700000000"))
        assertFalse(lines.contains("اسم خاص"))
        assertFalse(lines.contains("نص عميل سري"))
    }
}
