package io.github.sparkcyf.voicesipagent.app

/** Pure rules deciding who gets an automatic WhatsApp reply and when a person must take over. */
internal object WhatsAppRules {
    const val HANDOFF_PAUSE_MS = 12 * 60 * 60_000L
    const val HANDOFF_TEXT =
        "تم تحويل محادثتك إلى موظف العيادة وسيتواصل معك. في الحالات الطارئة توجه فوراً إلى أقرب قسم طوارئ أو اتصل بالإسعاف."

    // Same word lists as the clinic server (lib/whatsappAi.ts).
    private val HANDOFF = Regex(
        "طارئ|طوارئ|نزيف|ينزف|اغماء|اغمي|فقد الوعي|ضيق تنفس|ضيق في التنفس|(?:^|[\\s،.])[ول]?(?:ال)?حادث|الم شديد|emergency|bleeding|unconscious|accident|severe pain|" +
            "شكوى|اشتكي|غاضب|سيئ|complaint|refund|موظف|اكلم احد|اتكلم مع|التحدث مع|شخص حقيقي|human|real person",
    )

    private fun normalize(text: String) = text.lowercase()
        .replace(Regex("[ً-ْـ]"), "").replace(Regex("[أإآ]"), "ا")

    fun needsHuman(text: String) = HANDOFF.containsMatchIn(normalize(text))

    /** "HH:mm" to minutes after midnight, or null. */
    fun parseTime(value: String): Int? {
        val match = Regex("([01]?[0-9]|2[0-3]):([0-5][0-9])").matchEntire(value.trim()) ?: return null
        return match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
    }

    /**
     * [day] uses java.util.Calendar numbering (1 = Sunday). A closing time earlier than the opening
     * time means the shift runs past midnight and belongs to the day it started. Equal times mean all day.
     */
    fun isOpen(day: Int, minute: Int, open: String, close: String, closedDays: Set<Int>): Boolean {
        val from = parseTime(open) ?: return true
        val to = parseTime(close) ?: return true
        if (from == to) return day !in closedDays
        if (from < to) return day !in closedDays && minute in from until to
        if (minute >= from) return day !in closedDays
        val previous = if (day == 1) 7 else day - 1
        return minute < to && previous !in closedDays
    }

    /** Entries are contact names or numbers, one per line or comma separated. */
    fun isExcluded(sender: String, list: String): Boolean {
        fun digits(v: String) = v.filter { it.isDigit() }
        val isNumber = sender.none { it.isLetter() }
        return list.split('\n', ',', '،').map { it.trim() }.filter { it.isNotEmpty() }.any { entry ->
            if (entry.equals(sender.trim(), ignoreCase = true)) return@any true
            val a = digits(entry)
            val b = digits(sender)
            isNumber && entry.none { it.isLetter() } && a.length >= 7 && b.length >= 7 && (a.endsWith(b) || b.endsWith(a))
        }
    }
}
