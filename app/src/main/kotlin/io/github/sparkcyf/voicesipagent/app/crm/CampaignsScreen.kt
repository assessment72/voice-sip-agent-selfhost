package io.github.sparkcyf.voicesipagent.app.crm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CampaignsScreen(modifier: Modifier = Modifier, onBack: () -> Unit) {
    val context = LocalContext.current
    val dao = remember { CrmDatabase.get(context).crmDao() }
    val scope = rememberCoroutineScope()
    val campaigns by remember(dao) { dao.observeCampaigns().flowOn(Dispatchers.IO) }
        .collectAsState(initial = emptyList())

    var editing by remember { mutableStateOf<CampaignEntity?>(null) }
    var name by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var html by remember { mutableStateOf("") }
    var reminderSubject by remember { mutableStateOf("") }
    var reminderHtml by remember { mutableStateOf("") }
    var reminderHours by remember { mutableStateOf("72") }
    var ai by remember { mutableStateOf(false) }
    var startDelayMinutes by remember { mutableStateOf("0") }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var retryWarning by remember { mutableStateOf<CampaignEntity?>(null) }

    fun beginEdit(campaign: CampaignEntity?) {
        editing = campaign
        name = campaign?.name.orEmpty()
        subject = campaign?.subjectTemplate.orEmpty()
        html = campaign?.htmlTemplate.orEmpty()
        reminderSubject = campaign?.reminderSubjectTemplate.orEmpty()
        reminderHtml = campaign?.reminderHtmlTemplate.orEmpty()
        reminderHours = (campaign?.reminderDelayHours ?: 72).toString()
        ai = campaign?.useAiPersonalization ?: false
        startDelayMinutes = "0"
        error = ""
        notice = ""
    }

    fun validate(): String? {
        if (name.isBlank()) return "أدخل اسم الحملة."
        if (!ai && subject.isBlank()) return "أدخل عنوان الرسالة اليدوية أو فعّل التخصيص بالذكاء الاصطناعي."
        if (html.isBlank()) return "أدخل قالب HTML للرسالة الأولى."
        if (reminderSubject.isNotBlank() != reminderHtml.isNotBlank()) return "أدخل عنوان التذكير وقالب HTML معًا، أو اتركهما فارغين."
        val hours = reminderHours.toIntOrNull() ?: return "مدة التذكير يجب أن تكون عددًا صحيحًا."
        if (hours < 1) return "مدة التذكير يجب ألا تقل عن ساعة."
        val minutes = startDelayMinutes.toLongOrNull() ?: return "تأخير البدء يجب أن يكون عدد دقائق صحيحًا."
        if (minutes < 0 || minutes > 525600) return "تأخير البدء يجب أن يكون بين صفر و525600 دقيقة."
        return null
    }

    fun currentEntity(id: Long, status: String, scheduledAt: Long?): CampaignEntity = CampaignEntity(
        id = id,
        name = name.trim(),
        subjectTemplate = subject.trim(),
        htmlTemplate = html.trim(),
        reminderSubjectTemplate = reminderSubject.trim(),
        reminderHtmlTemplate = reminderHtml.trim(),
        reminderDelayHours = reminderHours.toIntOrNull() ?: 72,
        scheduledAt = scheduledAt,
        status = status,
        useAiPersonalization = ai,
        createdAt = editing?.createdAt ?: System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
    )

    fun saveDraft() {
        error = validate().orEmpty()
        if (error.isNotBlank()) return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { dao.saveCampaign(currentEntity(editing?.id ?: 0L, CampaignStatus.DRAFT.name, null)) }
            }.onSuccess {
                notice = "حُفظت المسودة. لم يتم وضع أي رسائل في قائمة الإرسال."
                beginEdit(null)
            }.onFailure { error = "تعذر حفظ المسودة: ${it.message ?: "خطأ غير معروف"}" }
        }
    }

    fun schedule(campaign: CampaignEntity? = editing) {
        error = validate().orEmpty()
        if (error.isNotBlank()) return
        val delay = startDelayMinutes.toLongOrNull() ?: 0L
        val whenAt = System.currentTimeMillis() + delay * 60_000L
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val id = dao.saveCampaign(currentEntity(campaign?.id ?: 0L, CampaignStatus.SCHEDULED.name, whenAt))
                    val actualId = if (id > 0L) id else campaign?.id ?: kotlin.error("تعذر تحديد معرف الحملة")
                    CampaignWork.scheduleCampaign(context, actualId, whenAt)
                }
            }.onSuccess {
                notice = if (delay == 0L) "تم وضع الحملة في قائمة العمل للبدء الآن." else "تمت جدولة الحملة للبدء بعد $delay دقيقة."
                beginEdit(null)
            }.onFailure { error = "تعذرت جدولة الحملة: ${it.message ?: "خطأ غير معروف"}" }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("الحملات البريدية", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("عودة") }
        }
        Text("أنشئ مسودة ثم ابدأ أو جدْول الإرسال صراحةً. سيستبعد العامل جهات الاتصال التي أوقفت التواصل.", style = MaterialTheme.typography.bodySmall)
        if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(if (editing == null) "حملة جديدة" else "تعديل الحملة — لا يؤدي التعديل إلى الإرسال", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("اسم الحملة") }, singleLine = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("تخصيص الرسالة الأولى بالذكاء الاصطناعي", style = MaterialTheme.typography.bodyMedium)
                        Text("يظل القالب اليدوي محفوظًا ويمكن استخدامه عند إيقاف الخيار.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = ai, onCheckedChange = { ai = it })
                }
                OutlinedTextField(subject, { subject = it }, Modifier.fillMaxWidth(), label = { Text("عنوان الرسالة اليدوي") }, supportingText = { Text("متغيرات متاحة: {{name}} و{{job_title}} و{{company}}") })
                OutlinedTextField(html, { html = it }, Modifier.fillMaxWidth(), label = { Text("قالب HTML للرسالة الأولى") }, minLines = 4)
                Text("التذكير (اختياري)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(reminderSubject, { reminderSubject = it }, Modifier.fillMaxWidth(), label = { Text("عنوان التذكير") }, singleLine = true)
                OutlinedTextField(reminderHtml, { reminderHtml = it }, Modifier.fillMaxWidth(), label = { Text("قالب HTML للتذكير") }, minLines = 3)
                OutlinedTextField(reminderHours, { reminderHours = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), label = { Text("التأخير قبل التذكير بالساعات") }, singleLine = true)
                OutlinedTextField(startDelayMinutes, { startDelayMinutes = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), label = { Text("التأخير قبل بدء الحملة بالدقائق") }, supportingText = { Text("0 تعني وضعها في قائمة العمل فورًا") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::saveDraft) { Text("حفظ كمسودة") }
                    Button(onClick = { schedule() }) { Text(if (startDelayMinutes == "0") "بدء / جدولة الآن" else "جدولة البدء") }
                    if (editing != null) TextButton(onClick = { beginEdit(null) }) { Text("إلغاء التعديل") }
                }
            }
        }

        Text("قائمة الحملات", style = MaterialTheme.typography.titleLarge)
        campaigns.forEach { campaign ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(campaign.name, style = MaterialTheme.typography.titleMedium)
                    Text("الحالة: ${statusLabel(campaign.status)}", style = MaterialTheme.typography.bodySmall)
                    campaign.scheduledAt?.let { Text("موعد البدء: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))}", style = MaterialTheme.typography.bodySmall) }
                    campaign.lastError?.takeIf(String::isNotBlank)?.let { Text("سبب التوقف: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { beginEdit(campaign) }, enabled = campaign.status == CampaignStatus.DRAFT.name) { Text("تعديل") }
                        if (campaign.status == CampaignStatus.SCHEDULED.name || campaign.status == CampaignStatus.RUNNING.name) {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) {
                                        dao.setCampaignStatus(campaign.id, CampaignStatus.PAUSED.name, System.currentTimeMillis())
                                        CampaignWork.pause(context, campaign.id)
                                    } }.onSuccess { notice = "أوقفت الحملة مؤقتًا." }.onFailure { error = "تعذر الإيقاف: ${it.message}" }
                                }
                            }) { Text("إيقاف مؤقت") }
                        }
                        if (campaign.status == CampaignStatus.PAUSED.name) {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) {
                                        val at = maxOf(campaign.scheduledAt ?: 0L, System.currentTimeMillis())
                                        dao.updateCampaignSchedule(campaign.id, CampaignStatus.SCHEDULED.name, at, System.currentTimeMillis())
                                        CampaignWork.resume(context, campaign.id, "FIRST", at)
                                    } }.onSuccess { notice = "استؤنفت جدولة الحملة." }.onFailure { error = "تعذر الاستئناف: ${it.message}" }
                                }
                            }) { Text("استئناف") }
                        }
                        if (campaign.status !in setOf(CampaignStatus.CANCELLED.name, CampaignStatus.COMPLETED.name)) {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) {
                                        dao.setCampaignStatus(campaign.id, CampaignStatus.CANCELLED.name, System.currentTimeMillis())
                                        CampaignWork.cancel(context, campaign.id)
                                        dao.cancelQueuedCampaignMessages(campaign.id, "ألغى المستخدم الحملة قبل الإرسال.", System.currentTimeMillis())
                                    } }.onSuccess { notice = "أُلغيت الحملة." }.onFailure { error = "تعذر الإلغاء: ${it.message}" }
                                }
                            }) { Text("إلغاء") }
                        }
                        OutlinedButton(onClick = { retryWarning = campaign }) { Text("إعادة محاولة الإخفاقات") }
                    }
                }
            }
        }
    }

    retryWarning?.let { campaign ->
        AlertDialog(
            onDismissRequest = { retryWarning = null },
            title = { Text("تأكيد إعادة المحاولة") },
            text = { Text("قد تكون الرسائل الفاشلة قد وصلت رغم تسجيلها كفاشلة. إعادة المحاولة قد ترسل رسالة مكررة. لن تتم أي إعادة إلا بعد تأكيدك الصريح.") },
            confirmButton = {
                Button(onClick = {
                    val selected = campaign
                    retryWarning = null
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { CampaignWork.retryFailed(context, selected.id, System.currentTimeMillis()) } }
                            .onSuccess { notice = "طُلبت إعادة محاولة الرسائل الفاشلة للحملة." }
                            .onFailure { error = "تعذرت إعادة المحاولة: ${it.message}" }
                    }
                }) { Text("أؤكد إعادة المحاولة") }
            },
            dismissButton = { TextButton(onClick = { retryWarning = null }) { Text("رجوع") } },
        )
    }
}

private fun statusLabel(status: String): String = when (status) {
    CampaignStatus.DRAFT.name -> "مسودة"
    CampaignStatus.SCHEDULED.name -> "مجدولة"
    CampaignStatus.RUNNING.name -> "قيد التشغيل"
    CampaignStatus.PAUSED.name -> "متوقفة مؤقتًا"
    CampaignStatus.COMPLETED.name -> "مكتملة"
    CampaignStatus.CANCELLED.name -> "ملغاة"
    else -> status
}
