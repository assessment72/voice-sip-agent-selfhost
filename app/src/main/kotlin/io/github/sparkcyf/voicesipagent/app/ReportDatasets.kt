package io.github.sparkcyf.voicesipagent.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Builds report datasets from stored documents. Missing optional fields stay empty; nothing is invented. */
internal object ReportDatasets {
    private fun date(ms: Long): String =
        if (ms <= 0L) "" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    private fun hasEmail(c: VoicxCustomer) = c.personalEmail.isNotBlank() || c.workEmail.isNotBlank()

    private fun search(vararg parts: String) = parts.joinToString(" ").lowercase()

    fun calls(docs: List<LocalDocument>): ReportDataset = ReportDataset(
        id = "calls", title = "المكالمات",
        headers = listOf("التاريخ", "الاسم", "الهاتف", "الشركة", "الاتجاه", "النتيجة", "المدة (ثانية)", "جولات الحوار"),
        metrics = listOf(
            ReportMetricDef("total", "إجمالي المكالمات", null),
            ReportMetricDef("ok", "اكتملت بنجاح", "ok"),
            ReportMetricDef("failed", "فشلت أو انقطعت", "failed"),
            ReportMetricDef("talked", "جرى فيها حوار", "talked"),
            ReportMetricDef("incoming", "واردة", "incoming"),
            ReportMetricDef("outgoing", "صادرة", "outgoing"),
            ReportMetricDef("campaign", "ضمن حملة", "campaign"),
            ReportMetricDef("qualified", "عملاء مؤهلون مبدئياً", "qualified"),
            ReportMetricDef("nextstep", "اتفقوا على خطوة تالية", "nextstep"),
        ),
        rows = docs.map { d ->
            val at = d.long("startedAt").takeIf { it > 0 } ?: d.long("createdAt")
            val cause = d.text("cause")
            val direction = d.text("direction")
            val seconds = if (d.long("endedAt") > d.long("startedAt") && d.long("startedAt") > 0) (d.long("endedAt") - d.long("startedAt")) / 1000 else 0L
            ReportRow(
                at = at,
                cells = listOf(
                    date(at), d.text("name"), d.text("phone"), d.text("company"),
                    when (direction) { "incoming" -> "واردة"; "outgoing" -> "صادرة"; else -> "غير محدد" },
                    cause.ifBlank { "غير محدد" }, seconds.toString(), d.int("turnCount").toString(),
                ),
                flags = buildSet {
                    if (cause == "NORMAL") add("ok") else if (cause.isNotBlank()) add("failed")
                    if (d.int("turnCount") > 0) add("talked")
                    if (direction == "incoming") add("incoming")
                    if (direction == "outgoing") add("outgoing")
                    if (d.text("campaignId").isNotBlank()) add("campaign")
                    if (d.int("qualifiedTopics") >= 3) add("qualified")
                    if (d.text("nextStep") == "agreed") add("nextstep")
                },
                searchText = search(d.text("name"), d.text("phone"), d.text("company")),
                campaignId = d.text("campaignId"),
            )
        },
    )

    fun customers(docs: List<VoicxCustomer>): ReportDataset = ReportDataset(
        id = "customers", title = "العملاء",
        headers = listOf("تاريخ الإضافة", "الاسم", "الهاتف", "الشركة", "الوظيفة", "واتساب", "بريد إلكتروني"),
        metrics = listOf(
            ReportMetricDef("new", "عملاء جدد", null),
            ReportMetricDef("whatsapp", "بواتساب", "whatsapp"),
            ReportMetricDef("email", "لديهم بريد", "email"),
        ),
        rows = docs.map { c ->
            ReportRow(
                at = c.createdAt,
                cells = listOf(date(c.createdAt), c.name, c.phone, c.company, c.role, if (c.phoneHasWhatsApp) "نعم" else "لا", if (hasEmail(c)) "نعم" else "لا"),
                flags = buildSet { if (c.phoneHasWhatsApp) add("whatsapp"); if (hasEmail(c)) add("email") },
                searchText = search(c.name, c.phone, c.company),
            )
        },
    )

    fun messages(docs: List<LocalDocument>): ReportDataset = ReportDataset(
        id = "messages", title = "الرسائل",
        headers = listOf("التاريخ", "الهاتف", "القناة", "الاتجاه"),
        metrics = listOf(
            ReportMetricDef("total", "إجمالي الرسائل", null),
            ReportMetricDef("outbound", "صادرة", "outbound"),
            ReportMetricDef("inbound", "واردة", "inbound"),
        ),
        rows = docs.map { d ->
            val at = d.long("createdAt").takeIf { it > 0 } ?: d.long("receivedAt")
            ReportRow(
                at = at,
                cells = listOf(date(at), d.text("phone"), d.text("channel").ifBlank { "sms" }, if (d.text("direction") == "inbound") "واردة" else "صادرة"),
                flags = setOf(if (d.text("direction") == "inbound") "inbound" else "outbound"),
                searchText = search(d.text("phone")),
            )
        },
    )

    fun campaigns(customerDocs: List<LocalDocument>, campaignNames: Map<String, String>): ReportDataset = ReportDataset(
        id = "campaigns", title = "الحملات",
        headers = listOf("التاريخ", "الحملة", "الهاتف", "الحالة", "المحاولات"),
        metrics = listOf(
            ReportMetricDef("total", "عملاء الحملات", null),
            ReportMetricDef("done", "اكتملت", "done"),
            ReportMetricDef("cancelled", "ملغاة", "cancelled"),
            ReportMetricDef("active", "قيد التنفيذ", "active"),
        ),
        rows = customerDocs.map { d ->
            val at = d.long("updatedAt").takeIf { it > 0 } ?: d.long("createdAt")
            val status = d.text("status")
            ReportRow(
                at = at,
                cells = listOf(date(at), campaignNames[d.text("campaignId")].orEmpty().ifBlank { d.text("campaignId") }, d.text("phone"), status, d.int("attempts").toString()),
                flags = buildSet {
                    when (status) {
                        "completed", "done", "called", "sms_sent" -> add("done")
                        "cancelled" -> add("cancelled")
                        "queued", "call_scheduled", "sms_scheduled", "follow_up" -> add("active")
                    }
                },
                searchText = search(d.text("phone"), campaignNames[d.text("campaignId")].orEmpty()),
                campaignId = d.text("campaignId"),
            )
        },
    )

    fun quotes(docs: List<LocalDocument>): ReportDataset = ReportDataset(
        id = "quotes", title = "عروض الأسعار",
        headers = listOf("التاريخ", "الرقم", "العميل", "الشركة", "المنتج", "الكمية", "الإجمالي", "العملة", "الحالة"),
        metrics = listOf(
            ReportMetricDef("total", "إجمالي العروض", null),
            ReportMetricDef("draft", "مسودات", "draft"),
        ),
        rows = docs.map { d ->
            val at = d.long("createdAt")
            ReportRow(
                at = at,
                cells = listOf(
                    date(at), d.text("number"), d.text("customerName"), d.text("company"), d.text("product"),
                    d.data.opt("quantity")?.toString().orEmpty(), d.data.opt("total")?.toString().orEmpty(),
                    d.text("currency"), d.text("status"),
                ),
                flags = setOf(d.text("status")).filter { it.isNotBlank() }.toSet(),
                searchText = search(d.text("customerName"), d.text("customerPhone"), d.text("company"), d.text("number")),
            )
        },
    )
}
