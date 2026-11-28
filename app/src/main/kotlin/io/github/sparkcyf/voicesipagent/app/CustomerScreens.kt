package io.github.sparkcyf.voicesipagent.app

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun VoicxAppShell(
    rt: GatewayRuntime,
    modifier: Modifier,
    requestDialer: () -> Unit,
    switchDialer: () -> Unit,
    chooseDialer: () -> Unit,
    cancelDialer: () -> Unit,
    setTakeover: (Boolean) -> Unit,
    roleMessage: String,
) {
    val settings by rt.settingsFlow.collectAsState()
    currentUiLang = UiLang.of(settings.uiLanguage)
    var page by remember { mutableStateOf("home") }
    var selectedCustomer by remember { mutableStateOf<VoicxCustomer?>(null) }
    CompositionLocalProvider(LocalLayoutDirection provides if (currentUiLang == UiLang.AR) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        Column(modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Voicx", style = MaterialTheme.typography.headlineSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("home" to "الرئيسية", "customers" to "العملاء", "calls" to "المكالمات", "settings" to "الإعدادات").forEach { (key, label) ->
                        if (page == key) Button(onClick = { page = key; selectedCustomer = null }) { Text(label) }
                        else OutlinedButton(onClick = { page = key; selectedCustomer = null }) { Text(label) }
                    }
                }
            }
            when (page) {
                "home" -> DashboardScreen(rt, Modifier.weight(1f))
                "customers" -> {
                    if (selectedCustomer == null) CustomerListScreen(rt, Modifier.weight(1f), onOpen = { selectedCustomer = it })
                    else CustomerDetailsScreen(rt, selectedCustomer!!, Modifier.weight(1f), onBack = { selectedCustomer = null }, onEdit = { selectedCustomer = it })
                }
                "calls" -> CallHistoryScreen(rt, Modifier.weight(1f))
                else -> LegacySettingsScreen(rt, Modifier.weight(1f), requestDialer, switchDialer, chooseDialer, cancelDialer, setTakeover, roleMessage)
            }
        }
    }
}

@Composable
private fun DashboardScreen(rt: GatewayRuntime, modifier: Modifier) {
    val health by rt.health.collectAsState()
    val customers = remember { rt.localDatabaseCustomerOptions(5, 0) }
    val count = remember { rt.localDatabaseCustomerCount() }
    val calls = remember { rt.localCallReports(5) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("مركز العمليات", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCard("العملاء", count.toString(), Modifier.weight(1f))
            MetricCard("المكالمات المسجلة", calls.size.toString(), Modifier.weight(1f))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("حالة البوابة", style = MaterialTheme.typography.titleMedium)
                Text("SIP: ${if (health.sip.ready) "متصل" else "غير متصل"}")
                Text("الاتصالات: ${health.calls.summary}")
                Text("الجلسة: ${health.session ?: "لا توجد جلسة نشطة"}")
                Text(health.readinessDetail, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("أحدث العملاء", style = MaterialTheme.typography.titleMedium)
        if (customers.isEmpty()) Text("لا يوجد عملاء مسجلون حتى الآن")
        customers.forEach { CustomerRow(it, Modifier.fillMaxWidth()) {} }
        Text("آخر المكالمات", style = MaterialTheme.typography.titleMedium)
        if (calls.isEmpty()) Text("لا توجد مكالمات مسجلة")
        calls.take(5).forEach { CallReportRow(it) }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(value, style = MaterialTheme.typography.headlineMedium)
        }
    }
}

@Composable
private fun CustomerListScreen(rt: GatewayRuntime, modifier: Modifier, onOpen: (VoicxCustomer) -> Unit) {
    var query by remember { mutableStateOf("") }
    var offset by remember { mutableStateOf(0) }
    var refresh by remember { mutableStateOf(0) }
    var editorOpen by remember { mutableStateOf(false) }
    val customers = remember(query, offset, refresh) { rt.localDatabaseCustomerSearch(query, 50, offset) }
    val count = remember(refresh) { rt.localDatabaseCustomerCount() }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("العملاء ($count)", style = MaterialTheme.typography.titleLarge)
            Button(onClick = { editorOpen = true }) { Text("إضافة عميل") }
        }
        OutlinedTextField(query, { query = it; offset = 0 }, Modifier.fillMaxWidth(), label = { Text("بحث بالاسم أو الرقم أو الشركة أو البريد") }, singleLine = true)
        if (customers.isEmpty()) Text(if (query.isBlank()) "لا يوجد عملاء في هذه الصفحة" else "لا توجد نتائج مطابقة")
        customers.forEach { customer -> CustomerRow(customer, Modifier.fillMaxWidth()) { onOpen(customer) } }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { offset = (offset - 50).coerceAtLeast(0) }, enabled = offset > 0) { Text("السابق") }
            Text("عرض ${if (customers.isEmpty()) 0 else offset + 1}–${offset + customers.size}")
            OutlinedButton(onClick = { offset += 50 }, enabled = customers.size == 50) { Text("التالي") }
        }
        if (editorOpen) CustomerEditorDialog(null, onDismiss = { editorOpen = false }) { customer ->
            rt.saveCustomer(customer) { Handler(Looper.getMainLooper()).post { editorOpen = false; refresh++ } }
        }
    }
}

