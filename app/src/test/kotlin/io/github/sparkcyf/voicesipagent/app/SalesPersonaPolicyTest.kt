package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesPersonaPolicyTest {
    private val text = SalesPersonaPolicy.promptSection()

    @Test fun coversDiscoveryObjectionsAndNextStep() {
        listOf("اكتشاف الاحتياج", "التعامل مع الاعتراضات", "الخطوة التالية", "سؤال واحد في كل دور").forEach { assertTrue(it, text.contains(it)) }
    }

    @Test fun forbidsPressureAndInventedFacts() {
        assertTrue(text.contains("لا تخترع رقماً أو خصماً"))
        assertTrue(text.contains("لا تستخدم الندرة"))
        assertTrue(text.contains("احترم قراره فوراً"))
    }

    @Test fun adaptsToCustomerLanguageWithoutForcingDialect() {
        assertTrue(text.contains("طابق لغة العميل ولهجته"))
        assertTrue(text.contains("دون فرض لهجة مسبقة"))
    }

    @Test fun framesTheAssistantAsAConsultativeFuelAdvisorWithNaturalPhoneVoice() {
        assertTrue(text.contains("مستشار توريد وقود للشركات"))
        assertTrue(text.contains("صوتاً عربياً رجولياً طبيعياً"))
        assertTrue(text.contains("لا تدّع أنك إنسان"))
    }

    @Test fun doesNotEncouragePressureTactics() {
        assertFalse(text.contains("أقنعه"))
        assertFalse(text.contains("اضغط عليه"))
    }
}
