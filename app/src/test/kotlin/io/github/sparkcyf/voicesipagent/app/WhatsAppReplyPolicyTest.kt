package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppReplyPolicyTest {
    @Test fun authFailuresAreNotRetried() {
        assertTrue(WhatsAppReplyPolicy.isAuthStatus(401))
        assertFalse(WhatsAppReplyPolicy.isRetryableStatus(401))
        assertTrue(WhatsAppReplyPolicy.isRetryableStatus(503))
    }

    @Test fun connectionTestRequiresAcceptedKey() {
        assertTrue(WhatsAppReplyPolicy.testPassed(400))
        assertTrue(WhatsAppReplyPolicy.testPassed(200))
        assertFalse(WhatsAppReplyPolicy.testPassed(401))
        assertFalse(WhatsAppReplyPolicy.testPassed(404))
    }

    @Test fun localTextIsFallbackOnlyWhenServerReplies() {
        assertTrue(WhatsAppReplyPolicy.serverReplies(true, true))
        assertFalse(WhatsAppReplyPolicy.serverReplies(true, false))
        assertFalse(WhatsAppReplyPolicy.serverReplies(false, true))
    }

    @Test fun onlySelectedAppsAreAnswered() {
        assertTrue(WhatsAppReplyPolicy.isAllowedApp("com.whatsapp", personal = true, business = false))
        assertFalse(WhatsAppReplyPolicy.isAllowedApp("com.whatsapp.w4b", personal = true, business = false))
        assertTrue(WhatsAppReplyPolicy.isAllowedApp("com.whatsapp.w4b", personal = false, business = true))
        assertFalse(WhatsAppReplyPolicy.isAllowedApp("org.telegram.messenger", personal = true, business = true))
    }

    @Test fun oldRepliesAreNotSent() {
        assertTrue(WhatsAppReplyPolicy.isFresh(1_000, 2_000))
        assertFalse(WhatsAppReplyPolicy.isFresh(0, WhatsAppReplyPolicy.MAX_REPLY_AGE_MS + 1))
    }
}
