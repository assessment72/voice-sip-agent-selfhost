package io.github.sparkcyf.voicesipagent.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** Date and time are selected in the device's local time zone; stored as epoch milliseconds. */
private fun choosePhaseTwoDateTime(context: Context, onSelected: (Long) -> Unit) {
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

private fun phaseTwoDateLabel(value: Long?): String =
    value?.takeIf { it > 0L }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        ?: "لم يُحدد موعد"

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
    val settings by rt.settingsFlow.collectAsState()
    var apiKey by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var model by remember(settings.geminiModel) { mutableStateOf(settings.geminiModel) }
    var speechRate by remember(settings.geminiSpeechRate) { mutableStateOf(settings.geminiSpeechRate) }
    var result by remember { mutableStateOf("") }
    var firstInstruction by remember { mutableStateOf("") }
    var reminderInstruction by remember { mutableStateOf("") }
    var busyInstruction by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        rt.loadCallInstructionTemplates { templates ->
            firstInstruction = templates["first"].orEmpty()
            reminderInstruction = templates["reminder"].orEmpty()
            busyInstruction = templates["busy_retry"].orEmpty()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("إعداد اتصال Gemini Live") {
            OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("مفتاح Gemini API") }, singleLine = true)
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("اسم النموذج") }, singleLine = true)
            Text("سرعة الصوت: ${"%.2f".format(speechRate)}×")
            Slider(value = speechRate, onValueChange = { speechRate = it }, valueRange = 0.8f..1.25f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    rt.updateGeminiSettings(apiKey, model, speechRate)
                    result = "تم إرسال إعدادات Gemini للحفظ."
                }) { Text("حفظ الإعدادات") }
                OutlinedButton(onClick = { rt.checkAiConnection { result = it } }) { Text("اختبار الاتصال") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("الرد الآلي على المكالمات الواردة")
                Switch(checked = settings.aiAutoAnswer, onCheckedChange = { enabled -> rt.setAiAutoAnswer(enabled) { result = it } })
            }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("تعليمات المكالمات") {
            OutlinedTextField(firstInstruction, { firstInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات المكالمة الأولى") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("first", firstInstruction) { result = it } }) { Text("حفظ تعليمات المكالمة الأولى") }
            OutlinedTextField(reminderInstruction, { reminderInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات التذكير") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("reminder", reminderInstruction) { result = it } }) { Text("حفظ تعليمات التذكير") }
            OutlinedTextField(busyInstruction, { busyInstruction = it }, Modifier.fillMaxWidth(), label = { Text("تعليمات إعادة الاتصال عند الانشغال") }, minLines = 3)
            Button(onClick = { rt.saveCallInstructionTemplate("busy_retry", busyInstruction) { result = it } }) { Text("حفظ تعليمات إعادة الاتصال") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SchedulesManagementPage(rt: GatewayRuntime) {
    val context = LocalContext.current
    var customerId by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var recurrence by remember { mutableStateOf("none") }
    var runAt by remember { mutableStateOf<Long?>(null) }
    var recurrenceUntil by remember { mutableStateOf<Long?>(null) }
    var cancelId by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("اضغط تحديث لعرض المواعيد المحفوظة.") }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("جدولة اتصال") {
            OutlinedTextField(customerId, { customerId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف العميل") }, singleLine = true)
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("ملاحظة وتعليمات الاتصال") })
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { runAt = it } }) { Text("موعد الاتصال: ${phaseTwoDateLabel(runAt)}") }
            OutlinedTextField(recurrence, { recurrence = it }, Modifier.fillMaxWidth(), label = { Text("التكرار: none أو يومي أو أسبوعي أو شهري") }, singleLine = true)
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { recurrenceUntil = it } }) { Text("انتهاء التكرار: ${phaseTwoDateLabel(recurrenceUntil)}") }
            Button(onClick = {
                val at = runAt
                if (at == null) result = "حدد موعد الاتصال أولاً."
                else rt.saveManualCallSchedule(customerId, phone, at, note, recurrence, recurrenceUntil) { result = it }
            }) { Text("حفظ الموعد") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("المواعيد المسجلة") {
            Button(onClick = { rt.listAllSchedules { report = it } }) { Text("تحديث القائمة") }
            Text(report, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(cancelId, { cancelId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف موعد الاتصال للإلغاء") }, singleLine = true)
            OutlinedButton(onClick = {
                if (cancelId.isBlank()) result = "أدخل معرّف الموعد."
                else rt.cancelCallSchedule(cancelId) { cancelled -> result = if (cancelled) "تم إلغاء الموعد." else "لم يتم العثور على موعد قابل للإلغاء." }
            }) { Text("إلغاء موعد الاتصال") }
        }
    }
}

@Composable
private fun FollowupsManagementPage(rt: GatewayRuntime) {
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
                else rt.followUp(phone, callAt, smsAt, note) { result = it }
            }) { Text("حفظ المتابعة") }
            OutlinedButton(onClick = {
                if (phone.isBlank()) result = "أدخل رقم العميل أولاً."
                else rt.markInterested(phone, note) { result = it }
            }) { Text("العميل مهتم — تحويل للإدارة وإيقاف التذكيرات") }
            OutlinedButton(onClick = {
                if (phone.isBlank()) result = "أدخل رقم العميل أولاً."
                else rt.pauseCustomer(phone, note.ifBlank { "إيقاف يدوي من التطبيق" }) { result = it }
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
    val context = LocalContext.current
    var phone by remember { mutableStateOf("") }
    var customerId by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var runAt by remember { mutableStateOf<Long?>(null) }
    var sequenceAt by remember { mutableStateOf<Long?>(null) }
    var sequenceReport by remember { mutableStateOf("اضغط تحديث لعرض تسلسلات الرسائل.") }
    var cancelSmsId by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhaseTwoCard("جدولة رسالة SMS") {
            OutlinedTextField(customerId, { customerId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف العميل") }, singleLine = true)
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
            OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), label = { Text("نص الرسالة") }, minLines = 3)
            OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("ملاحظة") })
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { runAt = it } }) { Text("موعد الإرسال: ${phaseTwoDateLabel(runAt)}") }
            Button(onClick = {
                val at = runAt
                if (customerId.isBlank() || phone.isBlank() || message.isBlank() || at == null) result = "أكمل بيانات العميل والرسالة وحدد الموعد."
                else if (at <= System.currentTimeMillis()) result = "موعد الإرسال يجب أن يكون في المستقبل."
                else rt.saveSmsSchedule(SmsSchedule(customerId = customerId, phone = phone, runAt = at, message = message, note = note)) { result = it }
            }) { Text("حفظ رسالة مجدولة") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
        PhaseTwoCard("تسلسل ثلاث رسائل بمساعدة Gemini") {
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم العميل المسجل") }, singleLine = true)
            OutlinedButton(onClick = { choosePhaseTwoDateTime(context) { sequenceAt = it } }) { Text("موعد الرسالة الأولى: ${phaseTwoDateLabel(sequenceAt)}") }
            Button(onClick = {
                val at = sequenceAt
                if (phone.isBlank() || at == null) result = "أدخل رقم العميل وحدد موعد الرسالة الأولى."
                else rt.prepareCustomerSmsSequence(phone, at) { result = it }
            }) { Text("إنشاء الرسائل الثلاث وجدولة الأولى") }
            Button(onClick = { rt.listCustomerSmsSequences { sequenceReport = it } }) { Text("تحديث تسلسلات الرسائل") }
            Text(sequenceReport, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(cancelSmsId, { cancelSmsId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف موعد SMS للإلغاء") }, singleLine = true)
            OutlinedButton(onClick = {
                if (cancelSmsId.isBlank()) result = "أدخل معرّف موعد SMS."
                else rt.cancelSmsSchedule(cancelSmsId) { cancelled -> result = if (cancelled) "تم إلغاء موعد SMS." else "لم يتم العثور على موعد SMS قابل للإلغاء." }
            }) { Text("إلغاء موعد SMS") }
            Text("يتم حفظ المسودات أولاً ثم جدولة الرسالة الأولى. لا ترسل الصفحة رسالة فورية دون إجراء مجدول.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
