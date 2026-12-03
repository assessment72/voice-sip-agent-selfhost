package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertTrue
import org.junit.Test

class CallReanalysisTest {
    @Test fun `does not make a network request without an API key`() {
        val error = runCatching { GeminiCallReanalyzer().analyze("", "العميل: مرحباً") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("مفتاح Gemini"))
    }

    @Test fun `refuses to analyze an empty historical transcript`() {
        val error = runCatching { GeminiCallReanalyzer().analyze("configured", "  ") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("نص أو تسجيل"))
    }
}
