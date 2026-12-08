package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

internal enum class ScheduleKind(val label: String) { CALL("اتصال"), SMS("رسالة") }

internal enum class ScheduleBucket(val label: String) {
    OVERDUE("متأخرة"), TODAY("اليوم"), UPCOMING("القادمة"), DONE("المنتهية")
}

internal data class ScheduleItem(
    val id: String,
    val kind: ScheduleKind,
    val customerName: String,
    val phone: String,
    val runAt: Long,
    val status: String,
    val recurrence: String,
    val note: String,
    val bucket: ScheduleBucket,
    val message: String = "",
) {
    val cancellable: Boolean get() = bucket != ScheduleBucket.DONE && status != "running"
}

internal object SchedulesBoardModel {
    const val PAGE_SIZE = 20
    private val ACTIVE = setOf("pending", "queued", "running")

    fun statusLabel(status: String) = when (status) {
        "pending", "queued" -> "بانتظار التنفيذ"
        "running" -> "قيد التنفيذ"
        "sent" -> "أُرسلت"
        "completed", "done" -> "اكتملت"
        "cancelled" -> "ملغاة"
        "failed" -> "فشلت"
        "" -> "غير محددة"
        else -> status
    }

    fun recurrenceLabel(recurrence: String) = when (recurrence) {
        "daily" -> "يومي"; "weekly" -> "أسبوعي"; "monthly" -> "شهري"; "none", "" -> "مرة واحدة"; else -> recurrence
    }

    fun bucketOf(status: String, runAt: Long, nowMs: Long, zone: ZoneId): ScheduleBucket {
        if (status !in ACTIVE) return ScheduleBucket.DONE
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = Instant.ofEpochMilli(runAt).atZone(zone).toLocalDate()
        return when {
            runAt < nowMs -> ScheduleBucket.OVERDUE
            day == today -> ScheduleBucket.TODAY
            else -> ScheduleBucket.UPCOMING
        }
    }

    /** Active items first (overdue, today, upcoming; soonest first), then finished ones, newest first. */
    fun build(calls: List<CallSchedule>, sms: List<SmsSchedule>, customers: List<VoicxCustomer>, nowMs: Long, zone: ZoneId): List<ScheduleItem> {
        val byId = customers.filter { !it.id.isNullOrBlank() }.associateBy { it.id.orEmpty() }
        val byPhone = customers.associateBy { it.phone }
        fun name(customerId: String, phone: String) =
            (byId[customerId] ?: byPhone[phone])?.name.orEmpty().ifBlank { "عميل غير محفوظ" }
        val items = calls.map {
            ScheduleItem(it.id.orEmpty(), ScheduleKind.CALL, name(it.customerId, it.phone), it.phone, it.runAt, it.status, it.recurrence, it.note, bucketOf(it.status, it.runAt, nowMs, zone))
        } + sms.map {
            ScheduleItem(it.id.orEmpty(), ScheduleKind.SMS, name(it.customerId, it.phone), it.phone, it.runAt, it.status, it.recurrence, it.note, bucketOf(it.status, it.runAt, nowMs, zone), it.message)
        }
        val order = ScheduleBucket.values().associateWith { it.ordinal }
        return items.sortedWith(
            compareBy<ScheduleItem> { order.getValue(it.bucket) }
                .thenBy { if (it.bucket == ScheduleBucket.DONE) -it.runAt else it.runAt },
        )
    }

    /** [bucket] null means all active appointments (everything except finished ones). */
    fun filter(items: List<ScheduleItem>, bucket: ScheduleBucket?): List<ScheduleItem> =
        items.filter { if (bucket == null) it.bucket != ScheduleBucket.DONE else it.bucket == bucket }

    fun counts(items: List<ScheduleItem>): Map<ScheduleBucket, Int> =
        ScheduleBucket.values().associateWith { b -> items.count { it.bucket == b } }
}

