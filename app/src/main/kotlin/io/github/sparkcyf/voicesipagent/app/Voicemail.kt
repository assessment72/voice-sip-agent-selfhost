package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.sparkcyf.voicesipagent.gateway.VoicemailMessage
import io.github.sparkcyf.voicesipagent.gateway.WavAudio
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

const val DEFAULT_VOICEMAIL_GREETING =
    "أهلاً بكم في عيادة الدكتور أنور. لا نستطيع الرد الآن. اتركوا اسمكم ورسالتكم بعد الصافرة، وسيتم تسجيلها."

private const val MAX_STORED_MESSAGES = 200

/** Greeting and message files in app-private storage. */
internal object VoicemailStore {
    private fun root(context: Context) = File(context.filesDir, "voicemail").apply { mkdirs() }
    private fun messagesDir(context: Context) = File(root(context), "messages").apply { mkdirs() }
    fun greetingFile(context: Context) = File(root(context), "greeting.wav")
    fun menuGreetingFile(context: Context) = File(root(context), "menu-greeting.wav")

    /** Empty when no greeting was generated yet: the caller then hears only the beep. */
    fun greeting(context: Context, rate: Int, menu: Boolean = false): ShortArray {
        val file = if (menu) menuGreetingFile(context) else greetingFile(context)
        if (!file.isFile) return ShortArray(0)
        return WavAudio.decode(file.readBytes(), rate) ?: ShortArray(0).also { AppLog.w("voicemail greeting format unsupported") }
    }

    /** Returns null for calls that left less than one second of audio. */
    @Synchronized fun save(context: Context, message: VoicemailMessage): File? {
        if (message.message.size < message.sampleRate) return null
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(message.startedAtMs))
        val number = message.number.orEmpty().filter { it.isDigit() || it == '+' }.ifBlank { "unknown" }
        val file = File(messagesDir(context), "${stamp}_$number.wav")
        file.writeBytes(WavAudio.encode(message.message, message.sampleRate))
        list(context).drop(MAX_STORED_MESSAGES).forEach { it.delete() }
        return file
    }

    /** Newest first. */
    fun list(context: Context): List<File> =
        messagesDir(context).listFiles { f -> f.extension == "wav" }?.sortedByDescending { it.name }.orEmpty()
}

internal object VoicemailPlayer {
    private var player: MediaPlayer? = null

    fun stop() {
        player?.release()
        player = null
    }

    fun play(file: File) {
        stop()
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stop() }
                prepare()
                start()
            }
        }.onFailure { AppLog.w("could not play voicemail audio: ${it.javaClass.simpleName}") }
    }
}

/** Turns voicemail and menu text into WAV files with the phone's own text-to-speech engine. */
internal object VoicemailGreeting {
    fun generate(context: Context, text: String, done: (String) -> Unit) =
        generateTo(context, text, VoicemailStore.greetingFile(context), "voicemail-greeting", done)

    fun generateMenu(context: Context, text: String, done: (String) -> Unit) =
        generateTo(context, text, VoicemailStore.menuGreetingFile(context), "voicemail-menu", done)

    private fun generateTo(context: Context, text: String, target: File, utteranceId: String, done: (String) -> Unit) {
        val app = context.applicationContext
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.nameWithoutExtension}.tmp.wav")
        temp.delete()
        var engine: TextToSpeech? = null
        val finished = AtomicBoolean(false)
        fun finish(message: String) {
            if (finished.compareAndSet(false, true)) {
                engine?.shutdown()
                done(message)
            }
        }
        engine = TextToSpeech(app) { status ->
            val tts = engine
            if (status != TextToSpeech.SUCCESS || tts == null) {
                finish("تعذر تشغيل محرك تحويل النص إلى كلام في الهاتف.")
                return@TextToSpeech
            }
            val arabic = text.any { it in '\u0600'..'\u06FF' }
            if (tts.setLanguage(if (arabic) Locale("ar") else Locale.getDefault()) < TextToSpeech.LANG_AVAILABLE) {
                finish("صوت اللغة غير مثبت. ثبّته من إعدادات تحويل النص إلى كلام ثم أعد المحاولة.")
                return@TextToSpeech
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    val valid = temp.length() > 44 && WavAudio.decode(temp.readBytes(), 8000) != null
                    val ok = valid && runCatching {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                        true
                    }.getOrDefault(false)
                    finish(if (ok) "تم تجهيز رسالة الترحيب." else "صيغة الصوت الناتجة غير مدعومة.")
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = finish("فشل توليد رسالة الترحيب.")
            })
            if (tts.synthesizeToFile(text, Bundle(), temp, utteranceId) != TextToSpeech.SUCCESS) {
                finish("فشل توليد رسالة الترحيب.")
            }
        }
    }
}
