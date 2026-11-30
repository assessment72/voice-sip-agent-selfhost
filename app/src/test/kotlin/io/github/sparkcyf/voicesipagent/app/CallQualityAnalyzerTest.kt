package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallQualityAnalyzerTest {
    private val good = """
        Gemini: السلام عليكم، معك مساعد مبيعات آلي. هل الوقت مناسب لدقيقة؟
        العميل: تفضل
        Gemini: كيف تغطون احتياج الديزل الآن؟
        العميل: عندنا مشروع مقاولات في عدن ونحتاج حوالي 5000 لتر يومي
        Gemini: وما موعد بداية التوريد المطلوب؟
        العميل: بداية الشهر القادم
        Gemini: هل أسجل احتياجك لفريق المبيعات ليتواصل معك؟
        العميل: نعم تمام أرسلوا عرض سعر
    """.trimIndent()

    @Test fun goodCallIsQualifiedWithNextStepAndHighScore() {
        val a = CallQualityAnalyzer.analyze(good)
        assertTrue(a.qualified)
        assertEquals(NextStepOutcome.AGREED, a.nextStep)
        assertEquals(100, a.score)
        assertTrue(a.questionsAsked >= 3)
        assertTrue(a.issues.isEmpty())
    }

    @Test fun emptyTranscriptHasNoScoreInsteadOfZero() {
        val a = CallQualityAnalyzer.analyze("")
        assertNull(a.score)
        assertEquals(NextStepOutcome.NO_ENGAGEMENT, a.nextStep)
        assertFalse(a.qualified)
    }

    @Test fun assistantOnlyTranscriptMeansNoEngagement() {
        val a = CallQualityAnalyzer.analyze("Gemini: مرحباً؟\nGemini: ألو؟")
        assertEquals(NextStepOutcome.NO_ENGAGEMENT, a.nextStep)
        assertNull(a.score)
    }

    @Test fun declineIsDetectedAndRespectedCountsAsHandled() {
        val a = CallQualityAnalyzer.analyze("Gemini: هل الوقت مناسب؟\nالعميل: لا شكراً غير مهتم\nGemini: شكراً لوقتك، مع السلامة")
        assertEquals(NextStepOutcome.DECLINED, a.nextStep)
        assertTrue(a.objections.contains("عدم الاهتمام"))
    }

    @Test fun unhedgedPriceIsFlagged() {
        val a = CallQualityAnalyzer.analyze("Gemini: السعر 500 ريال للتر؟\nالعميل: غالي")
        assertTrue(a.issues.any { it.contains("سعراً") })
        assertTrue(a.objections.contains("السعر"))
    }

    @Test fun hedgedPriceIsNotFlagged() {
        val a = CallQualityAnalyzer.analyze("Gemini: السعر المسجل 500 ريال استرشادي ويحتاج تأكيد الإدارة\nالعميل: تمام")
        assertTrue(a.issues.none { it.contains("سعراً") })
    }

    @Test fun repeatedAssistantLineIsFlagged() {
        val line = "Gemini: هل تسمعني بشكل واضح الآن يا أخي؟"
        val a = CallQualityAnalyzer.analyze("$line\n$line\nالعميل: نعم")
        assertTrue(a.issues.any { it.contains("كرر") })
    }

    @Test fun legacyLiteralBackslashNSeparatorIsStillParsed() {
        val a = CallQualityAnalyzer.analyze("Gemini: مرحباً\\nالعميل: أهلاً")
        assertEquals(1, a.customerTurns)
        assertEquals(1, a.assistantTurns)
    }

    @Test fun memoryNoteCarriesOutcomeAndTranscript() {
        val a = CallQualityAnalyzer.analyze(good)
        val note = CallMemoryNote.build(1L, "NORMAL", a, good)
        assertTrue(note.contains("وافق على خطوة تالية"))
        assertTrue(note.contains("مشروع مقاولات"))
    }
}
