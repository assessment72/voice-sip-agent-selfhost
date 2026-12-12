package io.github.sparkcyf.voicesipagent.app.crm

/** Provider credentials must be supplied by an authenticated setup flow and never stored in Room. */
enum class EmailProviderKind { GMAIL_API, SMTP }

data class OutgoingEmail(
    val recipient: String,
    val recipientName: String,
    val subject: String,
    val htmlBody: String,
    val plainTextBody: String? = null,
)

data class DeliveryReceipt(val providerMessageId: String?)

interface EmailDeliveryProvider {
    val kind: EmailProviderKind
    suspend fun send(message: OutgoingEmail): DeliveryReceipt
}

/** Safe token replacement for manual templates and AI-generated draft bodies. */
fun renderContactTemplate(template: String, contact: ContactEntity): String {
    val values = mapOf(
        "name" to contact.name,
        "email" to contact.email,
        "job_title" to contact.jobTitle,
        "company" to contact.company,
    )
    return Regex("\\{\\{\\s*([a-z_]+)\\s*}}", RegexOption.IGNORE_CASE).replace(template) { match ->
        values[match.groupValues[1].lowercase()].orEmpty()
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
    }
}

/** Implementations plug in OAuth-backed Gmail API or a server-side/securely configured SMTP client. */
interface EmailProviderFactory {
    fun create(kind: EmailProviderKind): EmailDeliveryProvider
}
