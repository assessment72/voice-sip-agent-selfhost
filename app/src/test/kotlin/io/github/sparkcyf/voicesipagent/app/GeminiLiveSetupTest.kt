package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveSetupTest {
    private val setup = GeminiLiveClient.buildSetup("gemini-test-model", "be brief").getJSONObject("setup")
    private val vad = setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")

    @Test fun narrowbandCallerSpeechStartIsDetectedWithHighSensitivity() {
        assertEquals("START_SENSITIVITY_HIGH", vad.getString("startOfSpeechSensitivity"))
        assertEquals("END_SENSITIVITY_HIGH", vad.getString("endOfSpeechSensitivity"))
        assertEquals(500, vad.getInt("silenceDurationMs"))
        assertEquals(200, vad.getInt("prefixPaddingMs"))
        assertFalse(vad.getBoolean("disabled"))
    }

    @Test fun setupKeepsModelTranscriptionAndInstructions() {
        assertEquals("models/gemini-test-model", setup.getString("model"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertEquals("be brief", setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test fun transportToleratesShortStallsButStillPings() {
        assertTrue(GeminiLiveClient.WRITE_TIMEOUT_SECONDS >= 30L)
        assertTrue(GeminiLiveClient.PING_INTERVAL_SECONDS in 5L..30L)
    }

    @Test fun setupDoesNotCapOutputTokensBecauseThatSilencesNativeAudioTurns() {
        val generation = setup.getJSONObject("generationConfig")
        assertFalse(generation.has("maxOutputTokens"))
        assertEquals("AUDIO", generation.getJSONArray("responseModalities").getString(0))
    }

    @Test fun setupSelectsCharonWithoutChangingGeminiLiveOrSystemInstructions() {
        val configured = GeminiLiveClient.buildSetup("gemini-test-model", "sales persona")
            .getJSONObject("setup")
        val generation = configured.getJSONObject("generationConfig")
        assertEquals("models/gemini-test-model", configured.getString("model"))
        assertEquals("AUDIO", generation.getJSONArray("responseModalities").getString(0))
        assertEquals("Charon", generation.getJSONObject("speechConfig")
            .getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertEquals("sales persona", configured.getJSONObject("systemInstruction")
            .getJSONArray("parts").getJSONObject(0).getString("text"))
    }
}
