package io.github.sparkcyf.voicesipagent.app

/** One entry of the voicemail key-press menu: pressing [digit] transfers the caller to [sipTarget]. */
data class VoicemailEmployee(val digit: Char, val name: String, val sipTarget: String)

/** Validation, storage format and spoken text for the voicemail menu. Pure, so it is unit-tested. */
internal object VoicemailMenu {
    const val MAX_EMPLOYEES = 9
    private const val FIELD = '\u001F'
    private const val RECORD = '\u001E'
    private val allowedDigits = "0123456789*#"
    private val targetChars = Regex("[^A-Za-z0-9+@._:\\-]")

    /** Cleans user input: valid unique keys, non-blank targets, bounded lengths, at most [MAX_EMPLOYEES]. */
    fun normalize(list: List<VoicemailEmployee>): List<VoicemailEmployee> {
        val seen = HashSet<Char>()
        val out = ArrayList<VoicemailEmployee>()
        for (e in list) {
            val target = e.sipTarget.trim().replace(targetChars, "").take(64)
            val name = e.name.filterNot { it == FIELD || it == RECORD || it.isISOControl() }.trim().take(40)
            if (e.digit !in allowedDigits || target.isEmpty() || name.isEmpty()) continue
            if (!seen.add(e.digit)) continue
            out += VoicemailEmployee(e.digit, name, target)
            if (out.size == MAX_EMPLOYEES) break
        }
        return out
    }

    fun encode(list: List<VoicemailEmployee>): String =
        normalize(list).joinToString(RECORD.toString()) { "${it.digit}$FIELD${it.name}$FIELD${it.sipTarget}" }

    fun decode(raw: String?): List<VoicemailEmployee> {
        if (raw.isNullOrEmpty()) return emptyList()
        return normalize(raw.split(RECORD).mapNotNull { rec ->
            val p = rec.split(FIELD)
            if (p.size == 3 && p[0].length == 1) VoicemailEmployee(p[0][0], p[1], p[2]) else null
        })
    }

    fun find(list: List<VoicemailEmployee>, digit: Char): VoicemailEmployee? = list.firstOrNull { it.digit == digit }

    private fun spokenDigit(d: Char) = when (d) {
        '0' -> "صفر"; '1' -> "واحد"; '2' -> "اثنين"; '3' -> "ثلاثة"; '4' -> "أربعة"
        '5' -> "خمسة"; '6' -> "ستة"; '7' -> "سبعة"; '8' -> "ثمانية"; '9' -> "تسعة"
        '*' -> "نجمة"; else -> "مربع"
    }

    /** Arabic announcement of the menu, or empty when there is nothing to offer. */
    fun announcement(list: List<VoicemailEmployee>): String =
        normalize(list).joinToString(" ") { "للتواصل مع ${it.name} اضغط ${spokenDigit(it.digit)}." }

    /** The text synthesised into the greeting file: the greeting, then the menu when it is enabled. */
    fun spokenGreeting(greeting: String, menuEnabled: Boolean, list: List<VoicemailEmployee>): String {
        val menu = if (menuEnabled) announcement(list) else ""
        return if (menu.isEmpty()) greeting else "$greeting $menu"
    }
}
