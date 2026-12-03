package io.github.sparkcyf.voicesipagent.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Re-analyzes a saved transcript only; it never places or alters a telephone call. */
internal class GeminiCallReanalyzer(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .build(),
) {
    fun analyze(apiKey: String, transcript: String): String {
        require(apiKey.isNotBlank()) { "لم يتم إعداد مفتاح Gemini API." }
        require(transcript.isNotBlank()) { "لا يوجد تفريغ نصي محفوظ لهذه المكالمة لإعادة تحليله." }
        val prompt = """أنت محلل جودة مكالمات صوتية. حلل التفريغ المحفوظ التالي دون اختلاق معلومات.
حدد باختصار: (1) أخطاء أو مشكلات محتملة في الصوت/التعرف على الكلام مع اقتباس الدليل، وميّز بوضوح بين ما يظهر في النص وما لا يمكن الجزم به دون ملف صوت؛ (2) أخطاء المساعد في فهم العميل أو المقاطعة أو الاستجابة؛ (3) تحسينات عملية محددة للحوار؛ (4) تقييم جودة النص وثقتك. إذا كان التفريغ غير كافٍ، اذكر ذلك ولا تخمّن. أجب بالعربية بعناوين واضحة.

التفريغ:
$transcript"""
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(JSONObject().put("role", "user")
                .put("parts", org.json.JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 1200))
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
        val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).post(body).build()
        client.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("تعذر إعادة تحليل المكالمة (Gemini HTTP ${response.code}).")
            val json = JSONObject(payload)
            val parts = json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?: error("لم يُرجع Gemini تقرير تحليل.")
            val result = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optString("text") }
                .joinToString("\n").trim()
            require(result.isNotBlank()) { "أعاد Gemini تقريراً فارغاً." }
            result.take(8_000)
        }
    }
}
