package io.github.sparkcyf.voicesipagent.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Re-analyzes saved call data only; it never places or alters a telephone call. */
internal class GeminiCallReanalyzer(
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).build(),
) {
    fun analyze(apiKey: String, transcript: String, audioPaths: List<String> = emptyList()): String {
        require(apiKey.isNotBlank()) { "لم يتم إعداد مفتاح Gemini API." }
        require(transcript.isNotBlank() || audioPaths.isNotEmpty()) { "لا يوجد نص أو تسجيل محفوظ لإعادة تحليله." }
        val prompt = """أنت محلل جودة مكالمات صوتية. افحص التسجيلات المرفقة والتفريغ إن توفر، ولا تختلق معلومات.
اكتب تقريراً بالعربية بعناوين: جودة صوت العميل، جودة صوت Gemini، مشكلات التقطيع/الصمت/التداخل أو تأخر الدور، أخطاء التعرف على الكلام مع أمثلة مسموعة، أخطاء فهم المساعد أو المقاطعة، ثم تحسينات عملية مرتبة حسب الأولوية. اذكر درجة الثقة وما لا يمكن الجزم به. التسجيل الأول إن وجد هو مسار العميل والثاني صوت Gemini؛ المساران محفوظان منفصلين ومتزامنان زمنياً.
التفريغ النصي:
${transcript.ifBlank { "غير متاح" }}"""
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (audioPaths.isNotEmpty()) {
            val files = audioPaths.map(::File)
            require(files.all { it.isFile && it.length() > 44 }) { "ملف تسجيل صوتي غير موجود أو فارغ." }
            val totalBytes = files.sumOf { it.length() }
            require(totalBytes <= MAX_INLINE_AUDIO_BYTES) {
                "حجم التسجيل كبير للإرسال المباشر إلى Gemini؛ أعد التحليل من التفريغ النصي فقط أو قصّر المكالمة."
            }
            files.forEach { file ->
                val encoded = Base64.getEncoder().encodeToString(file.readBytes())
                parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", encoded)))
            }
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 8192))
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_TEXT_MODEL:generateContent")
            .header("x-goog-api-key", apiKey).post(body).build()
        return client.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("تعذر تحليل المكالمة (Gemini HTTP ${response.code}).")
            val responseParts = JSONObject(payload).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: error("لم يُرجع Gemini تقرير تحليل.")
            val result = (0 until responseParts.length()).mapNotNull { responseParts.optJSONObject(it)?.optString("text") }
                .joinToString("\n").trim()
            require(result.isNotBlank()) { "أعاد Gemini تقريراً فارغاً." }
            result.take(8_000)
        }
    }

    private companion object { const val MAX_INLINE_AUDIO_BYTES = 14L * 1024 * 1024 }
}
