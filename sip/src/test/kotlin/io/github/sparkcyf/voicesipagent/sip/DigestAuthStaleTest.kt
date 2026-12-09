package io.github.sparkcyf.voicesipagent.sip

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DigestAuthStaleTest {
    private fun credentialsFor(password: String): DigestAuth.Credentials {
        val challenge = DigestAuth.parseChallenge(DigestAuth.challengeHeader("voicx", "abc123"))!!
        val header = DigestAuth.authorize(challenge, "REGISTER", "sip:gw", "s23", password)
        return DigestAuth.parseCredentials(header)!!
    }

    @Test fun challengeHeaderMarksStaleOnlyWhenAsked() {
        assertFalse(DigestAuth.challengeHeader("voicx", "n1").contains("stale"))
        assertTrue(DigestAuth.challengeHeader("voicx", "n2", stale = true).endsWith(", stale=true"))
    }

    @Test fun correctPasswordWithUnknownNonceIsDetectableAsStale() {
        val cred = credentialsFor("secret")
        // The registrar's normal check rejects an unknown nonce...
        assertFalse(DigestAuth.verify(cred, "REGISTER", "secret") { false })
        // ...but the stale test (nonce check bypassed) proves the client knows the password.
        assertTrue(DigestAuth.verify(cred, "REGISTER", "secret") { true })
    }

    @Test fun wrongPasswordIsNeverTreatedAsStale() {
        val cred = credentialsFor("wrong")
        assertFalse(DigestAuth.verify(cred, "REGISTER", "secret") { true })
    }
}
