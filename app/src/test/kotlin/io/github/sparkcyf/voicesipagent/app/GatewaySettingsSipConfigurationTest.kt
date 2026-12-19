package io.github.sparkcyf.voicesipagent.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewaySettingsSipConfigurationTest {
    @Test fun externalRegistrarRequiresHostUserAndNonBlankPassword() {
        val external = GatewaySettings(serverMode = false)
        assertFalse(external.sipConfigured)
        assertFalse(external.copy(server = "pbx.example", username = "agent", password = "  ").sipConfigured)
        assertFalse(external.copy(server = "pbx.example", username = "", password = "secret").sipConfigured)
        assertFalse(external.copy(server = "pbx.example", username = "agent", password = "secret", port = 0).sipConfigured)
        assertTrue(external.copy(server = "pbx.example", username = "agent", password = "secret").sipConfigured)
    }

    @Test fun directOutboundRequiresValidSipUriAndDoesNotDependOnRegistrarMode() {
        val direct = GatewaySettings(
            serverMode = false,
            directOutboundSipEnabled = true,
            directOutboundSipUri = "sip:test-user@cloud.example:5060",
        )
        assertTrue(direct.sipConfigured)
        assertFalse(direct.copy(directOutboundSipUri = "").sipConfigured)
        assertFalse(direct.copy(directOutboundSipUri = "sips:test-user@cloud.example").sipConfigured)
        assertFalse(direct.copy(directOutboundSipUri = "sip:test-user@cloud.example:5060", password = "secret").sipConfigured)
        assertTrue(direct.copy(username = "auth-user", password = "secret").sipConfigured)
        // Direct trunk mode is an independent mode; the old serverMode preference is preserved,
        // but it cannot turn the Cloudonix destination into a registrar.
        assertTrue(direct.copy(serverMode = true).sipConfigured)
    }

    @Test fun builtInRegistrarMustAtLeastHaveAValidLocalPort() {
        assertTrue(GatewaySettings(serverMode = true).sipConfigured)
        assertFalse(GatewaySettings(serverMode = true, localSipPort = 65_536).sipConfigured)
    }

    @Test fun diagnosticsReportDirectUriPresenceWithoutLoggingItsAddress() {
        val settings = GatewaySettings(
            directOutboundSipEnabled = true,
            directOutboundSipUri = "sip:private-user@trunk-secret.example:5060",
        )

        val diagnostic = settings.toString()
        assertTrue(diagnostic.contains("directOutboundSipEnabled=true"))
        assertTrue(diagnostic.contains("directOutboundSipUriConfigured=true"))
        assertFalse(diagnostic.contains("private-user"))
        assertFalse(diagnostic.contains("trunk-secret.example"))
    }
}
