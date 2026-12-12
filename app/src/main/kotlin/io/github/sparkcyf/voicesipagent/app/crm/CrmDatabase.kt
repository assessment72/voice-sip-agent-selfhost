package io.github.sparkcyf.voicesipagent.app.crm

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.ColumnInfo
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "contacts", indices = [Index(value = ["emailNormalized"], unique = true)])
data class ContactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val email: String,
    val emailNormalized: String,
    val jobTitle: String = "",
    val company: String = "",
    val notes: String = "",
    val optedOut: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "campaigns")
data class CampaignEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val subjectTemplate: String,
    val htmlTemplate: String,
    val reminderSubjectTemplate: String = "",
    val reminderHtmlTemplate: String = "",
    val reminderDelayHours: Int = 72,
    val scheduledAt: Long? = null,
    val status: String = CampaignStatus.DRAFT.name,
    val useAiPersonalization: Boolean = false,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "email_messages",
    indices = [
        Index(value = ["campaignId", "contactId", "stage"], unique = true),
        Index(value = ["contactId", "createdAt"]),
        Index(value = ["status", "scheduledAt"]),
        Index(value = ["providerMessageId"]),
    ],
)
data class EmailMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val campaignId: Long,
    val contactId: Long,
    /** FIRST or REMINDER; unique with campaignId and contactId to enforce idempotency. */
    val stage: String,
    val provider: String,
    /** Recipient snapshot preserves the target address if the contact is later edited or removed. */
    @ColumnInfo(defaultValue = "''") val recipientEmail: String = "",
    val subject: String,
    val bodyHtml: String,
    val status: String = MessageStatus.QUEUED.name,
    val providerMessageId: String? = null,
    val error: String? = null,
    @ColumnInfo(defaultValue = "0") val attemptCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val scheduledAt: Long? = null,
    val lastAttemptAt: Long? = null,
    val sentAt: Long? = null,
    val deliveredAt: Long? = null,
    val openedAt: Long? = null,
    val clickedAt: Long? = null,
    val bouncedAt: Long? = null,
    val repliedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = System.currentTimeMillis(),
)

enum class CampaignStatus { DRAFT, SCHEDULED, RUNNING, PAUSED, COMPLETED, CANCELLED }
enum class MessageStatus { DRAFT, QUEUED, SENDING, SENT, DELIVERED, OPENED, CLICKED, BOUNCED, REPLIED, FAILED, SKIPPED, CANCELLED }

data class MessageStatusCount(val status: String, val count: Int)

