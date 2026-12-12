package io.github.sparkcyf.voicesipagent.app.crm

import kotlinx.coroutines.flow.Flow

data class NewEmailMessage(
    val campaignId: Long,
    val contactId: Long,
    val stage: String,
    val provider: String,
    val recipientEmail: String,
    val subject: String,
    val bodyHtml: String,
    val scheduledAt: Long? = null,
)

sealed interface QueueMessageResult {
    data class Inserted(val message: EmailMessageEntity) : QueueMessageResult
    data class Duplicate(val existing: EmailMessageEntity?) : QueueMessageResult
    data class Invalid(val reason: String) : QueueMessageResult
}

/** Application-facing operations; no provider/network logic belongs in the database layer. */
class EmailMessageRepository(private val dao: CrmDao) {
    fun observeContactHistory(contactId: Long): Flow<List<EmailMessageEntity>> = dao.observeContactMessages(contactId)
    fun observeCampaignHistory(campaignId: Long): Flow<List<EmailMessageEntity>> = dao.observeCampaignMessages(campaignId)
    fun observeCampaignCounts(campaignId: Long): Flow<List<MessageStatusCount>> = dao.observeCampaignMessageCounts(campaignId)
    fun observeMessages(status: MessageStatus? = null, campaignId: Long? = null, limit: Int = 100, offset: Int = 0) =
        dao.observeMessages(status?.name, campaignId, limit.coerceIn(1, 500), offset.coerceAtLeast(0))

    /** The unique Room index is the final concurrency-safe duplicate guard. */
    suspend fun queue(message: NewEmailMessage): QueueMessageResult {
        if (message.campaignId <= 0 || message.contactId <= 0) return QueueMessageResult.Invalid("Campaign and contact IDs must be positive")
        if (message.stage !in ALLOWED_STAGES) return QueueMessageResult.Invalid("Stage must be FIRST or REMINDER")
        if (!isValidEmail(message.recipientEmail)) return QueueMessageResult.Invalid("Recipient email is invalid")
        if (message.subject.isBlank() || message.bodyHtml.isBlank()) return QueueMessageResult.Invalid("Subject and message body are required")
        val entity = EmailMessageEntity(
            campaignId = message.campaignId,
            contactId = message.contactId,
            stage = message.stage,
            provider = message.provider,
            recipientEmail = message.recipientEmail.trim(),
            subject = message.subject,
            bodyHtml = message.bodyHtml,
            scheduledAt = message.scheduledAt,
        )
        val id = dao.insertMessageIfAbsent(entity)
        if (id == -1L) return QueueMessageResult.Duplicate(dao.findMessage(message.campaignId, message.contactId, message.stage))
        val saved = dao.getMessage(id) ?: entity.copy(id = id)
        return QueueMessageResult.Inserted(saved)
    }

    /** Atomically claims only QUEUED messages, preventing two workers from sending the same row. */
    suspend fun claimForSending(id: Long, now: Long = System.currentTimeMillis()): EmailMessageEntity? {
        if (dao.markMessageSending(id, now) != 1) return null
        return dao.getMessage(id)
    }

    suspend fun markSent(id: Long, sentAt: Long = System.currentTimeMillis(), providerMessageId: String?): Boolean =
        dao.markMessageSent(id, sentAt, providerMessageId) == 1

    suspend fun markFailed(id: Long, reason: String, now: Long = System.currentTimeMillis()): Boolean =
        dao.updateMessageStatus(id, MessageStatus.FAILED.name, reason, now) == 1

    suspend fun scheduleRetry(id: Long, scheduledAt: Long?, now: Long = System.currentTimeMillis()): Boolean =
        dao.retryMessage(id, scheduledAt, now) == 1

    suspend fun recordDelivered(providerMessageId: String, at: Long = System.currentTimeMillis()): Boolean =
        dao.markMessageDelivered(providerMessageId, at) > 0

    suspend fun recordOpened(providerMessageId: String, at: Long = System.currentTimeMillis()): Boolean =
        dao.markMessageOpened(providerMessageId, at) > 0

    suspend fun recordClicked(providerMessageId: String, at: Long = System.currentTimeMillis()): Boolean =
        dao.markMessageClicked(providerMessageId, at) > 0

    suspend fun recordBounced(providerMessageId: String, reason: String?, at: Long = System.currentTimeMillis()): Boolean =
        dao.markMessageBounced(providerMessageId, at, reason) > 0

    suspend fun recordReply(messageId: Long, at: Long = System.currentTimeMillis()): Boolean =
        dao.markMessageReplied(messageId, at) == 1

    companion object {
        private val ALLOWED_STAGES = setOf("FIRST", "REMINDER")
    }
}
