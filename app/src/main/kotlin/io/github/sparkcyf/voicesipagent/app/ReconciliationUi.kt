package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Input rules for a manager's reconciliation note. The backend independently requires non-blank evidence. */
internal object ReconciliationEvidencePolicy {
    const val MIN_LENGTH = 10
    const val MAX_LENGTH = 500
    fun isValid(evidence: String): Boolean = evidence.trim().length in MIN_LENGTH..MAX_LENGTH
}

/**
 * Lists schedules quarantined as `needs_reconciliation` (a call/SMS whose outcome is unknown after an
 * interruption) and lets a person record the verified outcome. There is deliberately no "retry" button:
 * retrying an unverified call/SMS can duplicate it. The app has no login, so the recorded actor is the
 * local device operator; whoever holds the unlocked phone can resolve items.
 */
@Composable
internal fun ReconciliationPage(rt: GatewayRuntime) {
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<ScheduleReconciliationItem>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pair<ScheduleReconciliationItem, ScheduleReconciliationPolicy.Action>?>(null) }
    var evidence by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(rt, refresh) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { rt.scheduleReconciliationItems(20) } }
        items = result.getOrDefault(emptyList())
        error = result.exceptionOrNull()?.let { "تعذر تحميل المهام: ${it.javaClass.simpleName}" }.orEmpty()
        loading = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("مصالحة المهام", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        Text(
            "مهام اتصال أو SMS انقطع التطبيق أثناء تنفيذها ونتيجتها غير معروفة. لا تُعاد تلقائيًا. " +
                "تحقق من سجل المكالمات أو مزوّد الرسائل أولًا، ثم سجّل النتيجة مع ملاحظة التحقق. " +
                "لا يوجد زر إعادة محاولة عمدًا لتجنب تكرار المكالمة أو الرسالة.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (loading) CircularProgressIndicator()
        else if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        else if (items.isEmpty()) Text("لا توجد مهام تحتاج إلى مصالحة.")
        else {
            Text("${items.size} مهمة (يُعرض حتى 20)", style = MaterialTheme.typography.labelMedium)
            items.forEach { item ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "${if (item.type == ScheduleType.CALL) "اتصال" else "SMS"} | ${ConsentCenterModel.maskPhone(item.phone)} | المحاولات: ${item.attempts}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "الموعد: ${formatReconTime(item.runAt)} | المعرّف: ${item.id.take(8)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("السبب: ${item.error.ifBlank { "لا يوجد وصف محفوظ" }.take(180)}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !busy, onClick = { pending = item to ScheduleReconciliationPolicy.Action.MARK_COMPLETED; evidence = "" }) { Text("تمت فعلًا") }
                            OutlinedButton(enabled = !busy, onClick = { pending = item to ScheduleReconciliationPolicy.Action.MARK_FAILED; evidence = "" }) { Text("لم تتم") }
                        }
                    }
                }
            }
        }
    }

    pending?.let { (item, action) ->
        val completed = action == ScheduleReconciliationPolicy.Action.MARK_COMPLETED
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text(if (completed) "تأكيد: المهمة تمت فعلًا" else "تأكيد: المهمة لم تتم") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (completed) "ستُعتمد المهمة كمكتملة ولن تُنفَّذ مجددًا."
                        else "ستُعتمد المهمة كفاشلة ولن تُعاد تلقائيًا.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = evidence,
                        onValueChange = { if (it.length <= ReconciliationEvidencePolicy.MAX_LENGTH) evidence = it },
                        label = { Text("ملاحظة التحقق (10 أحرف على الأقل)") },
                        supportingText = { Text("مثال: ظهرت المكالمة في سجل الهاتف الساعة 14:05 بمدة 40 ثانية") },
                        minLines = 2,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && ReconciliationEvidencePolicy.isValid(evidence),
                    onClick = {
                        busy = true
                        val note = evidence.trim()
                        scope.launch {
                            val reply = suspendCoroutine<String> { cont ->
                                rt.resolveScheduleReconciliation(
                                    item.type, item.id,
                                    ScheduleReconciliationPolicy.Decision(action, RECONCILIATION_ACTOR, note),
                                ) { cont.resume(it) }
                            }
                            message = reply
                            pending = null
                            evidence = ""
                            busy = false
                            refresh++
                        }
                    },
                ) { Text("تأكيد وتسجيل") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { pending = null }) { Text("إلغاء") } },
        )
    }
}

private const val RECONCILIATION_ACTOR = "app:local-operator"

private fun formatReconTime(millis: Long): String =
    if (millis <= 0L) "—" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(millis))
