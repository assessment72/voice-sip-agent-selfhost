package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** One knowledge-base article: a short title and its body text. */
internal data class KnowledgeEntry(val title: String, val content: String)

/**
 * Plain-text knowledge base the manager edits as one document. Articles are separated by a line
 * containing only `---`; the first line of each article is its title, the rest is the content.
 */
internal object KnowledgeBase {
    const val TOOL_NAME = "search_knowledge"
    const val MAX_TEXT_CHARS = 60_000
    private const val MAX_RESULTS = 3
    private const val MAX_RESULT_CHARS = 1_200
    private val separator = Regex("(?m)^\\s*---+\\s*$")
    private val tokenSplit = Regex("[^\\p{L}\\p{N}]+")

    fun parse(text: String): List<KnowledgeEntry> = text.split(separator).mapNotNull { block ->
        val lines = block.trim().lines()
        val title = lines.firstOrNull()?.trim().orEmpty()
        val content = lines.drop(1).joinToString("\n").trim()
        if (title.isEmpty() || content.isEmpty()) null else KnowledgeEntry(title, content)
    }

    /** Folds Arabic spelling variants and strips diacritics so "الأسعار" matches "اسعار". */
    internal fun normalize(text: String): String {
        val folded = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
            .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
        return folded
    }

    private fun tokens(text: String): List<String> = normalize(text).split(tokenSplit)
        .map { it.removePrefix("ال") }
        .filter { it.length >= 2 }

    /** Ranks entries by weighted token overlap; title hits count triple. Returns best matches first. */
    fun search(entries: List<KnowledgeEntry>, query: String, limit: Int = MAX_RESULTS): List<KnowledgeEntry> {
        val wanted = tokens(query).toSet()
        if (wanted.isEmpty()) return emptyList()
        return entries.map { entry ->
            val title = tokens(entry.title).toSet()
            val body = tokens(entry.content).toSet()
            val score = wanted.sumOf { word ->
                when {
                    word in title -> 3
                    word in body -> 1
                    else -> 0
                }.toInt()
            }
            entry to score
        }.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /** Builds the JSON the model receives as the tool result. The model must answer only from it. */
    fun toolResult(entries: List<KnowledgeEntry>, query: String): JSONObject {
        val found = search(entries, query)
        val result = JSONObject()
        if (found.isEmpty()) {
            return result.put("found", false)
                .put("note", "لا توجد معلومة مسجلة عن هذا السؤال. لا تخمّن؛ قل للعميل إنك ستتحقق مع الإدارة.")
        }
        val array = org.json.JSONArray()
        found.forEach {
            array.put(JSONObject().put("title", it.title).put("content", it.content.take(MAX_RESULT_CHARS)))
        }
        return result.put("found", true).put("articles", array)
    }
}

/** Persists the knowledge-base document locally (private SharedPreferences). */
internal class KnowledgeBaseStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("knowledge_base", Context.MODE_PRIVATE)

    fun text(): String = prefs.getString(KEY_TEXT, "").orEmpty()

    fun save(text: String): Int {
        val clean = text.take(KnowledgeBase.MAX_TEXT_CHARS)
        check(prefs.edit().putString(KEY_TEXT, clean).commit()) { "تعذر حفظ قاعدة المعرفة" }
        return KnowledgeBase.parse(clean).size
    }

    fun entries(): List<KnowledgeEntry> = KnowledgeBase.parse(text())

    /** Handles the model's tool call; the query comes from the live caller conversation. */
    fun answer(query: String): JSONObject = KnowledgeBase.toolResult(entries(), query.take(300))

    private companion object { const val KEY_TEXT = "document" }
}
