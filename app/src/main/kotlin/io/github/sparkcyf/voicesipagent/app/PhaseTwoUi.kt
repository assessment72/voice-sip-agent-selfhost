package io.github.sparkcyf.voicesipagent.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Date and time are selected in the device's local time zone; stored as epoch milliseconds. */
internal fun choosePhaseTwoDateTime(context: Context, onSelected: (Long) -> Unit) {
    val now = Calendar.getInstance()
    DatePickerDialog(context, { _, year, month, day ->
        val chosen = Calendar.getInstance().apply {
            set(Calendar.YEAR, year); set(Calendar.MONTH, month); set(Calendar.DAY_OF_MONTH, day)
        }
        TimePickerDialog(context, { _, hour, minute ->
            chosen.set(Calendar.HOUR_OF_DAY, hour)
            chosen.set(Calendar.MINUTE, minute)
            chosen.set(Calendar.SECOND, 0)
            chosen.set(Calendar.MILLISECOND, 0)
            onSelected(chosen.timeInMillis)
        }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
    }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
}

internal fun phaseTwoDateLabel(value: Long?): String =
    value?.takeIf { it > 0L }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        ?: "لم يُحدد موعد"

@Composable
private fun CustomerPicker(rt: GatewayRuntime, onPicked: (VoicxCustomer) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var customers by remember { mutableStateOf(emptyList<VoicxCustomer>()) }
    LaunchedEffect(rt) {
        customers = kotlinx.coroutines.withContext(Dispatchers.IO) { rt.localDatabaseCustomerOptions(100, 0) }
    }
    OutlinedButton(onClick = { open = true }, enabled = customers.isNotEmpty()) {
        Text(if (customers.isEmpty()) "لا يوجد عملاء متاحون" else "اختيار عميل من القائمة")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("اختيار العميل") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                customers.forEach { customer ->
                    TextButton(onClick = { onPicked(customer); open = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("${customer.name.ifBlank { "دون اسم" }} — ${customer.phone}")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("إلغاء") } }
    )
}

@Composable
internal fun PhaseTwoContent(rt: GatewayRuntime, page: PhaseOnePage) {
    when (page) {
        PhaseOnePage.GEMINI -> GeminiManagementPage(rt)
        PhaseOnePage.SCHEDULES -> SchedulesManagementPage(rt)
        PhaseOnePage.FOLLOWUPS -> FollowupsManagementPage(rt)
        PhaseOnePage.MESSAGES -> MessagesManagementPage(rt)
        else -> Unit
    }
}

@Composable
private fun PhaseTwoCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun GeminiManagementPage(rt: GatewayRuntime) {
    val scope = rememberCoroutineScope()
    val settings by rt.settingsFlow.collectAsState()
    var apiKey by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var model by remember(settings.geminiModel) { mutableStateOf(settings.geminiModel) }
    var speechRate by remember(settings.geminiSpeechRate) { mutableStateOf(settings.geminiSpeechRate) }
    var autoSpeechRate by remember(settings.geminiAutoSpeechRate) { mutableStateOf(settings.geminiAutoSpeechRate) }
    var result by remember { mutableStateOf("") }
    var firstInstruction by remember { mutableStateOf("") }
    var reminderInstruction by remember { mutableStateOf("") }
    var busyInstruction by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        rt.loadCallInstructionTemplates { templates ->
            firstInstruction = templates["first"].orEmpty()
            reminderInstruction = templates["reminder"].orEmpty()
            busyInstruction = templates["busy_retry"].orEmpty()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("إعداد اتصال Gemini Live") {
            OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("مفتاح Gemini API") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("اسم النموذج") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سرعة الصوت تلقائية")
                Switch(checked = autoSpeechRate, onCheckedChange = { autoSpeechRate = it })
            }
            if (autoSpeechRate) {
                Text("تبدأ عند 1.00×، وتتسارع تدريجيًا حتى 1.15× فقط عند تراكم صوت الخرج، ثم تعود إلى الطبيعي لتقليل التأخير.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("سرعة الصوت يدويًا: ${"%.2f".format(speechRate)}×")
                Slider(value = speechRate, onValueChange = { speechRate = it }, valueRange = 0.8f..1.25f)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (busy) return@Button
                    busy = true
                    rt.updateGeminiSettings(apiKey, model, speechRate, autoSpeechRate)
                    result = "تم إرسال إعدادات Gemini للحفظ."
                    busy = false
                }, enabled = !busy) { Text("حفظ الإعدادات") }
                OutlinedButton(onClick = { if (!busy) rt.checkAiConnection { value -> scope.launch(Dispatchers.Main) { result = value } } }, enabled = !busy) { Text("اختبار الاتصال") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("الرد الآلي على المكالمات الواردة")
                Switch(checked = settings.aiAutoAnswer, onCheckedChange = { enabled -> rt.setAiAutoAnswer(enabled) { value -> scope.launch(Dispatchers.Main) { result = value } } })
            }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("تعليمات المكالمات") {
            OutlinedTextField(firstInstruction, { firstInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات المكالمة الأولى") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("first", firstInstruction) { value -> scope.launch(Dispatchers.Main) { result = value } } }) { Text("حفظ تعليمات المكالمة الأولى") }
            OutlinedTextField(reminderInstruction, { reminderInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات التذكير") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("reminder", reminderInstruction) { value -> scope.launch(Dispatchers.Main) { result = value } } }) { Text("حفظ تعليمات التذكير") }
            OutlinedTextField(busyInstruction, { busyInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات إعادة الاتصال عند الانشغال") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("busy_retry", busyInstruction) { value -> scope.launch(Dispatchers.Main) { result = value } } }) { Text("حفظ تعليمات إعادة الاتصال") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SchedulesManagementPage(rt: GatewayRuntime) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var customerId by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var recurrence by remember { mutableStateOf("none") }
    var runAt by remember { mutableStateOf<Long?>(null) }
    var recurrenceUntil by remember { mutableStateOf<Long?>(null) }
    var boardRefresh by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("جدولة اتصال") {
            CustomerPicker(rt) { customerId = it.id.orEmpty(); phone = it.phone }
            OutlinedTextField(customerId, { customerId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف العميل") }, singleLine = true)
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("ملاحظة وتعليمات الاتصال") })
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { runAt = it } }) { Text("موعد الاتصال: ${phaseTwoDateLabel(runAt)}") }
            Text("التكرار", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("none" to "مرة واحدة", "daily" to "يومي", "weekly" to "أسبوعي", "monthly" to "شهري").forEach { (value, label) ->
                    FilterChip(selected = recurrence == value, onClick = { recurrence = value; if (value == "none") recurrenceUntil = null }, label = { Text(label) })
                }
            }
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { recurrenceUntil = it } }) { Text("انتهاء التكرار: ${phaseTwoDateLabel(recurrenceUntil)}") }
            Button(onClick = {
                val at = runAt
                if (at == null) result = "حدد موعد الاتصال أولاً."
                else if (recurrence !in setOf("none", "daily", "weekly", "monthly", "يومي", "أسبوعي", "شهري")) result = "اختر تكراراً صحيحاً."
                else if (recurrence == "none" && recurrenceUntil != null) result = "لا يمكن تحديد انتهاء التكرار بدون تكرار."
                else rt.saveManualCallSchedule(customerId, phone, at, note, recurrence, recurrenceUntil) { value -> scope.launch(Dispatchers.Main) { result = value; boardRefresh++ } }
            }) { Text("حفظ الموعد") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("المواعيد المسجلة") {
            SchedulesBoard(rt, boardRefresh) { result = it }
        }
    }
}

@Composable
private fun FollowupsManagementPage(rt: GatewayRuntime) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var phone by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var callAt by remember { mutableStateOf<Long?>(null) }
    var smsAt by remember { mutableStateOf<Long?>(null) }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("إنشاء متابعة لعميل") {
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم هاتف العميل") }, singleLine = true)
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("سبب المتابعة / ملاحظات") }, minLines = 2)
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { callAt = it } }) { Text("موعد الاتصال: ${phaseTwoDateLabel(callAt)}") }
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { smsAt = it } }) { Text("موعد الرسالة: ${phaseTwoDateLabel(smsAt)}") }
            Button(onClick = {
                if (phone.isBlank() || (callAt == null && smsAt == null)) result = "أدخل رقم العميل وحدد موعد اتصال أو رسالة على الأقل."
                else rt.followUp(phone, callAt, smsAt, note) { value -> scope.launch(Dispatchers.Main) { result = value } }
            }) { Text("حفظ المتابعة") }
            OutlinedButton(onClick = {
                if (phone.isBlank()) result = "أدخل رقم العميل أولاً."
                else rt.markInterested(phone, note) { value -> scope.launch(Dispatchers.Main) { result = value } }
            }) { Text("العميل مهتم — تحويل للإدارة وإيقاف التذكيرات") }
            OutlinedButton(onClick = {
                if (phone.isBlank()) result = "أدخل رقم العميل أولاً."
                else rt.pauseCustomer(phone, note.ifBlank { "إيقاف يدوي من التطبيق" }) { value -> scope.launch(Dispatchers.Main) { result = value } }
            }) { Text("إيقاف تذكيرات العميل") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("قواعد المتابعة") {
            Text("تُحفظ المتابعة على عضوية العميل في أحدث حملة. عند تحويل العميل إلى مهتم، تُوقف التذكيرات ويُسجل طلب الإدارة. لا تُرسل أي رسالة من هذه الصفحة مباشرة.")
        }
    }
}

@Composable
private fun MessagesManagementPage(rt: GatewayRuntime) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var inboxRefresh by remember { mutableIntStateOf(0) }
    var recentMessages by remember { mutableStateOf(emptyList<CustomerMessageEntry>()) }
    var inboxLoading by remember { mutableStateOf(true) }
    var inboxSearch by remember { mutableStateOf("") }
    var inboxDirection by remember { mutableStateOf("all") }
    var replyTarget by remember { mutableStateOf<CustomerMessageEntry?>(null) }
    var replyDraft by remember { mutableStateOf("") }
    var replyResult by remember { mutableStateOf("") }
    var replying by remember { mutableStateOf(false) }
    LaunchedEffect(rt, inboxRefresh) {
        inboxLoading = true
        recentMessages = withContext(Dispatchers.IO) { rt.localRecentMessages(200) }
        inboxLoading = false
    }
    var phone by remember { mutableStateOf("") }
    var customerId by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var runAt by remember { mutableStateOf<Long?>(null) }
    var sequenceAt by remember { mutableStateOf<Long?>(null) }
    var sequenceReport by remember { mutableStateOf("اضغط تحديث لعرض تسلسلات الرسائل.") }
    var cancelSmsId by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    val filteredMessages = recentMessages.filter { item ->
        val matchesDirection = inboxDirection == "all" || item.direction == inboxDirection
        val needle = inboxSearch.trim().lowercase()
        val matchesSearch = needle.isBlank() || listOf(item.customerName, item.phone, item.body)
            .any { it.lowercase().contains(needle) }
        matchesDirection && matchesSearch
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("صندوق الرسائل") {
            Text("يعرض آخر رسائل SMS الواردة والصادرة المحفوظة على هذا الجهاز. الرد يمر عبر فحص موافقة العميل.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(inboxSearch, { inboxSearch = it }, Modifier.fillMaxWidth(), label = { Text("بحث بالاسم أو الرقم أو النص") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = inboxDirection == "all", onClick = { inboxDirection = "all" }, label = { Text("الكل") })
                FilterChip(selected = inboxDirection == "inbound", onClick = { inboxDirection = "inbound" }, label = { Text("واردة") })
                FilterChip(selected = inboxDirection == "outbound", onClick = { inboxDirection = "outbound" }, label = { Text("صادرة") })
                OutlinedButton(onClick = { inboxRefresh++ }, enabled = !inboxLoading) { Text("تحديث") }
            }
            if (inboxLoading) Text("جارٍ تحميل الرسائل…")
            else if (filteredMessages.isEmpty()) Text(if (recentMessages.isEmpty()) "لا توجد رسائل محفوظة بعد." else "لا توجد رسائل تطابق البحث.")
            else filteredMessages.take(50).forEach { item ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${item.customerName.ifBlank { "عميل غير محفوظ" }} · ${item.phone}", style = MaterialTheme.typography.titleSmall)
                        Text("${if (item.direction == "inbound") "واردة" else "صادرة"} · ${item.channel.uppercase()} · ${item.timeLabel}", style = MaterialTheme.typography.bodySmall)
                        Text(item.body)
                        if (item.direction == "inbound" && item.channel == "sms" && item.phone.isNotBlank()) {
                            TextButton(onClick = { replyTarget = item; replyDraft = ""; replyResult = "" }) { Text("رد عبر SMS") }
                        }
                    }
                }
            }
            if (filteredMessages.size > 50) Text("تُعرض أحدث 50 رسالة من أصل ${filteredMessages.size} نتيجة.", style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("جدولة رسالة SMS") {
            CustomerPicker(rt) { customerId = it.id.orEmpty(); phone = it.phone }
            OutlinedTextField(customerId, { customerId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف العميل") }, singleLine = true)
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
            OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), label = { Text("نص الرسالة") }, minLines = 3)
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("ملاحظة") })
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { runAt = it } }) { Text("موعد الإرسال: ${phaseTwoDateLabel(runAt)}") }
            Button(onClick = {
                val at = runAt
                if (customerId.isBlank() || phone.isBlank() || message.isBlank() || at == null) result = "أكمل بيانات العميل والرسالة وحدد الموعد."
                else if (at <= System.currentTimeMillis()) result = "موعد الإرسال يجب أن يكون في المستقبل."
                else rt.saveSmsSchedule(SmsSchedule(customerId = customerId, phone = phone, runAt = at, message = message, note = note)) { value -> scope.launch(Dispatchers.Main) { result = value } }
            }) { Text("حفظ رسالة مجدولة") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("تسلسل ثلاث رسائل بمساعدة Gemini") {
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم العميل المسجل") }, singleLine = true)
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { sequenceAt = it } }) { Text("موعد الرسالة الأولى: ${phaseTwoDateLabel(sequenceAt)}") }
            Button(onClick = {
                val at = sequenceAt
                if (phone.isBlank() || at == null) result = "أدخل رقم العميل وحدد موعد الرسالة الأولى."
                else rt.prepareCustomerSmsSequence(phone, at) { value -> scope.launch(Dispatchers.Main) { result = value; rt.listCustomerSmsSequences { reportValue -> scope.launch(Dispatchers.Main) { sequenceReport = reportValue } } } }
            }) { Text("إنشاء الرسائل الثلاث وجدولة الأولى") }
            Button(onClick = { rt.listCustomerSmsSequences { value -> scope.launch(Dispatchers.Main) { sequenceReport = value } } }) { Text("تحديث تسلسلات الرسائل") }
            Text(sequenceReport, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(cancelSmsId, { cancelSmsId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف موعد SMS للإلغاء") }, singleLine = true)
            OutlinedButton(onClick = {
                if (cancelSmsId.isBlank()) result = "أدخل معرّف موعد SMS."
                else rt.cancelSmsSchedule(cancelSmsId) { cancelled -> scope.launch(Dispatchers.Main) { result = if (cancelled) "تم إلغاء موعد SMS." else "لم يتم العثور على موعد SMS قابل للإلغاء."; rt.listCustomerSmsSequences { value -> scope.launch(Dispatchers.Main) { sequenceReport = value } } } }
            }) { Text("إلغاء موعد SMS") }
            Text("يتم حفظ المسودات أولاً ثم جدولة الرسالة الأولى. لا ترسل الصفحة رسالة فورية دون إجراء مجدول.", style = MaterialTheme.typography.bodySmall)
        }
    }
    replyTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!replying) replyTarget = null },
            title = { Text("الرد على ${target.customerName.ifBlank { target.phone }}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيُرسل الرد فورًا عبر SMS. يمنع النظام الإرسال إذا كانت الموافقة غير موجودة أو ملغاة.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(replyDraft, { replyDraft = it.take(1000) }, label = { Text("نص الرد") }, minLines = 3)
                    if (replyResult.isNotBlank()) Text(replyResult, color = if (replyResult == "SMS sent") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = !replying && replyDraft.isNotBlank(), onClick = {
                    replying = true
                    replyResult = ""
                    rt.sendSms(target.phone, replyDraft) { value ->
                        scope.launch(Dispatchers.Main) {
                            replying = false
                            replyResult = value
                            if (value == "SMS sent") {
                                replyTarget = null
                                replyDraft = ""
                                inboxRefresh++
                            }
                        }
                    }
                }) { Text(if (replying) "جارٍ الإرسال…" else "إرسال الآن") }
            },
            dismissButton = { TextButton(enabled = !replying, onClick = { replyTarget = null }) { Text("إلغاء") } },
        )
    }
}
