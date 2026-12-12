package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One line of the read-only audit timeline. Display text only; never carries raw phone numbers. */
internal data class AuditRow(val at: Long, val category: String, val actor: String, val summary: String)

internal object AuditTimeline {
    private fun typeLabel(type: String) = when (type) { "call" -> "اتصال"; "sms" -> "SMS"; else -> type.ifBlank { "—" } }

    fun fromReconciliation(docs: List<LocalDocument>): List<AuditRow> = docs.map { d ->
        AuditRow(
            at = d.long("createdAt"),
            category = "مصالحة",
            actor = d.text("actor").ifBlank { "—" },
            summary = "${typeLabel(d.text("scheduleType"))} ${d.text("scheduleId").take(8)}: " +
                "${d.text("previousStatus")} ← ${d.text("newStatus")} | الدليل: ${d.text("evidence").take(120)}",
        )
    }

    fun fromConsent(events: List<ConsentEventRow>): List<AuditRow> = events.map { e ->
        AuditRow(
            at = e.createdAt,
            category = "موافقة",
            actor = e.actor.ifBlank { "—" },
            summary = "${e.maskedPhone} | ${ConsentCenterModel.channelLabel(e.channel)} | " +
                "${if (e.granted) "موافقة" else "إلغاء"} | ${e.source}",
        )
    }

    /** Newest first, capped at [limit]. */
    fun merge(vararg lists: List<AuditRow>, limit: Int): List<AuditRow> =
        lists.flatMap { it }.sortedByDescending { it.at }.take(limit.coerceIn(1, 500))
}

@Composable
internal fun AuditLogPage(rt: GatewayRuntime) {
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var rows by remember { mutableStateOf<List<AuditRow>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(rt, refresh) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { rt.auditTimeline(100) } }
        rows = result.getOrDefault(emptyList())
        error = result.exceptionOrNull()?.let { "تعذر تحميل سجل التدقيق: ${it.javaClass.simpleName}" }.orEmpty()
        loading = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("سجل التدقيق", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        Text(
            "عرض للقراءة فقط لآخر 100 عملية حساسة: قرارات مصالحة المهام وتغييرات الموافقة. " +
                "لا يغطي بعد: تعديل العملاء، وإرسال الرسائل، وبدء المكالمات، والنسخ الاحتياطي والاستعادة. " +
                "أرقام الهواتف مخفية جزئيًا.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (loading) CircularProgressIndicator()
        else if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        else if (rows.isEmpty()) Text("لا توجد عمليات مسجلة بعد.")
        else rows.forEach { row ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${row.category} | ${formatAuditTime(row.at)} | ${row.actor}", style = MaterialTheme.typography.labelMedium)
                    Text(row.summary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun formatAuditTime(millis: Long): String =
    if (millis <= 0L) "—" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(millis))
