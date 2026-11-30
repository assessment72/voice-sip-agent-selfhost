package io.github.sparkcyf.voicesipagent.app

internal enum class NextStepOutcome(val key: String, val label: String) {
    AGREED("agreed", "وافق على خطوة تالية"),
    DECLINED("declined", "رفض أو غير مهتم"),
    NO_ENGAGEMENT("none", "لم يتفاعل العميل"),
    UNCLEAR("unclear", "غير محسوم"),
}

internal data class CallAnalysis(
    val customerTurns: Int,
    val assistantTurns: Int,
    val assistantWordShare: Int?,
    val questionsAsked: Int,
    val discoveredTopics: List<String>,
    val objections: List<String>,
    val nextStep: NextStepOutcome,
    val issues: List<String>,
    /** Transparent 0-100 rubric: 5 criteria, 20 points each. Null when the customer never spoke. */
    val score: Int?,
    val scoreBreakdown: List<String>,
) {
    val qualified: Boolean get() = discoveredTopics.size >= 3
}

/**
 * Keyword-based, deterministic analysis of a stored transcript («العميل: …» / «Gemini: …» lines).
 * The signals are approximate indicators for a reviewer, not ground truth, and the screen says so.
 */
internal object CallQualityAnalyzer {
    private val TOPICS = linkedMapOf(
        "الكمية أو الاستهلاك" to Regex("لتر|طن|برميل|كمية|استهلاك|يومي|شهري|[0-9٠-٩]{2,}"),
        "النشاط" to Regex("مقاول|نقل|شحن|مصنع|محطة|مولد|معدات|مستشفى|مزرعة|مشروع|محاجر|تعدين"),
        "الموقع" to Regex("عدن|صنعاء|تعز|حضرموت|المكلا|الحديدة|مأرب|إب|لحج|أبين|شبوة|سيئون|ذمار|المهرة|موقع|مدينة"),
        "توقيت التوريد" to Regex("موعد|بداية|ابتداء|الأسبوع|الشهر|بكرة|غداً|قريب|فوراً|مطلوب من"),
        "التواصل المفضل" to Regex("واتساب|اتصال|رسالة|بريد|إيميل|ايميل|بعد الظهر|صباحاً|مساءً"),
    )
    private val OBJECTIONS = linkedMapOf(
        "السعر" to Regex("غالي|السعر|سعركم|أرخص|تكلفة"),
        "مورد حالي" to Regex("عندي مورد|عندنا مورد|متعاقد|مورد ثاني"),
        "الوقت" to Regex("مشغول|لاحقاً|بعدين|مو وقته|ليس الآن|مش وقته"),
        "عدم الاهتمام" to Regex("غير مهتم|مش مهتم|مو مهتم|ما أحتاج|لا نحتاج|لا أحتاج|لا تتصل"),
    )
    private val DECLINE = Regex("غير مهتم|مش مهتم|مو مهتم|لا تتصل|ما أحتاج|لا نحتاج|لا أحتاج|لا شكراً")
    private val AGREE = Regex("موافق|تمام|أيوه|ايوه|نعم|أرسل|ارسل|تواصلوا|تواصل معي|اتصل بي|عرض سعر|مناسب|ماشي|حسناً|طيب")
    private val PRICE_CLAIM = Regex("[0-9٠-٩]+\\s*(ريال|دولار|دولارا|\\$)")
    private val HEDGE = Regex("استرشادي|غير نهائي|تأكيد الإدارة|يحتاج تأكيد|نتحقق")

    fun lines(transcript: String): List<Pair<String, String>> =
        transcript.replace("\\n", "\n").lines().mapNotNull { raw ->
            val line = raw.trim()
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }.filter { (speaker, text) -> text.isNotEmpty() && (speaker == "العميل" || speaker == "Gemini") }

    private fun words(text: String) = text.split(Regex("\\s+")).count { it.isNotBlank() }

