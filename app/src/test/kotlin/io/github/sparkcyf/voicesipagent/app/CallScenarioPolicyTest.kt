package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallScenarioPolicyTest {
    private val all = ConversationDirection.values().flatMap { d -> listOf(true, false).map { d to it } }

    @Test fun everyScenarioHasADistinctLabelAndPromptSection() {
        val labels = all.map { (d, k) -> CallScenarioPolicy.label(d, k) }
        assertEquals(4, labels.toSet().size)
        val sections = all.map { (d, k) -> CallScenarioPolicy.promptSection(d, k) }
        assertEquals(4, sections.toSet().size)
        all.forEach { (d, k) -> assertTrue(CallScenarioPolicy.promptSection(d, k).contains(CallScenarioPolicy.label(d, k))) }
    }

    @Test fun incomingCallsNeverApologiseForDisturbingTheCaller() {
        listOf(true, false).forEach { known ->
            val opening = CallScenarioPolicy.openingTurn(ConversationDirection.INCOMING, known, " ZZZ-KNOWN-NAME")
            assertTrue(opening.contains("هو من اتصل بنا"))
            assertTrue(opening.contains("لا تعتذر عن الإزعاج"))
        }
    }

    @Test fun unknownIncomingCallerIsNeverAssumedToBeAKnownCustomer() {
        val opening = CallScenarioPolicy.openingTurn(ConversationDirection.INCOMING, false, " ZZZ-KNOWN-NAME")
        assertFalse(opening.contains("ZZZ-KNOWN-NAME"))
        assertTrue(CallScenarioPolicy.promptSection(ConversationDirection.INCOMING, false).contains("لا تخترع"))
    }

    @Test fun outgoingOpeningKeepsPermissionAndAIDisclosure() {
        val opening = CallScenarioPolicy.openingTurn(ConversationDirection.OUTGOING, true, " X")
        assertTrue(opening.contains("مساعد مبيعات آلي"))
        assertTrue(opening.contains("هل الوقت مناسب لدقيقة؟"))
        assertNotEquals(opening, CallScenarioPolicy.openingTurn(ConversationDirection.INCOMING, true, " X"))
    }

    @Test fun openingInstructionIsShortAndRequiresOnlyOneQuestion() {
        val opening = CallScenarioPolicy.openingTurn(ConversationDirection.OUTGOING, true, " X")
        assertTrue(opening.length < 300)
        assertTrue(opening.contains("سؤالاً واحداً فقط"))
        assertTrue(opening.contains("توقف تماماً واستمع"))
    }
}
