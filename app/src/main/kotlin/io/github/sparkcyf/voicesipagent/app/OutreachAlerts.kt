package io.github.sparkcyf.voicesipagent.app

/** Builds the Telegram alert for an outreach sequence that stopped and needs a human decision. */
internal object OutreachAlerts {
    private const val MAX_REASON = 200

    /** Only the customer's display name, the stage and a redacted, bounded reason: no addresses or message bodies. */
    fun needsReview(sequenceId: String, customerName: String, stage: Int, reason: String): String {
        val name = customerName.trim().ifBlank { "عميل" }.take(60)
        val cleanReason = reason.trim().replace(Regex("\\s+"), " ").ifBlank { "سبب غير محدد" }.take(MAX_REASON)
        return buildString {
            appendLine("⚠️ تسلسل متابعة يحتاج مراجعة")
            appendLine("العميل: $name")
            appendLine("المرحلة: $stage من ${CustomerOutreachTemplates.COUNT}")
            appendLine("السبب: $cleanReason")
            append("للتفاصيل: /outreach_sequences — للإيقاف: /outreach_stop $sequenceId")
        }
    }
}
