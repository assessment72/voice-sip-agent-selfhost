package io.github.sparkcyf.voicesipagent.app.crm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ContactImportTest {
    @Test fun parsesQuotedCsvAndMapsKnownColumns() {
        val csv = "name,email,job_title,company\n\"Amina Noor\",amina@example.com,Designer,\"Example, Inc.\"\n"
        val result = ContactImport.parse(ByteArrayInputStream(csv.toByteArray()), "contacts.csv")
        assertTrue(result.errors.isEmpty())
        assertEquals(1, result.contacts.size)
        assertEquals("Amina Noor", result.contacts.single().name)
        assertEquals("Example, Inc.", result.contacts.single().company)
    }

    @Test fun skipsInvalidEmailsAndDeduplicatesImportedRows() {
        val csv = "Name;Email\nA;test@example.com\nB;TEST@example.com\nC;bad\n"
        val result = ContactImport.parse(ByteArrayInputStream(csv.toByteArray()), "contacts.csv")
        assertEquals(1, result.contacts.size)
        assertEquals(1, result.skippedRows.size)
    }

    @Test fun templateReplacementEscapesHtmlAndFillsContactFields() {
        val contact = ContactEntity(name = "<Sam>", email = "sam@example.com", emailNormalized = "sam@example.com", jobTitle = "Lead", company = "A & B")
        assertEquals("Hello &lt;Sam&gt; from A &amp; B — Lead", renderContactTemplate("Hello {{name}} from {{company}} — {{job_title}}", contact))
    }

    @Test fun generatedPlainTextIsEscapedBeforeHtmlStorage() {
        assertEquals("Hello &lt;Sam&gt;<br>A &amp; B", plainTextToSafeHtml("Hello <Sam>\nA & B"))
    }
}
