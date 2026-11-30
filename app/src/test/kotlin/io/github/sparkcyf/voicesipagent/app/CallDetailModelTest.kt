package io.github.sparkcyf.voicesipagent.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallDetailModelTest {
    private fun doc(vararg pairs: Pair<String, Any>) = LocalDocument("1", JSONObject().apply { pairs.forEach { put(it.first, it.second) } })
    private fun value(d: CallDetail, label: String) = d.lines.first { it.label == label }.value

    @Test fun missingMeasurementsAreNotAvailableNotZero() {
        val d = CallDetailModel.build(doc("phone" to "+967777000001"))
        assertEquals(CallDetailModel.NA, value(d, "متوسط زمن الرد"))
        assertEquals(CallDetailModel.NA, value(d, "ذروة مستوى الصوت الوارد"))
        assertEquals(CallDetailModel.NA, value(d, "إطارات شبه صامتة"))
        assertTrue(d.findings.isEmpty())
    }

    @Test fun nearSilentInputIsFlagged() {
        val d = CallDetailModel.build(doc("inputMeasuredFrames" to 100L, "inputSilentFrames" to 95L))
        assertTrue(d.findings.any { it.contains("شبه صامت") })
        assertEquals("95 من 100", value(d, "إطارات شبه صامتة"))
    }

    @Test fun backlogSlowSetupAndSlowResponseAreFlagged() {
        val d = CallDetailModel.build(doc("uplinkBacklogDrops" to 7L, "geminiSetupMs" to 4000L, "averageTurnResponseMs" to 9000L, "inputSendFailures" to 2L))
        assertEquals(4, d.findings.size)
    }

    @Test fun healthyCallHasNoFindings() {
        val d = CallDetailModel.build(doc("inputMeasuredFrames" to 100L, "inputSilentFrames" to 10L, "averageTurnResponseMs" to 1200L, "geminiSetupMs" to 500L))
        assertTrue(d.findings.isEmpty())
    }

    @Test fun firstAudioLatencyNeedsBothTimestamps() {
        assertEquals(CallDetailModel.NA, value(CallDetailModel.build(doc("firstOutputAt" to 5000L)), "أول صوت من Gemini بعد انتهاء كلام العميل"))
        assertEquals("800 ms", value(CallDetailModel.build(doc("firstOutputAt" to 5800L, "lastSpeechEndAt" to 5000L)), "أول صوت من Gemini بعد انتهاء كلام العميل"))
    }

    @Test fun transcriptFallsBackToInputAndOutputText() {
        val d = CallDetailModel.build(doc("inputText" to "مرحبا", "outputText" to "أهلاً"))
        assertTrue(d.transcript.contains("العميل: مرحبا") && d.transcript.contains("Gemini: أهلاً"))
    }
}