@Composable
private fun CustomerRow(customer: VoicxCustomer, modifier: Modifier, onClick: () -> Unit) {
    Card(modifier.clickable(onClick = onClick)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(customer.name.ifBlank { "عميل دون اسم" }, style = MaterialTheme.typography.titleMedium)
            Text(customer.phone)
            Text(listOf(customer.role, customer.company).filter(String::isNotBlank).joinToString(" • "), style = MaterialTheme.typography.bodySmall)
            if (customer.workEmail.isNotBlank() || customer.personalEmail.isNotBlank()) Text(customer.workEmail.ifBlank { customer.personalEmail }, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CustomerDetailsScreen(rt: GatewayRuntime, customer: VoicxCustomer, modifier: Modifier, onBack: () -> Unit, onEdit: (VoicxCustomer) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val current = remember(customer.id, refresh) { customer.id?.let(rt::localCustomer) ?: customer }
    val calls = remember(current.phone, refresh) { rt.localCustomerCallReports(current.phone, 30) }
    val memories = remember(current.id, refresh) { current.id?.let { rt.localCustomerMemories(it, 30) }.orEmpty() }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack) { Text("العودة إلى العملاء") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("ملف العميل", style = MaterialTheme.typography.titleLarge)
            Button(onClick = { editing = true }) { Text("تعديل") }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(current.name, style = MaterialTheme.typography.headlineSmall)
                Text("الرقم: ${current.phone}")
                Text("الشركة: ${current.company.ifBlank { "—" }}")
                Text("الوظيفة: ${current.role.ifBlank { "—" }}")
                Text("البريد المهني: ${current.workEmail.ifBlank { "—" }}")
                Text("البريد الشخصي: ${current.personalEmail.ifBlank { "—" }}")
                Text("مجموعات العميل: ${current.groups.joinToString().ifBlank { "—" }}")
                Text("ملاحظات: ${current.notes.ifBlank { "لا توجد ملاحظات" }}")
                Text("تعليمات Gemini: ${current.instructions.ifBlank { "لا توجد تعليمات خاصة" }}")
                Text("موافقة البريد: ${if (current.emailContactConsent) "نعم" else "لا"} • موافقة WhatsApp: ${if (current.whatsappContactConsent) "نعم" else "لا"}")
            }
        }
        Text("سجل المكالمات (${calls.size})", style = MaterialTheme.typography.titleMedium)
        if (calls.isEmpty()) Text("لا توجد مكالمات مرتبطة بهذا الرقم")
        calls.forEach { CallReportRow(it) }
        Text("ذاكرة العميل (${memories.size})", style = MaterialTheme.typography.titleMedium)
        if (memories.isEmpty()) Text("لا توجد ملاحظات محفوظة في الذاكرة")
        memories.forEach { item ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(item.text("text"))
                    Text("${item.text("source")} • ${formatDate(item.long("createdAt"))}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (editing) CustomerEditorDialog(current, onDismiss = { editing = false }) { updated ->
            rt.saveCustomer(updated) { Handler(Looper.getMainLooper()).post { editing = false; onEdit(updated); refresh++ } }
        }
    }
}

@Composable
private fun CustomerEditorDialog(customer: VoicxCustomer?, onDismiss: () -> Unit, onSave: (VoicxCustomer) -> Unit) {
    var name by remember(customer?.id) { mutableStateOf(customer?.name.orEmpty()) }
    var phone by remember(customer?.id) { mutableStateOf(customer?.phone.orEmpty()) }
    var company by remember(customer?.id) { mutableStateOf(customer?.company.orEmpty()) }
    var role by remember(customer?.id) { mutableStateOf(customer?.role.orEmpty()) }
    var workEmail by remember(customer?.id) { mutableStateOf(customer?.workEmail.orEmpty()) }
    var personalEmail by remember(customer?.id) { mutableStateOf(customer?.personalEmail.orEmpty()) }
    var notes by remember(customer?.id) { mutableStateOf(customer?.notes.orEmpty()) }
    var instructions by remember(customer?.id) { mutableStateOf(customer?.instructions.orEmpty()) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (customer == null) "إضافة عميل" else "تعديل بيانات العميل") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم العميل") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("رقم الهاتف") }, singleLine = true)
                OutlinedTextField(company, { company = it }, label = { Text("الشركة") }, singleLine = true)
                OutlinedTextField(role, { role = it }, label = { Text("الوظيفة") }, singleLine = true)
                OutlinedTextField(workEmail, { workEmail = it }, label = { Text("البريد المهني") }, singleLine = true)
                OutlinedTextField(personalEmail, { personalEmail = it }, label = { Text("البريد الشخصي") }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, label = { Text("ملاحظات") }, minLines = 2)
                OutlinedTextField(instructions, { instructions = it }, label = { Text("تعليمات Gemini للعميل") }, minLines = 2)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank() || phone.isBlank()) { error = "الاسم ورقم الهاتف مطلوبان"; return@TextButton }
                onSave(VoicxCustomer(
                    id = customer?.id, phone = phone, name = name, role = role, company = company,
                    instructions = instructions, notes = notes, groups = customer?.groups.orEmpty(),
                    personalEmail = personalEmail, workEmail = workEmail,
                    phoneHasWhatsApp = customer?.phoneHasWhatsApp ?: false,
                    emailContactConsent = customer?.emailContactConsent ?: false,
                    whatsappContactConsent = customer?.whatsappContactConsent ?: false,
                    contactFieldsProvided = true,
                ))
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}

