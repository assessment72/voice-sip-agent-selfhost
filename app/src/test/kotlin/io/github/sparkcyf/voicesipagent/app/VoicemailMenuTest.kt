package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicemailMenuTest {
    private val ali = VoicemailEmployee('1', "علي", "1001")
    private val sara = VoicemailEmployee('2', "سارة", "sara@pbx.example.com")

    @Test fun encodeDecodeRoundTrips() {
        assertEquals(listOf(ali, sara), VoicemailMenu.decode(VoicemailMenu.encode(listOf(ali, sara))))
    }

    @Test fun duplicateKeysBlankTargetsAndBadKeysAreDropped() {
        val out = VoicemailMenu.normalize(listOf(ali, VoicemailEmployee('1', "آخر", "1002"),
            VoicemailEmployee('3', "بلا رقم", "  "), VoicemailEmployee('x', "حرف", "1003"), sara))
        assertEquals(listOf(ali, sara), out)
    }

    @Test fun targetIsSanitisedAgainstInjection() {
        val out = VoicemailMenu.normalize(listOf(VoicemailEmployee('1', "علي", "10 01;<script>")))
        assertEquals("1001script", out.single().sipTarget)
    }

    @Test fun controlCharactersCannotBreakTheStorageFormat() {
        val tricky = VoicemailEmployee('1', "a\u001Fb\u001Ec", "1001")
        val back = VoicemailMenu.decode(VoicemailMenu.encode(listOf(tricky)))
        assertEquals(1, back.size)
        assertEquals("abc", back[0].name)
    }

    @Test fun atMostNineEmployees() {
        val many = "0123456789".map { VoicemailEmployee(it, "n$it", "10$it") }
        assertEquals(VoicemailMenu.MAX_EMPLOYEES, VoicemailMenu.normalize(many).size)
    }

    @Test fun decodeOfGarbageIsEmpty() {
        assertTrue(VoicemailMenu.decode(null).isEmpty())
        assertTrue(VoicemailMenu.decode("garbage").isEmpty())
    }

    @Test fun findReturnsTheMatchingEmployee() {
        assertEquals(sara, VoicemailMenu.find(listOf(ali, sara), '2'))
        assertNull(VoicemailMenu.find(listOf(ali, sara), '9'))
    }

    @Test fun spokenGreetingAppendsMenuOnlyWhenEnabled() {
        assertEquals("مرحبا", VoicemailMenu.spokenGreeting("مرحبا", false, listOf(ali)))
        assertEquals("مرحبا", VoicemailMenu.spokenGreeting("مرحبا", true, emptyList()))
        assertEquals("مرحبا للتواصل مع علي اضغط واحد.", VoicemailMenu.spokenGreeting("مرحبا", true, listOf(ali)))
    }
}