@Dao
interface CrmDao {
    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE")
    fun observeContacts(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE optedOut = 0 AND emailNormalized != '' ORDER BY name COLLATE NOCASE")
    fun observeEmailableContacts(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE optedOut = 0 AND emailNormalized != '' ORDER BY id")
    suspend fun getEmailableContacts(): List<ContactEntity>

    @Query("SELECT * FROM contacts WHERE id = :id LIMIT 1")
    suspend fun getContact(id: Long): ContactEntity?

    @Query("SELECT * FROM contacts WHERE emailNormalized = :email LIMIT 1")
    suspend fun findByEmail(email: String): ContactEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertContact(contact: ContactEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContact(contact: ContactEntity): Long

    @Query("DELETE FROM contacts WHERE id = :id")
    suspend fun deleteContact(id: Long)

    @Query("SELECT * FROM campaigns ORDER BY createdAt DESC")
    fun observeCampaigns(): Flow<List<CampaignEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCampaign(campaign: CampaignEntity): Long

    @Query("SELECT * FROM campaigns WHERE id = :id LIMIT 1")
    suspend fun getCampaign(id: Long): CampaignEntity?

    @Query("SELECT * FROM campaigns WHERE name = :name ORDER BY id LIMIT 1")
    suspend fun findCampaignByName(name: String): CampaignEntity?

    @Query("UPDATE campaigns SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun setCampaignStatus(id: Long, status: String, now: Long)

    @Query("UPDATE campaigns SET status = :status, lastError = :error, updatedAt = :now WHERE id = :id")
    suspend fun setCampaignStatusWithError(id: Long, status: String, error: String?, now: Long)

    @Query("UPDATE campaigns SET status = :status, scheduledAt = :scheduledAt, lastError = NULL, updatedAt = :now WHERE id = :id")
    suspend fun updateCampaignSchedule(id: Long, status: String, scheduledAt: Long?, now: Long)

    /** Ignore an already-recorded campaign/contact/stage combination to prevent duplicate enqueue. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessageIfAbsent(message: EmailMessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessagesIfAbsent(messages: List<EmailMessageEntity>): List<Long>

    @Query("SELECT * FROM email_messages WHERE id = :id LIMIT 1")
    suspend fun getMessage(id: Long): EmailMessageEntity?

    @Query("SELECT * FROM email_messages WHERE campaignId = :campaignId AND contactId = :contactId AND stage = :stage LIMIT 1")
    suspend fun findMessage(campaignId: Long, contactId: Long, stage: String): EmailMessageEntity?

    @Query("SELECT * FROM email_messages WHERE providerMessageId = :providerMessageId LIMIT 1")
    suspend fun findMessageByProviderId(providerMessageId: String): EmailMessageEntity?

    @Query("UPDATE email_messages SET subject = :subject, bodyHtml = :bodyHtml, recipientEmail = :recipientEmail, updatedAt = :updatedAt WHERE id = :id AND status = 'DRAFT'")
    suspend fun updateDraftMessage(id: Long, subject: String, bodyHtml: String, recipientEmail: String, updatedAt: Long): Int

    @Query("SELECT * FROM email_messages WHERE contactId = :contactId ORDER BY createdAt DESC")
    fun observeContactMessages(contactId: Long): Flow<List<EmailMessageEntity>>

    @Query("SELECT * FROM email_messages WHERE campaignId = :campaignId ORDER BY createdAt DESC")
    fun observeCampaignMessages(campaignId: Long): Flow<List<EmailMessageEntity>>

    @Query("SELECT * FROM email_messages WHERE campaignId = :campaignId AND stage = :stage ORDER BY id")
    suspend fun getCampaignStageMessages(campaignId: Long, stage: String): List<EmailMessageEntity>

    @Query("SELECT * FROM email_messages WHERE (:status IS NULL OR status = :status) AND (:campaignId IS NULL OR campaignId = :campaignId) ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    fun observeMessages(status: String?, campaignId: Long?, limit: Int, offset: Int): Flow<List<EmailMessageEntity>>

    @Query("SELECT * FROM email_messages WHERE status = 'QUEUED' AND (scheduledAt IS NULL OR scheduledAt <= :now) ORDER BY COALESCE(scheduledAt, createdAt) ASC LIMIT :limit")
    suspend fun getDueMessages(now: Long, limit: Int): List<EmailMessageEntity>

    @Query("SELECT status, COUNT(*) AS count FROM email_messages WHERE campaignId = :campaignId GROUP BY status")
    fun observeCampaignMessageCounts(campaignId: Long): Flow<List<MessageStatusCount>>

    @Query("UPDATE email_messages SET status = 'SENDING', attemptCount = attemptCount + 1, lastAttemptAt = :attemptedAt, updatedAt = :attemptedAt, error = NULL WHERE id = :id AND status = 'QUEUED'")
    suspend fun markMessageSending(id: Long, attemptedAt: Long): Int

    @Query("UPDATE email_messages SET status = 'FAILED', error = :reason, updatedAt = :now WHERE campaignId = :campaignId AND stage = :stage AND status = 'SENDING'")
    suspend fun failInterruptedMessages(campaignId: Long, stage: String, reason: String, now: Long): Int

    @Query("UPDATE email_messages SET status = :status, error = :error, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateMessageStatus(id: Long, status: String, error: String?, updatedAt: Long): Int

    @Query("UPDATE email_messages SET status = 'SENT', sentAt = :sentAt, providerMessageId = :providerId, error = NULL, updatedAt = :sentAt WHERE id = :id AND status = 'SENDING'")
    suspend fun markMessageSent(id: Long, sentAt: Long, providerId: String?): Int

    @Query("UPDATE email_messages SET status = 'SKIPPED', error = :reason, updatedAt = :now WHERE id = :id AND status = 'QUEUED'")
    suspend fun markMessageSkipped(id: Long, reason: String, now: Long): Int

    @Query("UPDATE email_messages SET status = 'CANCELLED', error = :reason, updatedAt = :now WHERE campaignId = :campaignId AND status = 'QUEUED'")
    suspend fun cancelQueuedCampaignMessages(campaignId: Long, reason: String, now: Long): Int

    /** Explicit user-triggered retry only; callers must warn that an earlier delivery may be uncertain. */
    @Query("UPDATE email_messages SET status = 'QUEUED', scheduledAt = :now, error = NULL, updatedAt = :now WHERE campaignId = :campaignId AND status = 'FAILED'")
    suspend fun retryFailedCampaignMessages(campaignId: Long, now: Long): Int

    @Query("UPDATE email_messages SET status = CASE WHEN status IN ('OPENED', 'CLICKED', 'BOUNCED', 'REPLIED') THEN status ELSE 'DELIVERED' END, deliveredAt = :eventAt, updatedAt = :eventAt WHERE providerMessageId = :providerId")
    suspend fun markMessageDelivered(providerId: String, eventAt: Long): Int

    @Query("UPDATE email_messages SET status = CASE WHEN status IN ('CLICKED', 'BOUNCED', 'REPLIED') THEN status ELSE 'OPENED' END, openedAt = COALESCE(openedAt, :eventAt), updatedAt = :eventAt WHERE providerMessageId = :providerId")
    suspend fun markMessageOpened(providerId: String, eventAt: Long): Int

    @Query("UPDATE email_messages SET status = CASE WHEN status IN ('BOUNCED', 'REPLIED') THEN status ELSE 'CLICKED' END, clickedAt = COALESCE(clickedAt, :eventAt), updatedAt = :eventAt WHERE providerMessageId = :providerId")
    suspend fun markMessageClicked(providerId: String, eventAt: Long): Int

    @Query("UPDATE email_messages SET status = 'BOUNCED', bouncedAt = :eventAt, error = :reason, updatedAt = :eventAt WHERE providerMessageId = :providerId")
    suspend fun markMessageBounced(providerId: String, eventAt: Long, reason: String?): Int

    @Query("UPDATE email_messages SET status = 'REPLIED', repliedAt = :eventAt, updatedAt = :eventAt WHERE id = :messageId")
    suspend fun markMessageReplied(messageId: Long, eventAt: Long): Int

    @Query("UPDATE email_messages SET status = 'QUEUED', scheduledAt = :scheduledAt, error = NULL, updatedAt = :now WHERE id = :id AND status IN ('FAILED', 'CANCELLED', 'DRAFT')")
    suspend fun retryMessage(id: Long, scheduledAt: Long?, now: Long): Int

    @Query("DELETE FROM email_messages WHERE id = :id AND status IN ('DRAFT', 'QUEUED', 'CANCELLED')")
    suspend fun deleteUnsentMessage(id: Long): Int

    @Transaction
    suspend fun addImportedContact(contact: ContactEntity): Boolean = insertContact(contact) != -1L
}

@Database(
    entities = [ContactEntity::class, CampaignEntity::class, EmailMessageEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class CrmDatabase : RoomDatabase() {
    abstract fun crmDao(): CrmDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE email_messages ADD COLUMN recipientEmail TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN attemptCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN scheduledAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN lastAttemptAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN deliveredAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN openedAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN clickedAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN bouncedAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN repliedAt INTEGER")
                db.execSQL("ALTER TABLE email_messages ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_email_messages_status_scheduledAt ON email_messages(status, scheduledAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_email_messages_providerMessageId ON email_messages(providerMessageId)")
                db.execSQL("UPDATE email_messages SET updatedAt = createdAt WHERE updatedAt = 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE campaigns ADD COLUMN lastError TEXT")
            }
        }

        @Volatile private var instance: CrmDatabase? = null
        fun get(context: Context): CrmDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, CrmDatabase::class.java, "crm-local.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build().also { instance = it }
        }
    }
}

fun normalizeEmail(value: String): String = value.trim().lowercase()
fun isValidEmail(value: String): Boolean = value.trim().matches(Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))
