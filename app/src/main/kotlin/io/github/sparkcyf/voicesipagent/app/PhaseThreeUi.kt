package io.github.sparkcyf.voicesipagent.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private fun choosePhaseThreeDateTime(context: Context, onSelected: (Long) -> Unit) {
    val now = Calendar.getInstance()
    DatePickerDialog(context, { _, year, month, day ->
        val chosen = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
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

private fun phaseThreeDateLabel(value: Long?): String =
    value?.takeIf { it > 0L }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        ?: "لم يُحدد موعد"

@Composable
internal fun PhaseThreeContent(rt: GatewayRuntime, page: PhaseOnePage) {
    when (page) {
        PhaseOnePage.CAMPAIGNS -> CampaignManagementPage(rt)
        PhaseOnePage.SALES -> SalesOpportunitiesPage(rt)
        PhaseOnePage.QUOTES -> SalesQuotesPage(rt)
        else -> Unit
    }
}

@Composable
private fun PhaseThreeCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun CampaignManagementPage(rt: GatewayRuntime) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("all") }
    var channel by remember { mutableStateOf("call_sms") }
    var smsTemplate by remember { mutableStateOf("") }
    var startAt by remember { mutableStateOf<Long?>(null) }
    var campaignReport by remember { mutableStateOf("جارٍ تحميل الحملات…") }
    var cancelId by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingCampaign by remember { mutableStateOf<Campaign?>(null) }
    var confirmCancel by remember { mutableStateOf(false) }

    LaunchedEffect(refresh) { rt.listCampaigns { campaignReport = it } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("إدارة الحملات", style = MaterialTheme.typography.headlineSmall)
        PhaseThreeCard("إنشاء حملة جديدة") {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("اسم الحملة") }, singleLine = true)
            OutlinedTextField(group, { group = it }, Modifier.fillMaxWidth(), label = { Text("المجموعة المستهدفة (all أو اسم المجموعة)") }, singleLine = true)
            Text("قناة التواصل")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = channel == "call", onClick = { channel = "call" }, label = { Text("اتصال") })
                FilterChip(selected = channel == "sms", onClick = { channel = "sms" }, label = { Text("SMS") })
                FilterChip(selected = channel == "call_sms", onClick = { channel = "call_sms" }, label = { Text("اتصال ثم SMS") })
            }
            if (channel != "call") {
                OutlinedTextField(smsTemplate, { smsTemplate = it }, Modifier.fillMaxWidth(),
                    label = { Text("قالب الرسالة") }, minLines = 3)
            }
            OutlinedButton(onClick = { choosePhaseThreeDateTime(context) { startAt = it } }) {
                Text("موعد البداية: ${phaseThreeDateLabel(startAt)}")
            }
            Button(onClick = {
                val at = startAt
                when {
                    name.isBlank() -> notice = "اسم الحملة مطلوب."
                    group.isBlank() -> notice = "حدد all أو اسم مجموعة العملاء."
                    at == null || at <= System.currentTimeMillis() -> notice = "حدد موعداً مستقبلياً للحملة."
                    channel != "call" && smsTemplate.isBlank() -> notice = "قالب SMS مطلوب لهذه القناة."
                    else -> {
                        pendingCampaign = Campaign(
                            name = name.trim(), startAt = at, targetGroup = group.trim(),
                            channel = channel, smsTemplate = smsTemplate.trim(),
                        )
                        notice = ""
                    }
                }
            }) { Text("مراجعة وجدولة الحملة") }
            Text("لن تُنشأ أي مكالمة أو رسالة إلا بعد تأكيدك. عند التأكيد تُحفظ المهام في جدول التشغيل المحلي.", style = MaterialTheme.typography.bodySmall)
        }
        PhaseThreeCard("الحملات المحفوظة") {
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث القائمة") }
            Text(campaignReport, style = MaterialTheme.typography.bodySmall)
        }
        PhaseThreeCard("إيقاف حملة") {
            OutlinedTextField(cancelId, { cancelId = it }, Modifier.fillMaxWidth(), label = { Text("معرّف الحملة") }, singleLine = true)
            OutlinedButton(onClick = {
                if (cancelId.isBlank()) notice = "أدخل معرّف الحملة أولاً." else confirmCancel = true
            }) { Text("إيقاف الحملة وإلغاء المهام غير المنفذة") }
        }
        if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
    }

    pendingCampaign?.let { campaign ->
        AlertDialog(
            onDismissRequest = { pendingCampaign = null },
            title = { Text("تأكيد جدولة الحملة") },
            text = { Text("سيتم إنشاء الحملة «${campaign.name}» واستهداف «${campaign.targetGroup}» عبر ${campaign.channel}. ستُجدول المهام وفق موعد البداية، وقد تبدأ المكالمات أو الرسائل تلقائياً عند حلول الموعد وتشغيل البوابة.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingCampaign = null
                    rt.createCampaign(campaign) { result ->
                        notice = result
                        if (result.startsWith("خطأ")) return@createCampaign
                        name = ""
                        smsTemplate = ""
                        startAt = null
                        refresh++
                    }
                }) { Text("تأكيد إنشاء الحملة") }
            },
            dismissButton = { TextButton(onClick = { pendingCampaign = null }) { Text("رجوع") } },
        )
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("إيقاف الحملة؟") },
            text = { Text("سيتم إلغاء المهام المجدولة غير المنفذة لهذه الحملة فقط. المهام التي بدأت بالفعل لن يتم قطعها.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    rt.cancelCampaign(cancelId) { notice = it; refresh++ }
                }) { Text("تأكيد الإيقاف") }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("إلغاء") } },
        )
    }
}