@Composable
private fun CallHistoryScreen(rt: GatewayRuntime, modifier: Modifier) {
    var selected by remember { mutableStateOf<LocalDocument?>(null) }
    val reports = remember { rt.localCallReports(100) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("سجل المكالمات", style = MaterialTheme.typography.titleLarge)
        Text("يعرض تقارير مكالمات Gemini المحفوظة محلياً في SQLite.", style = MaterialTheme.typography.bodySmall)
        if (reports.isEmpty()) Text("لا توجد مكالمات مسجلة")
        reports.forEach { report ->
            Card(Modifier.fillMaxWidth().clickable { selected = report }) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(report.text("name").ifBlank { report.text("phone") }, style = MaterialTheme.typography.titleMedium)
                    Text(report.text("phone"))
                    Text("النتيجة: ${report.text("cause").ifBlank { "غير محددة" }} • ${formatDate(report.long("startedAt"))}")
                    Text(report.text("failureDetail"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    selected?.let { report ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("تفاصيل المكالمة") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("العميل: ${report.text("name")}")
                    Text("الرقم: ${report.text("phone")}")
                    Text("النتيجة: ${report.text("cause")}")
                    Text("المدة: ${((report.long("endedAt") - report.long("startedAt")).coerceAtLeast(0) / 1000)} ثانية")
                    Text("ملخص/نص العميل: ${report.text("inputText")}")
                    Text("رد Gemini: ${report.text("outputText")}")
                    Text("المحادثة: ${report.text("conversationTranscript")}")
                    Text("تفاصيل الخطأ: ${report.text("failureDetail")}")
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("إغلاق") } },
        )
    }
}

@Composable
private fun CallReportRow(report: LocalDocument) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(report.text("name").ifBlank { report.text("phone") }, style = MaterialTheme.typography.titleMedium)
            Text("${report.text("phone")} • ${report.text("cause").ifBlank { "غير محددة" }}")
            Text(formatDate(report.long("startedAt")), style = MaterialTheme.typography.bodySmall)
            val transcript = report.text("conversationTranscript").ifBlank { report.text("outputText") }
            if (transcript.isNotBlank()) Text(transcript.take(260), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun formatDate(epochMillis: Long): String =
    if (epochMillis <= 0L) "وقت غير مسجل" else DateFormat.getDateTimeInstance().format(Date(epochMillis))
