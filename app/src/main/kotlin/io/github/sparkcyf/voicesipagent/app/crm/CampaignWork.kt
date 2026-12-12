package io.github.sparkcyf.voicesipagent.app.crm

import android.content.Context
import androidx.work.Data
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Enqueues one durable job per campaign. Re-enqueueing replaces stale schedule data, not duplicates. */
object CampaignWork {
    private fun uniqueName(campaignId: Long, stage: String) = "crm-campaign-$campaignId-$stage"

    fun scheduleCampaign(context: Context, campaignId: Long, scheduledAt: Long) {
        enqueue(context, campaignId, "FIRST", scheduledAt)
    }

    fun scheduleReminder(context: Context, campaignId: Long, reminderAt: Long) {
        enqueue(context, campaignId, "REMINDER", reminderAt)
    }

    private fun enqueue(context: Context, campaignId: Long, stage: String, at: Long) {
        val delayMs = (at - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<CampaignDispatchWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(Data.Builder().putLong(KEY_CAMPAIGN_ID, campaignId).putString(KEY_STAGE, stage).build())
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            uniqueName(campaignId, stage), ExistingWorkPolicy.REPLACE, request,
        )
    }

    fun pause(context: Context, campaignId: Long) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueName(campaignId, "FIRST"))
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueName(campaignId, "REMINDER"))
    }

    fun resume(context: Context, campaignId: Long, stage: String, at: Long) = enqueue(context, campaignId, stage, at)

    const val KEY_CAMPAIGN_ID = "campaign_id"
    const val KEY_STAGE = "stage"
}

/**
 * Dispatch is deliberately fail-closed until an authenticated provider is configured. The concrete
 * worker will be wired when provider OAuth/SMTP setup and the campaign editor are added.
 */
class CampaignDispatchWorker(
    context: Context,
    params: androidx.work.WorkerParameters,
) : androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val campaignId = inputData.getLong(CampaignWork.KEY_CAMPAIGN_ID, -1L)
        val stage = inputData.getString(CampaignWork.KEY_STAGE).orEmpty()
        if (campaignId <= 0 || stage !in setOf("FIRST", "REMINDER")) return Result.failure()
        val db = CrmDatabase.get(applicationContext)
        val campaign = db.crmDao().getCampaign(campaignId) ?: return Result.failure()
        if (campaign.status in setOf(CampaignStatus.PAUSED.name, CampaignStatus.CANCELLED.name, CampaignStatus.COMPLETED.name)) return Result.success()
        // Never send without an explicit provider implementation and credential flow.
        return Result.failure(Data.Builder().putString("reason", "Email provider setup is not configured").build())
    }
}