    fun analyze(transcript: String): CallAnalysis {
        val all = lines(transcript)
        val customer = all.filter { it.first == "العميل" }.map { it.second }
        val assistant = all.filter { it.first == "Gemini" }.map { it.second }
        val customerText = customer.joinToString(" ")
        val topics = TOPICS.filterValues { it.containsMatchIn(customerText) }.keys.toList()
        val objections = OBJECTIONS.filterValues { it.containsMatchIn(customerText) }.keys.toList()
        val cw = customer.sumOf(::words)
        val aw = assistant.sumOf(::words)
        val share = if (cw + aw > 0) Math.round(aw * 100.0 / (cw + aw)).toInt() else null
        val questions = assistant.sumOf { line -> line.count { it == '؟' || it == '?' } }

        val tail = customer.takeLast(3).joinToString(" ")
        val nextStep = when {
            customer.isEmpty() -> NextStepOutcome.NO_ENGAGEMENT
            DECLINE.containsMatchIn(tail) -> NextStepOutcome.DECLINED
            AGREE.containsMatchIn(tail) && assistant.any { Regex("فريق المبيعات|عرض سعر|متابعة|موعد").containsMatchIn(it) } -> NextStepOutcome.AGREED
            else -> NextStepOutcome.UNCLEAR
        }

        val issues = buildList {
            if (assistant.any { PRICE_CLAIM.containsMatchIn(it) && !HEDGE.containsMatchIn(it) })
                add("ذكر المساعد سعراً دون وصفه بأنه استرشادي يحتاج تأكيد الإدارة؛ راجع صحته.")
            if (assistant.size > 1 && assistant.groupingBy { it }.eachCount().any { it.value > 1 && words(it.key) >= 4 })
                add("كرر المساعد الجملة نفسها أكثر من مرة.")
            if (assistant.any { words(it) > 60 }) add("بعض ردود المساعد طويلة جداً لمكالمة هاتفية.")
            if (assistant.isNotEmpty() && questions == 0) add("لم يطرح المساعد أي سؤال لاكتشاف الاحتياج.")
            if (objections.isNotEmpty() && nextStep == NextStepOutcome.UNCLEAR && customer.size < 3) add("ظهر اعتراض والمكالمة قصيرة؛ ربما لم تُعالج بما يكفي.")
        }

        val breakdown = mutableListOf<String>()
        var score: Int? = null
        if (customer.isNotEmpty()) {
            var s = 0
            fun criterion(ok: Boolean, label: String) { if (ok) s += 20; breakdown += "${if (ok) "✓" else "✗"} $label" }
            criterion(customer.size >= 2, "تفاعل العميل (دورا كلام أو أكثر)")
            criterion(topics.size >= 3, "اكتشاف 3 محاور احتياج أو أكثر")
            val avgAssistantWords = if (assistant.isEmpty()) 0 else aw / assistant.size
            criterion(assistant.isNotEmpty() && avgAssistantWords <= 40, "ردود موجزة (حتى 40 كلمة في المتوسط)")
            criterion(issues.none { it.startsWith("ذكر المساعد سعراً") || it.startsWith("كرر") }, "بلا سعر غير موصوف أو تكرار")
            criterion(nextStep == NextStepOutcome.AGREED || nextStep == NextStepOutcome.DECLINED, "حُسمت الخطوة التالية باحترام")
            score = s
        }
        return CallAnalysis(customer.size, assistant.size, share, questions, topics, objections, nextStep, issues, score, breakdown)
    }
}

/** Memory entry written after each AI call so later calls know what happened and where it ended. */
internal object CallMemoryNote {
    fun build(endedAt: Long, cause: String, analysis: CallAnalysis, transcript: String): String = buildString {
        appendLine("نتيجة مكالمة $endedAt: $cause")
        if (analysis.customerTurns > 0) {
            appendLine("الخطوة التالية: ${analysis.nextStep.label}")
            if (analysis.discoveredTopics.isNotEmpty()) appendLine("ما ذكره العميل: ${analysis.discoveredTopics.joinToString("، ")}")
            if (analysis.objections.isNotEmpty()) appendLine("اعتراضات: ${analysis.objections.joinToString("، ")}")
            appendLine("(مؤشرات تقريبية آلية؛ تحقق من الحوار قبل اعتمادها)")
        }
        append(transcript)
    }
}
