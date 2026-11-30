package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal data class OutreachRow(
    val id: String, val customerName: String, val stage: Int, val status: String,
    val runAt: Long, val needsReviewReason: String,
)

/** Display and input rules for the outreach screen; pure so they can be unit tested. */
internal object OutreachUiPolicy {
    const val FIRST_SEND_DELAY_MINUTES_MIN = 1
    const val FIRST_SEND_DELAY_MINUTES_MAX = 60 * 24 * 30

    fun statusLabel(status: String): String = when (status) {
        "scheduled" -> "مجدول"
        "running" -> "قيد الإرسال"
        "waiting_email" -> "بانتظار تأكيد البريد"
        "needs_review" -> "يحتاج مراجعة"
        "completed" -> "مكتمل"
        "cancelled" -> "موقوف"
        else -> status
    }

    fun canStop(status: String): Boolean = status in setOf("scheduled", "running", "waiting_email")

    /** Parses a whole-number field; returns null when empty, non-numeric or outside [range]. */
    fun parseInRange(text: String, range: IntRange): Int? = text.trim().toIntOrNull()?.takeIf { it in range }

    fun firstSendAt(now: Long, delayMinutes: Int): Long = now + delayMinutes * 60_000L
}

@Composable
internal fun OutreachPage(rt: GatewayRuntime) {
    var rows by remember { mutableStateOf(emptyList<OutreachRow>()) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(rt, refresh) {
        loading = true
        rows = try {
            suspendCancellableCoroutine { cont -> rt.loadOutreachRows { cont.resume(it) } }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        loading = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("التواصل التلقائي", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        Text(
            "عشر رسائل متتابعة عبر واتساب (للأرقام المرتبطة) والبريد (عند توفره)، بفاصل من 3 إلى 7 أيام بين كل مرحلة. يُعاد فحص الموافقة وقائمة عدم الاتصال قبل كل مرحلة. تُبدأ المتابعة من صفحة العميل.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
        WhatsAppTestCard(rt)
        if (loading) CircularProgressIndicator()
        else if (rows.isEmpty()) Text("لا توجد تسلسلات متابعة بعد.")
        else rows.forEach { row ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(row.customerName, style = MaterialTheme.typography.titleMedium)
                    Text("المرحلة ${row.stage} من ${CustomerOutreachTemplates.COUNT} | ${OutreachUiPolicy.statusLabel(row.status)}", style = MaterialTheme.typography.bodyMedium)
                    Text("الموعد التالي: ${ScheduleCommandParser.displayTime(row.runAt)}", style = MaterialTheme.typography.bodySmall)
                    if (row.needsReviewReason.isNotBlank()) Text(row.needsReviewReason.take(220), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (OutreachUiPolicy.canStop(row.status)) {
                        OutlinedButton(onClick = { rt.stopCustomerOutreach(row.id) { notice = it; refresh++ } }) { Text("إيقاف التسلسل") }
                    }
                }
            }
        }
    }
}

/** Starts the ten-stage sequence for one customer; the coordinator re-validates consent at start and per stage. */
@Composable
internal fun OutreachStartDialog(rt: GatewayRuntime, customer: VoicxCustomer, dismiss: () -> Unit, onResult: (String) -> Unit) {
    var minDays by remember { mutableStateOf("3") }
    var maxDays by remember { mutableStateOf("7") }
    var delayMinutes by remember { mutableStateOf("5") }
    var error by remember { mutableStateOf("") }
    val channels = buildList {
        if (customer.phoneHasWhatsApp && customer.whatsappContactConsent) add("واتساب")
        if (customer.emailContactConsent && (customer.workEmail.isNotBlank() || customer.personalEmail.isNotBlank())) add("البريد")
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("بدء المتابعة التلقائية") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (channels.isEmpty()) Text("لا توجد قناة مؤهلة: يلزم رقم مرتبط بواتساب مع موافقة، أو بريد مع موافقة. حدّث بيانات العميل وموافقاته أولاً.", color = MaterialTheme.colorScheme.error)
                else Text("القنوات المؤهلة: ${channels.joinToString(" + ")}")
                OutlinedTextField(minDays, { minDays = it.filter(Char::isDigit) }, label = { Text("أقل فاصل بالأيام (3 إلى 7)") }, singleLine = true)
                OutlinedTextField(maxDays, { maxDays = it.filter(Char::isDigit) }, label = { Text("أطول فاصل بالأيام (3 إلى 7)") }, singleLine = true)
                OutlinedTextField(delayMinutes, { delayMinutes = it.filter(Char::isDigit) }, label = { Text("إرسال الرسالة الأولى بعد (دقائق)") }, singleLine = true)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = channels.isNotEmpty(), onClick = {
                val min = OutreachUiPolicy.parseInRange(minDays, CustomerOutreachSequencePolicy.MIN_INTERVAL_DAYS..CustomerOutreachSequencePolicy.MAX_INTERVAL_DAYS)
                val max = OutreachUiPolicy.parseInRange(maxDays, CustomerOutreachSequencePolicy.MIN_INTERVAL_DAYS..CustomerOutreachSequencePolicy.MAX_INTERVAL_DAYS)
                val delay = OutreachUiPolicy.parseInRange(delayMinutes, OutreachUiPolicy.FIRST_SEND_DELAY_MINUTES_MIN..OutreachUiPolicy.FIRST_SEND_DELAY_MINUTES_MAX)
                when {
                    min == null || max == null -> error = "الفاصل يجب أن يكون بين 3 و7 أيام"
                    min > max -> error = "أقل فاصل يجب ألا يتجاوز أطول فاصل"
                    delay == null -> error = "مدة الانتظار غير صالحة"
                    else -> {
                        val firstAt = OutreachUiPolicy.firstSendAt(System.currentTimeMillis(), delay)
                        rt.startCustomerOutreach(customer.id.orEmpty(), firstAt, min, max) { onResult(it) }
                        dismiss()
                    }
                }
            }) { Text("بدء") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("إلغاء") } },
    )
}
