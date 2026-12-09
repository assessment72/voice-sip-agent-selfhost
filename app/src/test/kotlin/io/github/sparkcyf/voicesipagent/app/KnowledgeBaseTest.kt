package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBaseTest {
    private val doc = """
        أسعار الديزل
        سعر الديزل للمصانع يتحدد حسب الكمية والمنطقة.
        ---
        مواعيد التوصيل
        التوصيل خلال 48 ساعة من اعتماد الطلب.
        ---
        عنوان بلا محتوى
    """.trimIndent()

    @Test fun parseSkipsArticlesWithoutContent() {
        assertEquals(listOf("أسعار الديزل", "مواعيد التوصيل"), KnowledgeBase.parse(doc).map { it.title })
    }

    @Test fun searchMatchesArabicVariantsAndDefiniteArticle() {
        val hit = KnowledgeBase.search(KnowledgeBase.parse(doc), "كم الاسعار؟")
        assertEquals("أسعار الديزل", hit.first().title)
    }

    @Test fun titleHitsOutrankBodyHits() {
        val hit = KnowledgeBase.search(KnowledgeBase.parse(doc), "التوصيل الديزل")
        assertEquals("مواعيد التوصيل", hit.first().title)
    }

    @Test fun unknownQuestionTellsModelNotToGuess() {
        val result = KnowledgeBase.toolResult(KnowledgeBase.parse(doc), "ضمان الجودة")
        assertFalse(result.getBoolean("found"))
        assertTrue(result.getString("note").contains("لا تخمّن"))
    }
}
