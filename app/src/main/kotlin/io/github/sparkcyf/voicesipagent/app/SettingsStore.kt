package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.sparkcyf.voicesipagent.gateway.BusyPolicy
import io.github.sparkcyf.voicesipagent.privileged.AudioMethod
import io.github.sparkcyf.voicesipagent.privileged.CallAccess
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec


const val DEFAULT_OUTSIDE_HOURS_TEXT = "شكراً لتواصلك. نحن خارج ساعات الدوام الآن وسنرد عليك عند العودة."

data class GatewaySettings(
    /** Master switch; call cleanup and default-dialer restoration may finish later. */
    val takeover: Boolean = true,
    /** Retain the role on switch-off instead of returning to the saved dialer. */
    val keepDefaultDialer: Boolean = false,
    /** Mute local call output while bridged. Telecom manages microphone mute independently. */
    val muteEarpiece: Boolean = true,
    val server: String = "",
    val port: Int = 5060,
    /** udp | tcp | tls; the built-in stack only supports udp. */
    val sipTransport: String = "udp",
    /** off | optional | mandatory SDES-SRTP (pjsua2 over TLS only). */
    val srtp: String = "optional",
    /** pjsip info-level logging (development); errors/warnings are always logged. */
    val sipDebugLog: Boolean = false,
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val localSipPort: Int = 5062,
    /** Server mode: lease (seconds) granted to the softphone; longer survives background Doze. */
    val registrarLeaseSec: Int = 600,
    /**
     * Server mode: password the softphone must present to REGISTER (SIP digest auth). Empty = no
     * authentication (anyone who reaches the port can register and dial out) — set one before
     * exposing the gateway to the internet. Sealed on disk like the upstream SIP password.
     */
    val registrarPassword: String = "",
    /** SIP extension / DID that receives cellular inbound calls; blank = the SIP username (trunk DID). */
    val inboundTarget: String = "",
    /** SIP extension / URI dialed when the caller explicitly asks for a human employee. */
    val humanHandoffTarget: String = "",
    /** Comma-separated; empty = any number may be dialed out. */
    val allowedPrefixes: String = "",
    val busyPolicy: BusyPolicy = BusyPolicy.REJECT,
    val audioMethod: Int = AudioMethod.AUTO,
    val callAccess: Int = CallAccess.AUTO,
    /** Which SIP implementation backs the PBX side. */
    val sipStack: SipStack = SipStack.BUILTIN,
    /** Use a direct SIP INVITE to [directOutboundSipUri]; do not REGISTER to that destination. */
    val directOutboundSipEnabled: Boolean = false,
    /** Full Cloudonix (or other trunk) destination URI, e.g. sip:<configured-user>@<host>:5060. */
    val directOutboundSipUri: String = "",
    /**
     * Device-in-itself mode: this phone hosts the SIP registrar. A softphone (e.g. baresip
     * in the field) registers directly to it; no external PBX/server is involved. When on,
     * [server]/[username]/[password] are not required.
     */
    val serverMode: Boolean = true,
    /** Optional Voicx control bridge. Empty URL disables remote control. */
    val controlBridgeUrl: String = "",
    val controlBridgeDeviceId: String = "",
    /** Stored encrypted with the Android Keystore key; never logged. */
    val controlBridgeToken: String = "",
    /** Optional direct Telegram Bot API control; encrypted with Android Keystore. */
    val telegramBotToken: String = "",
    /** Telegram numeric user ID allowed to issue private-chat commands; zero disables control. */
    val telegramAllowedUserId: Long = 0L,
    /** Gemini Developer API key, encrypted with Android Keystore. */
    val geminiApiKey: String = "",
    /** Route call audio through the authenticated Control Bridge using Opus uplink. */
    val geminiUseOpusRelay: Boolean = false,
    /** Gemini model used by the direct Live WebSocket client. */
    val geminiModel: String = "gemini-2.5-flash-native-audio-preview-12-2025",
    /** Local telephony playback rate; values outside this range are rejected/clamped. */
    val geminiSpeechRate: Float = 1.0f,
    /** Automatically drain accumulated Gemini output audio; manual rate remains available. */
    val geminiAutoSpeechRate: Boolean = true,
    /** Answer incoming cellular calls with Gemini instead of routing them to SIP. */
    val aiAutoAnswer: Boolean = false,
    /** Answer incoming cellular calls with the local voicemail; mutually exclusive with [aiAutoAnswer]. */
    val voicemailEnabled: Boolean = false,
    val voicemailGreeting: String = DEFAULT_VOICEMAIL_GREETING,
    /** Ringing time before voicemail answers; below the bridge's 45 s answer timeout. */
    val voicemailAnswerDelaySeconds: Int = 1,
    /** Offer the caller a key-press menu that transfers to an employee over SIP. */
    val voicemailMenuEnabled: Boolean = false,
    val voicemailEmployees: List<VoicemailEmployee> = emptyList(),
    /** Caller speech (in 20 ms frames) that interrupts the AI's reply. */
    val voiceBargeInFrames: Int = VoiceTuning.DEFAULT_BARGE_IN_FRAMES,
    /** Echo guard strength in percent of our own playback level; 0 = off. */
    val voiceEchoGuardPercent: Int = VoiceTuning.DEFAULT_ECHO_PERCENT,
    /** Backend the Automatic audio mode switched to after a dead capture; -1 = none. */
    val autoAudioOverride: Int = -1,
    /** WhatsApp apps the notification bridge may read and answer. */
    val whatsappAllowPersonal: Boolean = true,
    val whatsappAllowBusiness: Boolean = true,
    val whatsappReplyInGroups: Boolean = false,
    val whatsappHandoffEnabled: Boolean = true,
    val whatsappHoursEnabled: Boolean = false,
    val whatsappOpenTime: String = "09:00",
    val whatsappCloseTime: String = "21:00",
    /** java.util.Calendar day numbers (1 = Sunday). */
    val whatsappClosedDays: Set<Int> = emptySet(),
    val whatsappOutsideHoursText: String = DEFAULT_OUTSIDE_HOURS_TEXT,
    /** Contact names or numbers that are neither forwarded nor answered. */
    val whatsappExcluded: String = "",
    /** Firebase project credentials, encrypted with Android Keystore where applicable. */
    val firebaseProjectId: String = "",
    val firebaseApiKey: String = "",
    val firebaseApplicationId: String = "",
    val firebaseEnabled: Boolean = false,
    val firebaseLastSuccessAt: Long = 0L,
    /** Adasms API key, encrypted with Android Keystore. */
    val smsApiKey: String = "",
    /** Google Sheets spreadsheet ID. */
    val googleSheetsSpreadsheetId: String = "",
    /** Google OAuth access token, encrypted with Android Keystore. */
    val googleSheetsAccessToken: String = "",
    /** Manus API key; encrypted with the Android Keystore key. */
    val manusApiKey: String = "",
    /** Gmail connector ID used by Manus tasks. */
    val manusGmailConnectorId: String = "9444d960-ab7e-450f-9cb9-b9467fb0adda",
    /** WhatsApp Business Cloud API phone-number ID. */
    val whatsappPhoneNumberId: String = "",
    /** WhatsApp Business access token, encrypted with Android Keystore. */
    val whatsappAccessToken: String = "",
    /** Meta Graph API version (for example v27.0); kept configurable as Meta versions change. */
    val whatsappGraphVersion: String = "v27.0",
    /** Language code used by approved WhatsApp message templates. */
    val whatsappTemplateLanguage: String = "ar",
    /** UI language: "ru" or "en". Pure UI preference, no SIP restart. */
    val uiLanguage: String = "ru",
    /** WhatsApp notification bridge switch; independent from SIP/call takeover. */
    val whatsappEnabled: Boolean = false,
    /** Local WhatsApp auto-reply through the notification RemoteInput; independent from the server. */
    val whatsappLocalRepliesEnabled: Boolean = false,
    /** Default text sent by the local auto-reply when a WhatsApp notification exposes Reply. */
    val whatsappLocalReplyText: String = "أهلاً بك، وصلت رسالتك وسنرد عليك قريباً.",
    /** Whether replies returned by the clinic endpoint are shown as phone notifications. */
    val whatsappRepliesEnabled: Boolean = true,
    val whatsappEndpoint: String = DEFAULT_WHAUTO_ENDPOINT,
    /** Optional API token, encrypted with Android Keystore. */
    val whatsappToken: String = "",
) {
    val sipConfigured: Boolean get() = when {
        directOutboundSipEnabled -> runCatching {
            io.github.sparkcyf.voicesipagent.sip.DirectSipTarget.parse(directOutboundSipUri)
        }.isSuccess && (password.isBlank() || username.isNotBlank()) && localSipPort in 1..65535
        serverMode -> localSipPort in 1..65535 && registrarLeaseSec in 30..86_400
        else -> server.isNotBlank() && port in 1..65535 && username.isNotBlank() && password.isNotBlank()
    }

    override fun toString() =
        "GatewaySettings(takeover=$takeover muteEarpiece=$muteEarpiece stack=$sipStack serverMode=$serverMode " +
            "server=$server:$port/$sipTransport directOutboundSipEnabled=$directOutboundSipEnabled " +
            "directOutboundSipUriConfigured=${runCatching { io.github.sparkcyf.voicesipagent.sip.DirectSipTarget.parse(directOutboundSipUri) }.isSuccess} " +
            "srtp=$srtp user=$username target=$inboundTarget)"
}

