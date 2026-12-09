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

const val DEFAULT_VOICEMAIL_GREETING =
    "أهلاً بكم في عيادة الدكتور أنور. لا نستطيع الرد الآن. اتركوا اسمكم ورسالتكم بعد الصافرة، وسيتم تسجيلها."

private const val MAX_STORED_MESSAGES = 200

/** Greeting and message files in app-private storage. */
internal object VoicemailStore {
    private fun root(context: Context) = File(context.filesDir, "voicemail").apply { mkdirs() }
    private fun messagesDir(context: Context) = File(root(context), "messages").apply { mkdirs() }
    fun greetingFile(context: Context) = File(root(context), "greeting.wav")

    /** Empty when no greeting was generated yet: the caller then hears only the beep. */
    fun greeting(context: Context, rate: Int): ShortArray {
        val file = greetingFile(context)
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

/** Turns the greeting text into a WAV with the phone's own text-to-speech engine. */
internal object VoicemailGreeting {
    fun generate(context: Context, text: String, done: (String) -> Unit) {
        val app = context.applicationContext
        val target = VoicemailStore.greetingFile(app)
        val temp = File(target.parentFile, "greeting.tmp.wav")
        var engine: TextToSpeech? = null
        fun finish(message: String) {
            engine?.shutdown()
            done(message)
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
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    val ok = temp.length() > 44 && WavAudio.decode(temp.readBytes(), 8000) != null && temp.renameTo(target)
                    finish(if (ok) "تم تجهيز رسالة الترحيب." else "صيغة الصوت الناتجة غير مدعومة.")
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = finish("فشل توليد رسالة الترحيب.")
            })
            if (tts.synthesizeToFile(text, Bundle(), temp, "voicemail-greeting") != TextToSpeech.SUCCESS) {
                finish("فشل توليد رسالة الترحيب.")
            }
        }
    }
}
