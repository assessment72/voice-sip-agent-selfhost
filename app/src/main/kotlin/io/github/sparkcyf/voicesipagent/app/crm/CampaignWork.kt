package io.github.sparkcyf.voicesipagent.app.crm

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Durable, unique WorkManager jobs: one initial stage and at most one reminder stage per campaign. */
object CampaignWork {
    private fun uniqueName(campaignId: Long, stage: String) = "crm-campaign-$campaignId-$stage"

    fun scheduleCampaign(context: Context, campaignId: Long, scheduledAt: Long) {
        enqueue(context, campaignId, FIRST, scheduledAt)
    }

    fun scheduleReminder(context: Context, campaignId: Long, reminderAt: Long) {
        enqueue(context, campaignId, REMINDER, reminderAt)
    }

    private fun enqueue(context: Context, campaignId: Long, stage: String, at: Long) {
        require(campaignId > 0 && stage in setOf(FIRST, REMINDER))
        val delayMs = (at - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<CampaignDispatchWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(Data.Builder().putLong(KEY_CAMPAIGN_ID, campaignId).putString(KEY_STAGE, stage).build())
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(uniqueName(campaignId, stage))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            uniqueName(campaignId, stage), ExistingWorkPolicy.REPLACE, request,
        )
    }

    fun pause(context: Context, campaignId: Long) {
        cancelStageWork(context, campaignId)
    }

    fun cancel(context: Context, campaignId: Long) {
        cancelStageWork(context, campaignId)
    }

    private fun cancelStageWork(context: Context, campaignId: Long) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueName(campaignId, FIRST))
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueName(campaignId, REMINDER))
    }

    fun resume(context: Context, campaignId: Long, stage: String, at: Long) {
        enqueue(context, campaignId, stage, at)
    }

    /** Retry is intentionally user-triggered; delivery uncertainty is shown in the campaign UI. */
    suspend fun retryFailed(context: Context, campaignId: Long, at: Long) {
        val dao = CrmDatabase.get(context).crmDao()
        val now = System.currentTimeMillis()
        val retried = dao.retryFailedCampaignMessages(campaignId, now)
        if (retried == 0) throw IllegalStateException("لا توجد رسائل فاشلة لإعادة المحاولة.")
        dao.updateCampaignSchedule(campaignId, CampaignStatus.SCHEDULED.name, at, now)
        scheduleCampaign(context, campaignId, at)
    }

    const val KEY_CAMPAIGN_ID = "campaign_id"
    const val KEY_STAGE = "stage"
    const val FIRST = "FIRST"
    const val REMINDER = "REMINDER"
}

class CampaignDispatchWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val campaignId = inputData.getLong(CampaignWork.KEY_CAMPAIGN_ID, -1L)
        val stage = inputData.getString(CampaignWork.KEY_STAGE).orEmpty()
        if (campaignId <= 0 || stage !in setOf(CampaignWork.FIRST, CampaignWork.REMINDER)) return Result.failure()

        val dao = CrmDatabase.get(applicationContext).crmDao()
        val campaign = dao.getCampaign(campaignId) ?: return Result.failure()
        if (campaign.status in setOf(CampaignStatus.PAUSED.name, CampaignStatus.CANCELLED.name, CampaignStatus.COMPLETED.name)) {
            return Result.success()
        }
        if (campaign.status !in setOf(CampaignStatus.SCHEDULED.name, CampaignStatus.RUNNING.name)) return Result.failure()

        val now = System.currentTimeMillis()
        dao.setCampaignStatusWithError(campaignId, CampaignStatus.RUNNING.name, null, now)
        dao.failInterruptedMessages(
            campaignId, stage,
            "انقطع التنفيذ أثناء محاولة الإرسال؛ قد تكون الرسالة وصلت. تحقّق من المزود قبل إعادة المحاولة.",
            now,
        )

        val settings = SecureEmailSettings(applicationContext).load()
        providerConfigurationError(settings)?.let { reason ->
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.PAUSED.name, reason, System.currentTimeMillis())
            return Result.failure(Data.Builder().putString("reason", reason.take(300)).build())
        }

        val repository = EmailMessageRepository(dao)
        val factory = ConfiguredEmailProviderFactory(
            settings = settings,
            gmailAccessTokenProvider = if (settings.provider == EmailProviderKind.GMAIL_API) {
                { GmailAuthorization.acquireAccessToken(applicationContext) }
            } else null,
        )
        val provider = try {
            factory.create(settings.provider)
        } catch (error: Exception) {
            val reason = error.safeDispatchMessage()
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.PAUSED.name, reason, System.currentTimeMillis())
            return Result.failure(Data.Builder().putString("reason", reason.take(300)).build())
        }

        try {
            queueStage(campaign, stage, settings, dao)
        } catch (cancelled: CancellationException) {
            return Result.success()
        } catch (error: Exception) {
            val reason = error.safeDispatchMessage()
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.PAUSED.name, reason, System.currentTimeMillis())
            return Result.failure(Data.Builder().putString("reason", reason.take(300)).build())
        }

        val pending = dao.getCampaignStageMessages(campaignId, stage)
            .filter { it.status == MessageStatus.QUEUED.name }
        for (message in pending) {
            if (isStopped) return Result.success()
            val currentCampaign = dao.getCampaign(campaignId) ?: return Result.failure()
            if (currentCampaign.status in setOf(CampaignStatus.PAUSED.name, CampaignStatus.CANCELLED.name, CampaignStatus.COMPLETED.name)) {
                return Result.success()
            }

            val contact = dao.getContact(message.contactId)
            if (contact == null || contact.optedOut || !isValidEmail(contact.email) || normalizeEmail(contact.email) != normalizeEmail(message.recipientEmail)) {
                dao.markMessageSkipped(message.id, "تغيرت بيانات العميل أو أوقف التواصل قبل الإرسال.", System.currentTimeMillis())
                continue
            }

            val claimed = repository.claimForSending(message.id) ?: continue
            try {
                val receipt = provider.send(
                    OutgoingEmail(
                        recipient = claimed.recipientEmail,
                        recipientName = contact.name,
                        subject = claimed.subject,
                        htmlBody = claimed.bodyHtml,
                    ),
                )
                if (!repository.markSent(claimed.id, providerMessageId = receipt.providerMessageId)) {
                    throw IllegalStateException("تم الإرسال إلى المزود لكن تعذر حفظ نتيجته؛ تحقق من سجل المزود قبل إعادة المحاولة.")
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    repository.markFailed(
                        claimed.id,
                        "انقطع التنفيذ أثناء الإرسال؛ قد تكون الرسالة وصلت. تحقّق من المزود قبل إعادة المحاولة.",
                    )
                }
                throw cancelled
            } catch (error: Exception) {
                val reason = error.safeDispatchMessage()
                repository.markFailed(claimed.id, reason)
                dao.setCampaignStatusWithError(campaignId, CampaignStatus.PAUSED.name, reason, System.currentTimeMillis())
                return Result.failure(Data.Builder().putString("reason", reason.take(300)).build())
            }
        }

        val stageMessages = dao.getCampaignStageMessages(campaignId, stage)
        val unresolved = stageMessages.any {
            it.status in setOf(MessageStatus.QUEUED.name, MessageStatus.SENDING.name, MessageStatus.FAILED.name)
        }
        if (unresolved) {
            val reason = "توجد رسائل لم يكتمل إرسالها. راجع السجل قبل استئناف الحملة أو إعادة المحاولة."
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.PAUSED.name, reason, System.currentTimeMillis())
            return Result.failure(Data.Builder().putString("reason", reason).build())
        }

        val refreshed = dao.getCampaign(campaignId) ?: return Result.failure()
        if (stage == CampaignWork.FIRST && refreshed.reminderSubjectTemplate.isNotBlank() && refreshed.reminderHtmlTemplate.isNotBlank()) {
            val reminderAt = System.currentTimeMillis() + refreshed.reminderDelayHours.coerceIn(1, 24 * 365) * 60L * 60L * 1000L
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.RUNNING.name, null, System.currentTimeMillis())
            CampaignWork.scheduleReminder(applicationContext, campaignId, reminderAt)
        } else {
            dao.setCampaignStatusWithError(campaignId, CampaignStatus.COMPLETED.name, null, System.currentTimeMillis())
        }
        return Result.success()
    }

    private suspend fun queueStage(campaign: CampaignEntity, stage: String, settings: EmailProviderSettings, dao: CrmDao) {
        val emailableContacts = dao.getEmailableContacts().filter { isValidEmail(it.email) }
        val firstMessages = if (stage == CampaignWork.REMINDER) {
            dao.getCampaignStageMessages(campaign.id, CampaignWork.FIRST)
                .filter { it.status in DELIVERED_STATUSES }
                .associateBy { it.contactId }
        } else emptyMap()
        val contacts = if (stage == CampaignWork.REMINDER) {
            emailableContacts.filter { it.id in firstMessages.keys }
        } else emailableContacts
        val repository = EmailMessageRepository(dao)

        for (contact in contacts) {
            if (isStopped) throw CancellationException("Campaign worker stopped")
            if (dao.findMessage(campaign.id, contact.id, stage) != null) continue
            val subject: String
            val body: String
            if (stage == CampaignWork.FIRST && campaign.useAiPersonalization) {
                val apiKey = settings.geminiApiKey.takeIf(String::isNotBlank)
                    ?: throw IllegalStateException("أدخل Gemini API Key في إعداد مزود البريد أو عطّل التخصيص بالذكاء الاصطناعي.")
                val draft = GeminiDraftGenerator(apiKey, settings.geminiModel, settings.geminiInstructions)
                    .generate(contact)
                subject = validateSubject(draft.subject)
                body = plainTextToSafeHtml(draft.bodyText)
            } else {
                val subjectTemplate = if (stage == CampaignWork.FIRST) campaign.subjectTemplate else campaign.reminderSubjectTemplate
                val htmlTemplate = if (stage == CampaignWork.FIRST) campaign.htmlTemplate else campaign.reminderHtmlTemplate
                subject = renderSubjectTemplate(subjectTemplate, contact)
                body = renderContactTemplate(htmlTemplate, contact)
            }
            val result = repository.queue(
                NewEmailMessage(
                    campaignId = campaign.id,
                    contactId = contact.id,
                    stage = stage,
                    provider = settings.provider.name,
                    recipientEmail = contact.email,
                    subject = subject,
                    bodyHtml = body,
                    scheduledAt = System.currentTimeMillis(),
                ),
            )
            if (result is QueueMessageResult.Invalid) throw IllegalStateException(result.reason)
        }
    }

    private fun providerConfigurationError(settings: EmailProviderSettings): String? = when (settings.provider) {
        EmailProviderKind.SMTP -> when {
            !isValidEmail(settings.senderEmail) -> "أكمل عنوان بريد المُرسل في إعدادات SMTP."
            settings.smtpHost.isBlank() -> "لم يتم إعداد خادم SMTP."
            settings.smtpPort.toIntOrNull()?.let { it in 1..65535 } != true -> "منفذ SMTP غير صالح."
            settings.smtpUsername.isBlank() != settings.smtpPassword.isBlank() -> "إعدادات مصادقة SMTP ناقصة."
            else -> null
        }
        EmailProviderKind.GMAIL_API -> when {
            !settings.gmailAuthorized || !isValidEmail(settings.gmailAccountEmail) -> "اربط حساب Google من إعدادات البريد قبل بدء الحملة."
            settings.senderEmail.isNotBlank() && !settings.senderEmail.equals(settings.gmailAccountEmail, ignoreCase = true) -> "يجب أن يطابق عنوان المُرسل حساب Gmail المفوّض."
            else -> null
        }
    }

    private fun renderSubjectTemplate(template: String, contact: ContactEntity): String {
        val values = mapOf("name" to contact.name, "email" to contact.email, "job_title" to contact.jobTitle, "company" to contact.company)
        val rendered = Regex("\\{\\{\\s*([a-z_]+)\\s*}}", RegexOption.IGNORE_CASE).replace(template) { match ->
            values[match.groupValues[1].lowercase()].orEmpty()
        }.trim()
        return validateSubject(rendered)
    }

    private fun validateSubject(subject: String): String {
        require(subject.isNotBlank() && subject.length <= 200 && subject.none { it == '\\r' || it == '\\n' }) {
            "عنوان الرسالة فارغ أو غير صالح."
        }
        return subject
    }

    private fun Throwable.safeDispatchMessage(): String = when (this) {
        is CancellationException -> "توقّف عامل الحملة."
        else -> (message ?: "فشل إرسال الرسالة.")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
            .take(400)
    }

    companion object {
        private val DELIVERED_STATUSES = setOf(
            MessageStatus.SENT.name,
            MessageStatus.DELIVERED.name,
            MessageStatus.OPENED.name,
            MessageStatus.CLICKED.name,
        )
    }
}