@Composable
private fun SalesOpportunitiesPage(rt: GatewayRuntime) {
    var leads by remember { mutableStateOf("اضغط تحديث لعرض طلبات عروض الأسعار المحولة للإدارة.") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { rt.loadSalesAdminLeads { leads = it } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("فرص المبيعات", style = MaterialTheme.typography.headlineSmall)
        PhaseThreeCard("طلبات العملاء المحولة للإدارة") {
            Text("تظهر هنا طلبات عروض الأسعار التي سجلها المساعد أثناء المكالمات، مع بيانات العميل وطلبه. هذه القائمة للمتابعة ولا تعتمد عرض السعر تلقائياً.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث الطلبات") }
            Text(leads, style = MaterialTheme.typography.bodySmall)
        }
        PhaseThreeCard("سير العمل") {
            Text("1. راجع طلب العميل ونص المحادثة في سجله.\n2. أنشئ مسودة عرض سعر من صفحة عروض الأسعار.\n3. راجع السعر والكمية والعملة ثم اعتمدها من الإدارة خارج مرحلة المسودة.")
        }
    }
}

@Composable
private fun SalesQuotesPage(rt: GatewayRuntime) {
    var phone by remember { mutableStateOf("") }
    var customerName by remember { mutableStateOf("") }
    var company by remember { mutableStateOf("") }
    var product by remember { mutableStateOf("ديزل") }
    var quantity by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("لتر") }
    var unitPrice by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("SAR") }
    var validity by remember { mutableStateOf("7") }
    var notes by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("لا توجد مسودات معروضة. اضغط تحديث.") }
    var notice by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { rt.listSalesQuoteDrafts { report = it } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("عروض الأسعار", style = MaterialTheme.typography.headlineSmall)
        PhaseThreeCard("إنشاء مسودة عرض سعر") {
            OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم هاتف العميل") }, singleLine = true)
            OutlinedTextField(customerName, { customerName = it }, Modifier.fillMaxWidth(), label = { Text("اسم العميل") }, singleLine = true)
            OutlinedTextField(company, { company = it }, Modifier.fillMaxWidth(), label = { Text("الشركة") }, singleLine = true)
            OutlinedTextField(product, { product = it }, Modifier.fillMaxWidth(), label = { Text("المنتج / وصف التوريد") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(quantity, { quantity = it }, Modifier.weight(1f), label = { Text("الكمية") }, singleLine = true)
                OutlinedTextField(unit, { unit = it }, Modifier.weight(1f), label = { Text("الوحدة") }, singleLine = true)
            }
            OutlinedTextField(unitPrice, { unitPrice = it }, Modifier.fillMaxWidth(), label = { Text("سعر الوحدة") }, singleLine = true)
            Text("العملة")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = currency == "SAR", onClick = { currency = "SAR" }, label = { Text("SAR") })
                FilterChip(selected = currency == "YER", onClick = { currency = "YER" }, label = { Text("YER") })
                FilterChip(selected = currency == "USD", onClick = { currency = "USD" }, label = { Text("USD") })
            }
            OutlinedTextField(validity, { validity = it }, Modifier.fillMaxWidth(), label = { Text("صلاحية العرض بالأيام (1–90)") }, singleLine = true)
            OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("الشروط والملاحظات") }, minLines = 2)
            Button(onClick = {
                val days = validity.toIntOrNull()
                val validationError = when {
                    phone.isBlank() || customerName.isBlank() || product.isBlank() ||
                        quantity.isBlank() || unit.isBlank() || unitPrice.isBlank() || days == null ->
                        "أكمل بيانات العميل والمنتج والكمية والوحدة والسعر وصلاحية العرض."
                    !SalesQuotePolicy.isValidValidityDays(days) ->
                        "صلاحية العرض يجب أن تكون بين يوم واحد و90 يوماً."
                    !SalesQuotePolicy.isSupportedCurrency(currency) ->
                        "العملة المحددة غير مدعومة."
                    runCatching { SalesQuotePolicy.calculateAmounts(quantity, unitPrice) }.isFailure ->
                        "تحقق من أن الكمية وسعر الوحدة أرقام موجبة وصحيحة."
                    else -> null
                }
                if (validationError != null) {
                    notice = validationError
                } else {
                    rt.createSalesQuoteDraft(SalesQuoteDraft(
                        customerPhone = phone.trim(), customerName = customerName.trim(), company = company.trim(),
                        product = product.trim(), quantity = quantity.trim(), unit = unit.trim(),
                        unitPrice = unitPrice.trim(), currency = currency, validityDays = days!!, notes = notes.trim(),
                    )) { result ->
                        notice = result
                        if (result.startsWith("تم حفظ")) {
                            phone = ""; customerName = ""; company = ""; quantity = ""; unitPrice = ""; notes = ""
                            refresh++
                        }
                    }
                }
            }) { Text("حفظ مسودة عرض السعر") }
            Text("المبلغ الإجمالي يُحسب عند الحفظ. الحفظ لا يرسل العرض للعميل ولا يعني اعتماده.", style = MaterialTheme.typography.bodySmall)
        }
        PhaseThreeCard("سجل مسودات عروض الأسعار") {
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث المسودات") }
            Text(report, style = MaterialTheme.typography.bodySmall)
        }
        if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
    }
}