enum class SipStack(val id: String) {
    /** The hand-written Kotlin stack in :sip. */
    BUILTIN("builtin"),

    /** pjsip's pjsua2 via :sip-pjsua2. */
    PJSUA2("pjsua2"),
    ;

    companion object {
        fun of(id: String?): SipStack? = entries.firstOrNull { it.id == id }
    }
}

/** First-run UI language from the system locale: a Russian system → "ru", otherwise "en". */
private fun systemDefaultUiLang(): String =
    if (java.util.Locale.getDefault().language == "ru") "ru" else "en"

/** SharedPreferences, with the SIP password sealed by an Android Keystore AES-GCM key. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("gateway", Context.MODE_PRIVATE)

    fun load(): GatewaySettings = GatewaySettings(
        takeover = prefs.getBoolean("takeover", true),
        keepDefaultDialer = prefs.getBoolean("keep_default_dialer", false),
        muteEarpiece = prefs.getBoolean("mute_earpiece", true),
        server = prefs.getString("server", "")!!,
        port = prefs.getInt("port", 5060),
        sipTransport = prefs.getString("sip_transport", "udp")!!,
        srtp = prefs.getString("srtp", "optional")!!,
        sipDebugLog = prefs.getBoolean("sip_debug_log", false),
        username = prefs.getString("username", "")!!,
        password = prefs.getString("password_sealed", null)?.let(::unseal).orEmpty(),
        domain = prefs.getString("domain", "")!!,
        localSipPort = prefs.getInt("local_sip_port", 5062),
        registrarLeaseSec = prefs.getInt("registrar_lease_sec", 600).takeIf { it in 30..86400 } ?: 600,
        registrarPassword = prefs.getString("registrar_password_sealed", null)?.let(::unseal).orEmpty(),
        inboundTarget = prefs.getString("inbound_target", "")!!,
        humanHandoffTarget = prefs.getString("human_handoff_target", "")!!,
        allowedPrefixes = prefs.getString("allowed_prefixes", "")!!,
        busyPolicy = runCatching { BusyPolicy.valueOf(prefs.getString("busy_policy", "REJECT")!!) }.getOrDefault(BusyPolicy.REJECT),
        audioMethod = prefs.getInt("audio_method", AudioMethod.AUTO).takeIf { it in 0..2 } ?: AudioMethod.AUTO,
        callAccess = prefs.getInt("call_access", CallAccess.AUTO).takeIf { it in 0..2 } ?: CallAccess.AUTO,
        sipStack = SipStack.of(prefs.getString("sip_stack", null)) ?: SipStack.BUILTIN,
        directOutboundSipEnabled = prefs.getBoolean("direct_outbound_sip_enabled", false),
        directOutboundSipUri = prefs.getString("direct_outbound_sip_uri", "")!!,
        serverMode = prefs.getBoolean("server_mode", true),
        controlBridgeUrl = prefs.getString("control_bridge_url", "")!!,
        controlBridgeDeviceId = prefs.getString("control_bridge_device_id", "")!!,
        controlBridgeToken = prefs.getString("control_bridge_token_sealed", null)?.let(::unseal).orEmpty(),
        telegramBotToken = prefs.getString("telegram_bot_token_sealed", null)?.let(::unseal).orEmpty(),
        telegramAllowedUserId = prefs.getLong("telegram_allowed_user_id", 0L).takeIf { it > 0 } ?: 0L,
        geminiApiKey = prefs.getString("gemini_api_key_sealed", null)?.let(::unseal).orEmpty(),
        geminiUseOpusRelay = prefs.getBoolean("gemini_use_opus_relay", false),
        geminiModel = prefs.getString("gemini_model", "gemini-2.5-flash-native-audio-preview-12-2025")!!,
        geminiSpeechRate = prefs.getFloat("gemini_speech_rate", 1.0f).takeIf { it in 0.80f..1.25f } ?: 1.0f,
        geminiAutoSpeechRate = prefs.getBoolean("gemini_auto_speech_rate", true),
        aiAutoAnswer = prefs.getBoolean("ai_auto_answer", false),
        voicemailEnabled = prefs.getBoolean("voicemail_enabled", false),
        voicemailGreeting = prefs.getString("voicemail_greeting", null) ?: DEFAULT_VOICEMAIL_GREETING,
        voicemailAnswerDelaySeconds = prefs.getInt("voicemail_answer_delay", 1).coerceIn(1, 30),
        voicemailMenuEnabled = prefs.getBoolean("voicemail_menu_enabled", false),
        voicemailEmployees = VoicemailMenu.decode(prefs.getString("voicemail_employees", null)),
        voiceBargeInFrames = prefs.getInt("voice_barge_in_frames", VoiceTuning.DEFAULT_BARGE_IN_FRAMES)
            .coerceIn(VoiceTuning.MIN_BARGE_IN_FRAMES, VoiceTuning.MAX_BARGE_IN_FRAMES),
        voiceEchoGuardPercent = prefs.getInt("voice_echo_guard_percent", VoiceTuning.DEFAULT_ECHO_PERCENT)
            .coerceIn(0, VoiceTuning.MAX_ECHO_PERCENT),
        autoAudioOverride = prefs.getInt("auto_audio_override", -1).takeIf { it in 1..2 } ?: -1,
        whatsappAllowPersonal = prefs.getBoolean("whatsapp_allow_personal", true),
        whatsappAllowBusiness = prefs.getBoolean("whatsapp_allow_business", true),
        whatsappReplyInGroups = prefs.getBoolean("whatsapp_reply_groups", false),
        whatsappHandoffEnabled = prefs.getBoolean("whatsapp_handoff", true),
        whatsappHoursEnabled = prefs.getBoolean("whatsapp_hours", false),
        whatsappOpenTime = prefs.getString("whatsapp_open", null) ?: "09:00",
        whatsappCloseTime = prefs.getString("whatsapp_close", null) ?: "21:00",
        whatsappClosedDays = prefs.getString("whatsapp_closed_days", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet(),
        whatsappOutsideHoursText = prefs.getString("whatsapp_outside_text", null) ?: DEFAULT_OUTSIDE_HOURS_TEXT,
        whatsappExcluded = prefs.getString("whatsapp_excluded", "").orEmpty(),
        firebaseProjectId = prefs.getString("firebase_project_id", "")!!,
        firebaseApiKey = prefs.getString("firebase_api_key_sealed", null)?.let(::unseal).orEmpty(),
        firebaseApplicationId = prefs.getString("firebase_application_id", "")!!,
        firebaseEnabled = prefs.getBoolean("firebase_enabled", false),
        firebaseLastSuccessAt = prefs.getLong("firebase_last_success_at", 0L),
        smsApiKey = prefs.getString("sms_api_key_sealed", null)?.let(::unseal).orEmpty(),
        googleSheetsSpreadsheetId = prefs.getString("google_sheets_spreadsheet_id", "")!!,
        googleSheetsAccessToken = prefs.getString("google_sheets_access_token_sealed", null)?.let(::unseal).orEmpty(),
        manusApiKey = prefs.getString("manus_api_key_sealed", null)?.let(::unseal).orEmpty(),
        manusGmailConnectorId = prefs.getString("manus_gmail_connector_id", "9444d960-ab7e-450f-9cb9-b9467fb0adda")!!,
        whatsappPhoneNumberId = prefs.getString("whatsapp_phone_number_id", "")!!,
        whatsappAccessToken = prefs.getString("whatsapp_access_token_sealed", null)?.let(::unseal).orEmpty(),
        whatsappGraphVersion = prefs.getString("whatsapp_graph_version", "v27.0")!!,
        whatsappTemplateLanguage = prefs.getString("whatsapp_template_language", "ar")!!,
        // First run (key absent): default to the system language — Russian locale → "ru",
        // anything else → "en". Once the user picks a language it is saved and always wins.
        uiLanguage = prefs.getString("ui_lang", null) ?: systemDefaultUiLang(),
        whatsappEnabled = prefs.getBoolean("whatsapp_enabled", false),
        whatsappLocalRepliesEnabled = prefs.getBoolean("whatsapp_local_replies_enabled", false),
        whatsappLocalReplyText = prefs.getString(
            "whatsapp_local_reply_text",
            "أهلاً بك، وصلت رسالتك وسنرد عليك قريباً.",
        ) ?: "أهلاً بك، وصلت رسالتك وسنرد عليك قريباً.",
        whatsappRepliesEnabled = prefs.getBoolean("whatsapp_replies_enabled", true),
        whatsappEndpoint = prefs.getString("whatsapp_endpoint", DEFAULT_WHAUTO_ENDPOINT) ?: DEFAULT_WHAUTO_ENDPOINT,
        whatsappToken = prefs.getString("whatsapp_token_sealed", null)?.let(::unseal).orEmpty(),
    )

    fun save(s: GatewaySettings) {
        prefs.edit()
            .putBoolean("takeover", s.takeover)
            .putBoolean("keep_default_dialer", s.keepDefaultDialer)
            .putBoolean("mute_earpiece", s.muteEarpiece)
            .putString("server", s.server.trim())
            .putInt("port", s.port)
            .putString("sip_transport", s.sipTransport.trim().lowercase())
            .putString("srtp", s.srtp.trim().lowercase())
            .putBoolean("sip_debug_log", s.sipDebugLog)
            .putString("username", s.username.trim())
            .putString("password_sealed", seal(s.password))
            .putString("domain", s.domain.trim())
            .putInt("local_sip_port", s.localSipPort)
            .putInt("registrar_lease_sec", s.registrarLeaseSec)
            .putString("registrar_password_sealed", seal(s.registrarPassword))
            .putString("inbound_target", s.inboundTarget.trim())
            .putString("human_handoff_target", s.humanHandoffTarget.trim())
            .putString("allowed_prefixes", s.allowedPrefixes.trim())
            .putString("busy_policy", s.busyPolicy.name)
            .putInt("audio_method", s.audioMethod)
            .putInt("call_access", s.callAccess)
            .putString("sip_stack", s.sipStack.id)
            .putBoolean("direct_outbound_sip_enabled", s.directOutboundSipEnabled)
            .putString("direct_outbound_sip_uri", s.directOutboundSipUri.trim())
            .putBoolean("server_mode", s.serverMode)
            .putString("control_bridge_url", s.controlBridgeUrl.trim())
            .putString("control_bridge_device_id", s.controlBridgeDeviceId.trim())
            .putString("control_bridge_token_sealed", seal(s.controlBridgeToken))
            .putString("telegram_bot_token_sealed", seal(s.telegramBotToken))
            .putLong("telegram_allowed_user_id", s.telegramAllowedUserId)
            .putString("gemini_api_key_sealed", seal(s.geminiApiKey))
            .putBoolean("gemini_use_opus_relay", s.geminiUseOpusRelay)
            .putString("gemini_model", s.geminiModel.trim())
            .putFloat("gemini_speech_rate", s.geminiSpeechRate.coerceIn(0.80f, 1.25f))
            .putBoolean("gemini_auto_speech_rate", s.geminiAutoSpeechRate)
            .putBoolean("ai_auto_answer", s.aiAutoAnswer)
            .putBoolean("voicemail_enabled", s.voicemailEnabled)
            .putString("voicemail_greeting", s.voicemailGreeting)
            .putInt("voicemail_answer_delay", s.voicemailAnswerDelaySeconds)
            .putBoolean("voicemail_menu_enabled", s.voicemailMenuEnabled)
            .putString("voicemail_employees", VoicemailMenu.encode(s.voicemailEmployees))
            .putInt("voice_barge_in_frames", s.voiceBargeInFrames)
            .putInt("voice_echo_guard_percent", s.voiceEchoGuardPercent)
            .putInt("auto_audio_override", s.autoAudioOverride)
            .putBoolean("whatsapp_allow_personal", s.whatsappAllowPersonal)
            .putBoolean("whatsapp_allow_business", s.whatsappAllowBusiness)
            .putBoolean("whatsapp_reply_groups", s.whatsappReplyInGroups)
            .putBoolean("whatsapp_handoff", s.whatsappHandoffEnabled)
            .putBoolean("whatsapp_hours", s.whatsappHoursEnabled)
            .putString("whatsapp_open", s.whatsappOpenTime)
            .putString("whatsapp_close", s.whatsappCloseTime)
            .putString("whatsapp_closed_days", s.whatsappClosedDays.joinToString(","))
            .putString("whatsapp_outside_text", s.whatsappOutsideHoursText)
            .putString("whatsapp_excluded", s.whatsappExcluded)
            .putString("firebase_project_id", s.firebaseProjectId.trim())
            .putString("firebase_api_key_sealed", seal(s.firebaseApiKey))
            .putString("firebase_application_id", s.firebaseApplicationId.trim())
            .putBoolean("firebase_enabled", s.firebaseEnabled)
            .putLong("firebase_last_success_at", s.firebaseLastSuccessAt)
            .putString("sms_api_key_sealed", seal(s.smsApiKey))
            .putString("google_sheets_spreadsheet_id", s.googleSheetsSpreadsheetId.trim())
            .putString("google_sheets_access_token_sealed", seal(s.googleSheetsAccessToken))
            .putString("manus_api_key_sealed", seal(s.manusApiKey))
            .putString("manus_gmail_connector_id", s.manusGmailConnectorId.trim())
            .putString("whatsapp_phone_number_id", s.whatsappPhoneNumberId.trim())
            .putString("whatsapp_access_token_sealed", seal(s.whatsappAccessToken))
            .putString("whatsapp_graph_version", s.whatsappGraphVersion.trim())
            .putString("whatsapp_template_language", s.whatsappTemplateLanguage.trim())
            .putString("ui_lang", s.uiLanguage)
            .putBoolean("whatsapp_enabled", s.whatsappEnabled)
            .putBoolean("whatsapp_local_replies_enabled", s.whatsappLocalRepliesEnabled)
            .putString("whatsapp_local_reply_text", s.whatsappLocalReplyText.trim())
            .putBoolean("whatsapp_replies_enabled", s.whatsappRepliesEnabled)
            .putString("whatsapp_endpoint", s.whatsappEndpoint.trim().ifBlank { DEFAULT_WHAUTO_ENDPOINT })
            .putString("whatsapp_token_sealed", seal(s.whatsappToken))
            .apply()
    }

    fun loadTelegramUpdateOffset(): Long =
        prefs.getLong("telegram_update_offset", 0L).coerceAtLeast(0L)

    fun saveTelegramUpdateOffset(offset: Long) {
        if (offset >= 0L) prefs.edit().putLong("telegram_update_offset", offset).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    private fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun unseal(sealed: String): String? = try {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12))
    } catch (e: Exception) {
        AppLog.w("stored SIP password unreadable; re-enter it", e)
        null
    }

    companion object {
        private const val KEY_ALIAS = "sip-password"
    }
}
