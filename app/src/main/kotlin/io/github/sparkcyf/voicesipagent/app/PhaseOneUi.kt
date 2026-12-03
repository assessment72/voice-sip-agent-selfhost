package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class PhaseOnePage { HOME, CUSTOMERS, DETAIL, DUPLICATES, CALLS, GEMINI, SCHEDULES, FOLLOWUPS, MESSAGES, CAMPAIGNS, SALES, QUOTES, TELEGRAM, REPORTS, BACKUP, DIAGNOSTICS, CONSENT, OUTREACH, SETTINGS }

private fun navLabel(ru: String, en: String, ar: String) = when (currentUiLang) { UiLang.RU -> ru; UiLang.EN -> en; UiLang.AR -> ar }

internal val PHASE_ONE_NAVIGATION_GROUPS = listOf(
    listOf(PhaseOnePage.HOME, PhaseOnePage.CUSTOMERS, PhaseOnePage.DUPLICATES, PhaseOnePage.CALLS, PhaseOnePage.SETTINGS),
    listOf(PhaseOnePage.GEMINI, PhaseOnePage.SCHEDULES, PhaseOnePage.FOLLOWUPS, PhaseOnePage.MESSAGES, PhaseOnePage.OUTREACH),
    listOf(PhaseOnePage.CAMPAIGNS, PhaseOnePage.SALES, PhaseOnePage.QUOTES),
    listOf(PhaseOnePage.TELEGRAM, PhaseOnePage.REPORTS, PhaseOnePage.BACKUP, PhaseOnePage.DIAGNOSTICS, PhaseOnePage.CONSENT),
)

private fun navGroupLabel(index: Int) = when (index) {
    0 -> navLabel("Работа", "Workspace", "مساحة العمل")
    1 -> navLabel("Связь и автоматизация", "Communication", "الاتصالات والأتمتة")
    2 -> navLabel("Продажи", "Sales", "المبيعات")
    else -> navLabel("Управление", "Administration", "الإدارة")
}

private fun navPageLabel(page: PhaseOnePage): String = when (page) {
    PhaseOnePage.HOME -> navLabel("Главная", "Home", "الرئيسية")
    PhaseOnePage.CUSTOMERS -> navLabel("Клиенты", "Customers", "العملاء")
    PhaseOnePage.DUPLICATES -> navLabel("Дубликаты", "Duplicates", "العملاء المكررون")
    PhaseOnePage.CALLS -> navLabel("Звонки", "Calls", "المكالمات")
    PhaseOnePage.SETTINGS -> navLabel("Настройки", "Settings", "الإعدادات")
    PhaseOnePage.GEMINI -> "Gemini"
    PhaseOnePage.SCHEDULES -> navLabel("Расписание", "Schedules", "المواعيد")
    PhaseOnePage.FOLLOWUPS -> navLabel("Напоминания", "Follow-ups", "المتابعات")
    PhaseOnePage.MESSAGES -> navLabel("Сообщения", "Messages", "الرسائل")
    PhaseOnePage.CAMPAIGNS -> navLabel("Кампании", "Campaigns", "الحملات")
    PhaseOnePage.SALES -> navLabel("Продажи", "Sales", "المبيعات")
    PhaseOnePage.QUOTES -> navLabel("Котировки", "Quotes", "عروض الأسعار")
    PhaseOnePage.TELEGRAM -> "Telegram"
    PhaseOnePage.REPORTS -> navLabel("Отчёты", "Reports", "التقارير")
    PhaseOnePage.BACKUP -> navLabel("Резервные копии", "Backup", "النسخ الاحتياطي")
    PhaseOnePage.DIAGNOSTICS -> navLabel("Диагностика", "Diagnostics", "التشخيص")
    PhaseOnePage.CONSENT -> navLabel("Согласия", "Consent", "الموافقات")
    PhaseOnePage.OUTREACH -> navLabel("Автоматические сообщения", "Outreach", "التواصل التلقائي")
    PhaseOnePage.DETAIL -> ""
}