@Composable
internal fun SchedulesBoard(rt: GatewayRuntime, refreshKey: Int, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<ScheduleItem>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<ScheduleBucket?>(null) }
    var pendingCancel by remember { mutableStateOf<ScheduleItem?>(null) }
    var pendingEdit by remember { mutableStateOf<ScheduleItem?>(null) }
    var editRunAt by remember { mutableStateOf<Long?>(null) }
    var editMessage by remember { mutableStateOf("") }
    var editNote by remember { mutableStateOf("") }
    var savingEdit by remember { mutableStateOf(false) }
    var limit by remember(filter) { mutableIntStateOf(SchedulesBoardModel.PAGE_SIZE) }
    LaunchedEffect(rt, refresh, refreshKey) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { rt.scheduleBoard() } }
        items = result.getOrDefault(emptyList())
        error = result.exceptionOrNull()?.let { "تعذر تحميل المواعيد: ${it.javaClass.simpleName}" }.orEmpty()
        loading = false
    }
    val counts = SchedulesBoardModel.counts(items)
    // Default view shows only active appointments; finished ones live under their own chip so they do not bury the list.
    val matching = SchedulesBoardModel.filter(items, filter)
    val visible = matching.take(limit)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("النشطة (${items.count { it.bucket != ScheduleBucket.DONE }})") })
            ScheduleBucket.values().forEach { b ->
                FilterChip(selected = filter == b, onClick = { filter = b }, label = { Text("${b.label} (${counts[b] ?: 0})") })
            }
        }
        OutlinedButton(onClick = { refresh++ }) { Text("تحديث القائمة") }
        if (loading) CircularProgressIndicator()
        else if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        else if (visible.isEmpty()) Text(if (items.isEmpty()) "لا توجد بيانات" else "لا توجد مواعيد في هذا التصنيف. المنتهية تظهر تحت «المنتهية».")
        else visible.forEach { item ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${item.kind.label} · ${item.customerName}", style = MaterialTheme.typography.titleSmall)
                    Text("${item.phone} | ${ScheduleCommandParser.displayTime(item.runAt)}", style = MaterialTheme.typography.bodySmall)
                    Text("${item.bucket.label} · ${SchedulesBoardModel.statusLabel(item.status)} · ${SchedulesBoardModel.recurrenceLabel(item.recurrence)}", style = MaterialTheme.typography.bodySmall)
                    if (item.note.isNotBlank()) Text(ScheduleCommandParser.compactScheduleText(item.note), style = MaterialTheme.typography.bodySmall)
                    if (item.kind == ScheduleKind.SMS && item.message.isNotBlank()) Text("الرسالة: ${ScheduleCommandParser.compactScheduleText(item.message, 180)}", style = MaterialTheme.typography.bodySmall)
                    if (item.cancellable) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                pendingEdit = item
                                editRunAt = item.runAt
                                editMessage = item.message
                                editNote = item.note
                            }) { Text("تعديل الموعد") }
                            TextButton(onClick = { pendingCancel = item }) { Text("إلغاء الموعد") }
                        }
                    }
                }
            }
        }
        if (matching.size > visible.size) {
            OutlinedButton(onClick = { limit += SchedulesBoardModel.PAGE_SIZE }) { Text("عرض المزيد (${matching.size - visible.size})") }
        }
    }
    pendingCancel?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingCancel = null },
            title = { Text("إلغاء الموعد؟") },
            text = { Text("سيُلغى موعد ${item.kind.label} لـ ${item.customerName}. لا يمكن التراجع من هذه الشاشة.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingCancel = null
                    val done: (Boolean) -> Unit = { ok -> onMessage(if (ok) "تم إلغاء الموعد." else "لم يتم العثور على موعد قابل للإلغاء."); refresh++ }
                    if (item.kind == ScheduleKind.CALL) rt.cancelCallSchedule(item.id, done) else rt.cancelSmsSchedule(item.id, done)
                }) { Text("نعم، ألغِ") }
            },
            dismissButton = { TextButton(onClick = { pendingCancel = null }) { Text("رجوع") } },
        )
    }
    pendingEdit?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!savingEdit) pendingEdit = null },
            title = { Text("تعديل ${item.kind.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { editRunAt = it } }) {
                        Text("الموعد: ${phaseTwoDateLabel(editRunAt)}")
                    }
                    if (item.kind == ScheduleKind.SMS) {
                        OutlinedTextField(editMessage, { editMessage = it }, label = { Text("نص الرسالة") }, minLines = 3)
                    }
                    OutlinedTextField(editNote, { editNote = it }, label = { Text("ملاحظة") }, minLines = 2)
                }
            },
            confirmButton = {
                TextButton(enabled = !savingEdit && editRunAt != null && (item.kind != ScheduleKind.SMS || editMessage.isNotBlank()), onClick = {
                    val at = editRunAt ?: return@TextButton
                    savingEdit = true
                    val done: (String) -> Unit = { result ->
                        savingEdit = false
                        pendingEdit = null
                        onMessage(result)
                        refresh++
                    }
                    if (item.kind == ScheduleKind.CALL) rt.editCallSchedule(item.id, at, editNote, done)
                    else rt.editSmsSchedule(item.id, at, editMessage, editNote, done)
                }) { Text(if (savingEdit) "جارٍ الحفظ…" else "حفظ التعديل") }
            },
            dismissButton = { TextButton(enabled = !savingEdit, onClick = { pendingEdit = null }) { Text("إلغاء") } },
        )
    }
}
