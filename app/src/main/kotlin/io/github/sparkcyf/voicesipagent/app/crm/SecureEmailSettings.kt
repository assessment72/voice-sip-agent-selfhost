package io.github.sparkcyf.voicesipagent.app.crm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class SmtpSecurity { NONE, STARTTLS, TLS }

data class EmailProviderSettings(
    val provider: EmailProviderKind = EmailProviderKind.SMTP,
    val smtpHost: String = "",
    val smtpPort: String = "587",
    val smtpUsername: String = "",
    val smtpPassword: String = "",
    val smtpSecurity: SmtpSecurity = SmtpSecurity.STARTTLS,
    val senderName: String = "",
    val senderEmail: String = "",
    val gmailClientId: String = "",
    val gmailAccountEmail: String = "",
    val gmailAuthorized: Boolean = false,
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-flash-latest",
    val geminiInstructions: String = "اكتب رسالة تعريفية مهنية موجزة باللغة العربية، شخصية وغير مبالغ فيها، ولا تخترع معلومات غير موجودة.",
)

/**
 * Stores the provider configuration in private app preferences; sensitive values are AES-GCM
 * encrypted with a non-exportable Android Keystore key. OAuth access/refresh tokens are intentionally
 * not represented here and must be managed by the Google authorization flow.
 */
class SecureEmailSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("crm_email_provider", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): EmailProviderSettings {
        val provider = runCatching { EmailProviderKind.valueOf(read("provider").ifBlank { "SMTP" }) }.getOrDefault(EmailProviderKind.SMTP)
        val security = runCatching { SmtpSecurity.valueOf(read("smtp_security").ifBlank { "STARTTLS" }) }.getOrDefault(SmtpSecurity.STARTTLS)
        return EmailProviderSettings(
            provider = provider,
            smtpHost = read("smtp_host"), smtpPort = read("smtp_port").ifBlank { "587" },
            smtpUsername = read("smtp_username"), smtpPassword = read("smtp_password"),
            smtpSecurity = security, senderName = read("sender_name"), senderEmail = read("sender_email"),
            gmailClientId = read("gmail_client_id"), gmailAccountEmail = read("gmail_account_email"),
            gmailAuthorized = read("gmail_authorized") == "true",
            geminiApiKey = read("gemini_api_key"),
            geminiModel = read("gemini_model").ifBlank { "gemini-flash-latest" },
            geminiInstructions = read("gemini_instructions").ifBlank { "اكتب رسالة تعريفية مهنية موجزة باللغة العربية، شخصية وغير مبالغ فيها، ولا تخترع معلومات غير موجودة." },
        )
    }

    @Synchronized
    fun save(settings: EmailProviderSettings) {
        val values = mapOf(
            "provider" to settings.provider.name,
            "smtp_host" to settings.smtpHost.trim(),
            "smtp_port" to settings.smtpPort.trim(),
            "smtp_username" to settings.smtpUsername.trim(),
            "smtp_password" to settings.smtpPassword,
            "smtp_security" to settings.smtpSecurity.name,
            "sender_name" to settings.senderName.trim(),
            "sender_email" to settings.senderEmail.trim(),
            "gmail_client_id" to settings.gmailClientId.trim(),
            "gmail_account_email" to settings.gmailAccountEmail.trim(),
            "gmail_authorized" to settings.gmailAuthorized.toString(),
            "gemini_api_key" to settings.geminiApiKey.trim(),
            "gemini_model" to settings.geminiModel.trim(),
            "gemini_instructions" to settings.geminiInstructions.trim(),
        )
        val editor = prefs.edit()
        values.forEach { (key, value) -> editor.putString(key, encrypt(value)) }
        check(editor.commit()) { "Could not save email provider settings" }
    }

    private fun read(key: String): String = prefs.getString(key, null)?.let { encoded ->
        runCatching { decrypt(encoded) }.getOrDefault("")
    }.orEmpty()

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val payload = Base64.decode(encoded, Base64.NO_WRAP)
        require(payload.size > GCM_IV_BYTES) { "Invalid encrypted setting" }
        val iv = payload.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "crm.email.settings.aes.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