@Composable
internal fun PhaseOneNavigation(page: PhaseOnePage, onPage: (PhaseOnePage) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PHASE_ONE_NAVIGATION_GROUPS.forEachIndexed { index, group ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    navGroupLabel(index),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    group.forEach { destination ->
                        FilterChip(
                            selected = destination == page,
                            onClick = { onPage(destination) },
                            label = { Text(navPageLabel(destination), maxLines = 1) },
                            shape = RoundedCornerShape(50),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhaseOneContent(rt: GatewayRuntime, page: PhaseOnePage, customerId: String?,
    onOpenCustomer: (String) -> Unit, onBack: () -> Unit, onNavigate: (PhaseOnePage) -> Unit = {}) {
    when (page) {
        PhaseOnePage.HOME -> DashboardPage(rt, onOpenCustomer, onNavigate)
        PhaseOnePage.CUSTOMERS -> CustomersPage(rt, onOpenCustomer)
        PhaseOnePage.DETAIL -> CustomerDetailPage(rt, customerId, onBack)
        PhaseOnePage.DUPLICATES -> DuplicateCustomersPage(rt, onOpenCustomer)
        PhaseOnePage.CALLS -> CallsPage(rt, onOpenCustomer)
        PhaseOnePage.GEMINI, PhaseOnePage.SCHEDULES, PhaseOnePage.FOLLOWUPS, PhaseOnePage.MESSAGES -> PhaseTwoContent(rt, page)
        PhaseOnePage.CAMPAIGNS, PhaseOnePage.SALES, PhaseOnePage.QUOTES -> PhaseThreeContent(rt, page)
        PhaseOnePage.TELEGRAM, PhaseOnePage.REPORTS, PhaseOnePage.BACKUP, PhaseOnePage.DIAGNOSTICS -> PhaseFourContent(rt, page)
        PhaseOnePage.CONSENT -> ConsentCenterPage(rt, onOpenCustomer)
        PhaseOnePage.OUTREACH -> OutreachPage(rt)
        PhaseOnePage.SETTINGS -> Unit
    }
}

@Composable
private fun DashboardPage(
    rt: GatewayRuntime,
    onOpenCustomer: (String) -> Unit,
    onNavigate: (PhaseOnePage) -> Unit,
) {
    val health by rt.health.collectAsState()
    var count by remember { mutableStateOf(0L) }
    var recent by remember { mutableStateOf(emptyList<VoicxCustomer>()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(rt, refresh) {
        loading = true
        loadError = ""
        try {
            val loaded = withContext(Dispatchers.IO) {
                rt.localDatabaseCustomerCount() to rt.localDatabaseCustomerOptions(5, 0)
            }
            count = loaded.first
            recent = loaded.second
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = "تعذر تحميل بيانات لوحة التشغيل. تحقق من قاعدة البيانات ثم أعد المحاولة."
        } finally {
            loading = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("مركز العمليات", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("تحديث") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("العملاء", if (loading && count == 0L) "…" else count.toString(), Modifier.weight(1f))
            Metric("SIP", if (health.sip.ready) "جاهز" else "غير جاهز", Modifier.weight(1f))
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("حالة النظام", style = MaterialTheme.typography.titleMedium)
                DashboardStatusLine("البوابة", if (health.takeover) "مفعّلة" else "متوقفة", health.takeover)
                DashboardStatusLine("SIP", if (health.sip.ready) "جاهز" else "غير جاهز", health.sip.ready)
                DashboardStatusLine("الصوت", if (health.audioReady) "جاهز" else "يحتاج مراجعة", health.audioReady)
                Text(health.calls.summary, style = MaterialTheme.typography.bodyMedium)
                Text(health.readinessDetail, style = MaterialTheme.typography.bodySmall)
                if (health.privilegedDetail.isNotBlank()) {
                    Text(health.privilegedDetail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("اختصارات سريعة", style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(onClick = { onNavigate(PhaseOnePage.CUSTOMERS) }) { Text("العملاء") }
                    OutlinedButton(onClick = { onNavigate(PhaseOnePage.CALLS) }) { Text("المكالمات") }
                    OutlinedButton(onClick = { onNavigate(PhaseOnePage.GEMINI) }) { Text("Gemini") }
                    OutlinedButton(onClick = { onNavigate(PhaseOnePage.SCHEDULES) }) { Text("المواعيد") }
                    OutlinedButton(onClick = { onNavigate(PhaseOnePage.FOLLOWUPS) }) { Text("المتابعات") }
                    OutlinedButton(onClick = { onNavigate(PhaseOnePage.REPORTS) }) { Text("التقارير") }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("أحدث العملاء", style = MaterialTheme.typography.titleMedium)
            Text("${recent.size} من ${count}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (loading && recent.isEmpty()) {
            CircularProgressIndicator()
        } else if (loadError.isNotBlank()) {
            Text(loadError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else if (recent.isEmpty()) {
            Text("لا توجد بيانات عملاء بعد. افتح صفحة العملاء لإضافة أول عميل.")
            OutlinedButton(onClick = { onNavigate(PhaseOnePage.CUSTOMERS) }) { Text("إضافة عميل") }
        } else {
            recent.forEach { customer ->
                CustomerCard(customer) { customer.id?.let(onOpenCustomer) }
            }
        }
    }
}

@Composable
private fun DashboardStatusLine(label: String, value: String, ready: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            style = MaterialTheme.typography.labelLarge,
            color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier) {
    Card(modifier) { Column(Modifier.padding(14.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleLarge)
    } }
}

@Composable
private fun CustomersPage(rt: GatewayRuntime, onOpenCustomer: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var data by remember { mutableStateOf(emptyList<VoicxCustomer>()) }
    var showAdd by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val importJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) rt.importCustomersJson(uri) { result -> scope.launch { message = result; refresh++ } }
    }
    LaunchedEffect(query, refresh) {
        loading = true
        loadError = ""
        try {
            data = withContext(Dispatchers.IO) {
                if (query.isBlank()) rt.localDatabaseCustomerOptions(100, 0)
                else rt.searchLocalCustomers(query, 100)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = "تعذر تحميل العملاء. تحقق من قاعدة البيانات ثم أعد المحاولة."
        } finally {
            loading = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("العملاء", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("تحديث") }
                OutlinedButton(onClick = { importJson.launch(arrayOf("application/json", "text/json", "text/plain")) }) { Text("استيراد JSON") }
                Button(onClick = { showAdd = true }) { Text("إضافة عميل") }
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("بحث بالاسم أو الهاتف أو الشركة") }, singleLine = true)
        Text("النتائج: ${data.size}", style = MaterialTheme.typography.bodySmall)
        if (loading) CircularProgressIndicator()
        if (loadError.isNotBlank()) {
            Text(loadError, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("إعادة المحاولة") }
        } else if (!loading && data.isEmpty()) {
            Text(if (query.isBlank()) "لا يوجد عملاء محفوظون بعد." else "لا توجد نتائج مطابقة للبحث.")
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            data.forEach { c -> CustomerCard(c) { c.id?.let(onOpenCustomer) } }
        }
        if (message.isNotBlank()) Text(message)
    }
    if (showAdd) CustomerForm(null, { showAdd = false }) { c ->
        rt.saveCustomer(c) { result ->
            scope.launch {
                message = if (result.startsWith("خطأ")) result else "تم حفظ العميل بنجاح."
                showAdd = false
                refresh++
            }
        }
    }
}

@Composable
private fun CustomerCard(c: VoicxCustomer, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(c.name.ifBlank { "عميل دون اسم" }, style = MaterialTheme.typography.titleMedium)
                Text(c.company.ifBlank { c.role }, style = MaterialTheme.typography.bodySmall)
                Text(c.phone)
            }
            Text("التفاصيل ›", color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CustomerDetailPage(rt: GatewayRuntime, id: String?, onBack: () -> Unit) {
    var customer by remember(id) { mutableStateOf<VoicxCustomer?>(null) }
    var calls by remember(id) { mutableStateOf(emptyList<CallHistoryEntry>()) }
    var messages by remember(id) { mutableStateOf(emptyList<CustomerMessageEntry>()) }
    var edit by remember { mutableStateOf(false) }
    var showOutreach by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var loading by remember(id) { mutableStateOf(true) }
    var loadError by remember(id) { mutableStateOf("") }
    var refresh by remember(id) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, refresh) {
        loading = true
        loadError = ""
        try {
            if (!id.isNullOrBlank()) {
                val loaded = withContext(Dispatchers.IO) {
                    val loadedCustomer = rt.localCustomer(id)
                    loadedCustomer to loadedCustomer?.let {
                        rt.localCallHistory(it.phone, 20) to rt.localCustomerMessages(it.id.orEmpty(), 20)
                    }
                }
                customer = loaded.first
                loaded.second?.let { (loadedCalls, loadedMessages) -> calls = loadedCalls; messages = loadedMessages }
            } else {
                customer = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = "تعذر تحميل ملف العميل وسجل تواصله. أعد المحاولة."
        } finally {
            loading = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        TextButton(onClick = onBack) { Text("رجوع إلى العملاء") }
        val c = customer
        if (loading) CircularProgressIndicator()
        else if (loadError.isNotBlank()) {
            Text(loadError, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("إعادة المحاولة") }
        }
        else if (c == null) Text("تعذر العثور على العميل.")
        else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, style = MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { showOutreach = true }) { Text("متابعة تلقائية") }
                    OutlinedButton(onClick = { edit = true }) { Text("تعديل") }
                }
            }
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Info("الهاتف", c.phone); Info("الشركة", c.company); Info("الوظيفة", c.role)
                Info("النشاط التجاري", c.activity); Info("الموقع", c.location)
                Info("احتياج الوقود", c.fuelNeed); Info("الاستهلاك اليومي", c.dailyConsumption)
                Info("الاستهلاك الشهري", c.monthlyConsumption); Info("موعد التوريد المتوقع", c.expectedSupplyAt)
                Info("مصدر بيانات الملف", c.profileSource); Info("آخر تحديث", java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.updatedAt)))
                Info("واتساب", if (c.phoneHasWhatsApp) "الرقم مرتبط بواتساب" else "غير مرتبط بواتساب")
                Info("البريد الشخصي", c.personalEmail); Info("البريد المهني", c.workEmail)
                Info("موافقات التواصل", "SMS: ${if (c.smsContactConsent) "موافق" else "غير موافق"} | البريد: ${if (c.emailContactConsent) "موافق" else "غير موافق"} | WhatsApp: ${if (c.whatsappContactConsent) "موافق" else "غير موافق"}")
                Info("المجموعات", c.groups.joinToString("، ")); Info("الملاحظات", c.notes)
                Info("تعليمات Gemini", c.instructions)
            } }
            Text("سجل المكالمات (${calls.size})", style = MaterialTheme.typography.titleMedium)
            calls.forEach { CallCard(it) }
            Text("الرسائل (${messages.size})", style = MaterialTheme.typography.titleMedium)
            messages.forEach { m -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(if (m.direction == "inbound") "واردة" else "صادرة", style = MaterialTheme.typography.labelMedium)
                Text(m.body); Text(m.timeLabel, style = MaterialTheme.typography.bodySmall)
            } } }
            if (notice.isNotBlank()) Text(notice)
            if (showOutreach) OutreachStartDialog(rt, c, { showOutreach = false }) { notice = it }
            if (edit) CustomerForm(c, { edit = false }) { updated ->
                rt.saveCustomer(updated.copy(id = c.id, createdAt = c.createdAt)) { result ->
                    scope.launch {
                        notice = if (result.startsWith("خطأ")) result else "تم تحديث بيانات العميل."
                        customer = updated.copy(id = c.id); edit = false
                        if (!result.startsWith("خطأ")) {
                            calls = withContext(Dispatchers.IO) { rt.localCallHistory(updated.phone, 20) }
                            messages = withContext(Dispatchers.IO) { rt.localCustomerMessages(c.id.orEmpty(), 20) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Info(label: String, value: String) {
    if (value.isNotBlank()) Text("${label}: ${value}", style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun CustomerForm(initial: VoicxCustomer?, dismiss: () -> Unit, save: (VoicxCustomer) -> Unit) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var phone by remember(initial) { mutableStateOf(initial?.phone.orEmpty()) }
    var company by remember(initial) { mutableStateOf(initial?.company.orEmpty()) }
    var role by remember(initial) { mutableStateOf(initial?.role.orEmpty()) }
    var personalEmail by remember(initial) { mutableStateOf(initial?.personalEmail.orEmpty()) }
    var email by remember(initial) { mutableStateOf(initial?.workEmail.orEmpty()) }
    var hasWhatsApp by remember(initial) { mutableStateOf(initial?.phoneHasWhatsApp ?: false) }
    var smsConsent by remember(initial) { mutableStateOf(initial?.smsContactConsent ?: false) }
    var emailConsent by remember(initial) { mutableStateOf(initial?.emailContactConsent ?: false) }
    var whatsappConsent by remember(initial) { mutableStateOf(initial?.whatsappContactConsent ?: false) }
    var consentSource by remember(initial) { mutableStateOf("") }
    var consentEvidence by remember(initial) { mutableStateOf("") }
    var notes by remember(initial) { mutableStateOf(initial?.notes.orEmpty()) }
    var instructions by remember(initial) { mutableStateOf(initial?.instructions.orEmpty()) }
    var activity by remember(initial) { mutableStateOf(initial?.activity.orEmpty()) }
    var location by remember(initial) { mutableStateOf(initial?.location.orEmpty()) }
    var fuelNeed by remember(initial) { mutableStateOf(initial?.fuelNeed.orEmpty()) }
    var dailyConsumption by remember(initial) { mutableStateOf(initial?.dailyConsumption.orEmpty()) }
    var monthlyConsumption by remember(initial) { mutableStateOf(initial?.monthlyConsumption.orEmpty()) }
    var expectedSupplyAt by remember(initial) { mutableStateOf(initial?.expectedSupplyAt.orEmpty()) }
    var error by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (initial == null) "إضافة عميل" else "تعديل العميل") },
        text = { Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("اسم العميل") })
            OutlinedTextField(phone, { phone = it }, label = { Text("رقم الهاتف") })
            OutlinedTextField(company, { company = it }, label = { Text("الشركة") })
            OutlinedTextField(role, { role = it }, label = { Text("الوظيفة") })
            OutlinedTextField(activity, { activity = it }, label = { Text("النشاط التجاري") })
            OutlinedTextField(location, { location = it }, label = { Text("الموقع / المدينة / المنطقة") })
            OutlinedTextField(fuelNeed, { fuelNeed = it }, label = { Text("احتياج الوقود / النوع") })
            OutlinedTextField(dailyConsumption, { dailyConsumption = it }, label = { Text("الاستهلاك اليومي") })
            OutlinedTextField(monthlyConsumption, { monthlyConsumption = it }, label = { Text("الاستهلاك الشهري") })
            OutlinedTextField(expectedSupplyAt, { expectedSupplyAt = it }, label = { Text("موعد التوريد المتوقع") })
            OutlinedTextField(personalEmail, { personalEmail = it }, label = { Text("البريد الشخصي") })
            OutlinedTextField(email, { email = it }, label = { Text("البريد المهني") })
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = hasWhatsApp, onCheckedChange = { hasWhatsApp = it }); Text("الرقم مرتبط بواتساب") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = smsConsent, onCheckedChange = { smsConsent = it }); Text("موافقة صريحة على رسائل SMS التسويقية") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = emailConsent, onCheckedChange = { emailConsent = it }); Text("موافقة على البريد التسويقي") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = whatsappConsent, onCheckedChange = { whatsappConsent = it }); Text("موافقة على رسائل WhatsApp التسويقية") }
            OutlinedTextField(consentSource, { consentSource = it }, label = { Text("مصدر تغيير الموافقة (مثلاً: نموذج ورقي / طلب العميل)") })
            OutlinedTextField(consentEvidence, { consentEvidence = it }, label = { Text("دليل الموافقة أو سبب الإلغاء") })
            OutlinedTextField(notes, { notes = it }, label = { Text("ملاحظات") })
            OutlinedTextField(instructions, { instructions = it }, label = { Text("تعليمات المساعد") })
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = { TextButton(onClick = {
            val changedConsent = if (initial == null) (smsConsent || emailConsent || whatsappConsent) else
                smsConsent != initial.smsContactConsent || emailConsent != initial.emailContactConsent || whatsappConsent != initial.whatsappContactConsent
            val grantingConsent = (smsConsent && initial?.smsContactConsent != true) ||
                (emailConsent && initial?.emailContactConsent != true) ||
                (whatsappConsent && initial?.whatsappContactConsent != true)
            if (name.isBlank() || phone.isBlank()) error = "الاسم ورقم الهاتف مطلوبان"
            else if (changedConsent && consentSource.isBlank()) error = "حدد مصدر تغيير الموافقة لتوثيقها"
            else if (grantingConsent && consentEvidence.isBlank()) error = "أرفق دليلاً قبل منح الموافقة"
            else save(VoicxCustomer(id = initial?.id, name = name.trim(), phone = phone.trim(), company = company.trim(),
                role = role.trim(), personalEmail = personalEmail.trim(), workEmail = email.trim(),
                phoneHasWhatsApp = hasWhatsApp,
                emailContactConsent = emailConsent,
                whatsappContactConsent = whatsappConsent,
                smsContactConsent = smsConsent, consentSource = consentSource.trim(),
                consentEvidence = consentEvidence.trim(), consentActor = "local-device-user",
                notes = notes.trim(), instructions = instructions.trim(), groups = initial?.groups.orEmpty(),
                createdAt = initial?.createdAt ?: System.currentTimeMillis(), contactFieldsProvided = true,
                activity = activity.trim(), location = location.trim(), fuelNeed = fuelNeed.trim(),
                dailyConsumption = dailyConsumption.trim(), monthlyConsumption = monthlyConsumption.trim(),
                expectedSupplyAt = expectedSupplyAt.trim(), profileSource = if (initial == null) "manual" else "manual_correction"))
        }) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("إلغاء") } })
}

@Composable
private fun CallsPage(rt: GatewayRuntime, onOpenCustomer: (String) -> Unit) {
    val health by rt.health.collectAsState()
    var calls by remember { mutableStateOf(emptyList<CallHistoryEntry>()) }
    var source by remember { mutableStateOf("all") }
    var direction by remember { mutableStateOf("all") }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var detail by remember { mutableStateOf<CallDetail?>(null) }
    var detailRecordId by remember { mutableStateOf("") }
    var reanalyzing by remember { mutableStateOf(false) }
    var reanalysisStatus by remember { mutableStateOf("") }
    CallDetailDialog(detail, onClose = { detail = null }, onReanalyze = {
        val recordId = detailRecordId
        if (recordId.isNotBlank() && !reanalyzing) scope.launch {
            reanalyzing = true
            reanalysisStatus = ""
            val result = withContext(Dispatchers.IO) { rt.reanalyzeCall(recordId) }
            result.onSuccess {
                detail = withContext(Dispatchers.IO) { rt.callDetail(recordId) }
            }.onFailure { reanalysisStatus = it.message ?: "تعذر إعادة التحليل." }
            reanalyzing = false
        }
    }, analyzing = reanalyzing, reanalysisStatus = reanalysisStatus)
    LaunchedEffect(rt, refresh) {
        loading = true
        loadError = ""
        try {
            calls = withContext(Dispatchers.IO) { rt.localCallHistory(null, 200) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = "تعذر تحميل سجل المكالمات. أعد المحاولة."
        } finally {
            loading = false
        }
    }
    val visible = calls.filter { item ->
        val sourceMatches = source == "all" || item.source == source
        val directionValue = item.direction.lowercase()
        val directionMatches = direction == "all" ||
            (direction == "inbound" && directionValue in setOf("inbound", "incoming", "in", "واردة", "وارد")) ||
            (direction == "outbound" && directionValue in setOf("outbound", "outgoing", "out", "صادرة", "صادر"))
        sourceMatches && directionMatches
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("المكالمات وسجلها", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("تحديث") }
        }
        if (loadError.isNotBlank()) {
            Text(loadError, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { refresh++ }, enabled = !loading) { Text("إعادة المحاولة") }
        }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(13.dp)) {
            Text("تنبيه التسجيل والتحليل", style = MaterialTheme.typography.titleMedium)
            Text("تُحفظ مكالمات Gemini كمسارين صوتيين منفصلين داخل مساحة التطبيق الخاصة، وتُرسل إلى Gemini بعد انتهاء المكالمة لتحليل جودة الصوت والحوار. تأكد من وجود الإذن/الإفصاح المطلوب قبل التسجيل.", style = MaterialTheme.typography.bodySmall)
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(13.dp)) {
            Text("المكالمات الحالية", style = MaterialTheme.typography.titleMedium)
            Text(health.calls.summary); Text(health.session ?: "لا توجد مكالمة نشطة")
        } }
        Text("نوع المكالمة", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = source == "all", onClick = { source = "all" }, label = { Text("الكل") })
            FilterChip(selected = source == "sip", onClick = { source = "sip" }, label = { Text("SIP") })
            FilterChip(selected = source == "ai", onClick = { source = "ai" }, label = { Text("الذكاء الاصطناعي") })
        }
        Text("اتجاه المكالمة", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = direction == "all", onClick = { direction = "all" }, label = { Text("الكل") })
            FilterChip(selected = direction == "inbound", onClick = { direction = "inbound" }, label = { Text("واردة") })
            FilterChip(selected = direction == "outbound", onClick = { direction = "outbound" }, label = { Text("صادرة") })
        }
        Text("السجل (${visible.size})", style = MaterialTheme.typography.titleMedium)
        if (loading) CircularProgressIndicator()
        if (visible.isEmpty()) {
            Text(if (source == "sip") "لا توجد مكالمات SIP محفوظة بعد."
                else if (source == "ai") "لا توجد مكالمات ذكاء اصطناعي محفوظة بعد."
                else "لا توجد مكالمات محفوظة حسب عوامل التصفية المحددة.")
        } else {
            visible.forEach { item ->
                CallCard(item, onDetails = if (item.id.isBlank()) null else { { scope.launch { detailRecordId = item.id; reanalysisStatus = ""; detail = withContext(Dispatchers.IO) { rt.callDetail(item.id) } } } }) {
                    scope.launch {
                        val customer = withContext(Dispatchers.IO) { rt.searchLocalCustomers(item.phone, 1).firstOrNull() }
                        customer?.id?.let(onOpenCustomer)
                    }
                }
            }
        }
    }
}

@Composable
private fun CallCard(item: CallHistoryEntry, onDetails: (() -> Unit)? = null, onCustomer: (() -> Unit)? = null) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(when (item.source) { "sip" -> "مكالمة SIP"; "ai" -> "مكالمة الذكاء الاصطناعي"; else -> "مصدر المكالمة غير محدد" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(item.name.ifBlank { item.phone.ifBlank { "مكالمة" } }, style = MaterialTheme.typography.titleMedium)
        if (item.phone.isNotBlank()) Text(item.phone)
        Text("النتيجة: ${item.cause.ifBlank { "غير محددة" }}")
        if (item.direction.isNotBlank()) Text("الاتجاه: ${item.direction}")
        if (item.startedAt > 0) Text("بدأت: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.startedAt))}", style = MaterialTheme.typography.bodySmall)
        if (item.inputText.isNotBlank()) Text("ملخص العميل: ${item.inputText.take(250)}", style = MaterialTheme.typography.bodySmall)
        if (onDetails != null) TextButton(onClick = onDetails) { Text("تفاصيل وتحليل المكالمة") }
        if (onCustomer != null && item.phone.isNotBlank()) TextButton(onClick = onCustomer) { Text("فتح ملف العميل") }
    } }
}
