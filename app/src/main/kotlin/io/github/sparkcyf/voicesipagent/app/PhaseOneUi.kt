package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.text.style.TextOverflow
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class PhaseOnePage { HOME, CUSTOMERS, DETAIL, DUPLICATES, CALLS, GEMINI, SCHEDULES, FOLLOWUPS, MESSAGES, CAMPAIGNS, SALES, QUOTES, TELEGRAM, REPORTS, BACKUP, DIAGNOSTICS, CONSENT, OUTREACH, RECONCILIATION, AUDIT, LIVE, SETTINGS }

private fun navLabel(ru: String, en: String, ar: String) = when (currentUiLang) { UiLang.RU -> ru; UiLang.EN -> en; UiLang.AR -> ar }

internal val PHASE_ONE_NAVIGATION_GROUPS = listOf(
    listOf(PhaseOnePage.HOME, PhaseOnePage.CUSTOMERS, PhaseOnePage.DUPLICATES, PhaseOnePage.CALLS, PhaseOnePage.SETTINGS),
    listOf(PhaseOnePage.GEMINI, PhaseOnePage.SCHEDULES, PhaseOnePage.FOLLOWUPS, PhaseOnePage.MESSAGES, PhaseOnePage.OUTREACH, PhaseOnePage.RECONCILIATION, PhaseOnePage.LIVE),
    listOf(PhaseOnePage.CAMPAIGNS, PhaseOnePage.SALES, PhaseOnePage.QUOTES),
    listOf(PhaseOnePage.TELEGRAM, PhaseOnePage.REPORTS, PhaseOnePage.BACKUP, PhaseOnePage.DIAGNOSTICS, PhaseOnePage.CONSENT, PhaseOnePage.AUDIT),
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
    PhaseOnePage.RECONCILIATION -> navLabel("Сверка задач", "Reconciliation", "مصالحة المهام")
    PhaseOnePage.AUDIT -> navLabel("Журнал аудита", "Audit log", "سجل التدقيق")
    PhaseOnePage.LIVE -> navLabel("Текущий звонок", "Live call", "المكالمة الجارية")
    PhaseOnePage.DETAIL -> ""
}

/** Title shown in the top bar. Customer detail is contextual, so it has no drawer entry of its own. */
internal fun phaseOnePageTitle(page: PhaseOnePage): String =
    if (page == PhaseOnePage.DETAIL) navLabel("Клиент", "Customer", "تفاصيل العميل") else navPageLabel(page)

private fun navPageIcon(page: PhaseOnePage): ImageVector = when (page) {
    PhaseOnePage.HOME -> Icons.Filled.Home
    PhaseOnePage.CUSTOMERS -> Icons.Filled.People
    PhaseOnePage.DETAIL -> Icons.Filled.Person
    PhaseOnePage.DUPLICATES -> Icons.Filled.ContentCopy
    PhaseOnePage.CALLS -> Icons.Filled.Call
    PhaseOnePage.GEMINI -> Icons.Filled.AutoAwesome
    PhaseOnePage.SCHEDULES -> Icons.Filled.CalendarMonth
    PhaseOnePage.FOLLOWUPS -> Icons.Filled.Notifications
    PhaseOnePage.MESSAGES -> Icons.Filled.Sms
    PhaseOnePage.CAMPAIGNS -> Icons.Filled.Campaign
    PhaseOnePage.SALES -> Icons.Filled.BusinessCenter
    PhaseOnePage.QUOTES -> Icons.Filled.Receipt
    PhaseOnePage.TELEGRAM -> Icons.AutoMirrored.Filled.Send
    PhaseOnePage.REPORTS -> Icons.Filled.Assessment
    PhaseOnePage.BACKUP -> Icons.Filled.Backup
    PhaseOnePage.DIAGNOSTICS -> Icons.Filled.Build
    PhaseOnePage.CONSENT -> Icons.Filled.CheckCircle
    PhaseOnePage.OUTREACH -> Icons.Filled.Forum
    PhaseOnePage.RECONCILIATION -> Icons.Filled.Warning
    PhaseOnePage.AUDIT -> Icons.Filled.History
    PhaseOnePage.LIVE -> Icons.Filled.RecordVoiceOver
    PhaseOnePage.SETTINGS -> Icons.Filled.Settings
}

/** Sub-pages of Settings, shown Telegram-style as a list of rows that each open one page. */
internal enum class SettingsGroup { HOME, GATEWAY, SIP, AI, INTEGRATIONS, WHATSAPP, VOICEMAIL, ADVANCED, HELP }

internal fun settingsGroupTitle(g: SettingsGroup): String = when (g) {
    SettingsGroup.HOME -> navLabel("Настройки", "Settings", "الإعدادات")
    SettingsGroup.GATEWAY -> navLabel("Шлюз и работа", "Gateway & operation", "البوابة والتشغيل")
    SettingsGroup.SIP -> navLabel("SIP и сеть", "SIP & network", "SIP والشبكة")
    SettingsGroup.AI -> navLabel("Gemini и Telegram", "Gemini & Telegram", "Gemini وTelegram")
    SettingsGroup.INTEGRATIONS -> navLabel("Данные и интеграции", "Data & integrations", "البيانات والتكامل")
    SettingsGroup.WHATSAPP -> "WhatsApp"
    SettingsGroup.VOICEMAIL -> navLabel("Голосовая почта", "Voicemail", "البريد الصوتي")
    SettingsGroup.ADVANCED -> navLabel("Журнал и расширенные", "Log & advanced", "السجل والمتقدم")
    SettingsGroup.HELP -> navLabel("Помощь", "Help", "المساعدة")
}

private fun settingsGroupSubtitle(g: SettingsGroup): String = when (g) {
    SettingsGroup.GATEWAY -> navLabel("Перехват, фон, состояние", "Takeover, background, health", "التحويل والخلفية والحالة")
    SettingsGroup.SIP -> navLabel("Регистратор, АТС, аудио", "Registrar, PBX, audio", "المسجّل والمقسم والصوت")
    SettingsGroup.AI -> navLabel("Модель, голос, бот", "Model, voice, bot", "النموذج والصوت والبوت")
    SettingsGroup.INTEGRATIONS -> navLabel("База, Sheets, рассылки, API", "Database, Sheets, outreach, API", "القاعدة وSheets والتواصل وAPI")
    SettingsGroup.WHATSAPP -> navLabel("Мост уведомлений и правила", "Notification bridge and rules", "جسر الإشعارات والقواعد")
    SettingsGroup.VOICEMAIL -> navLabel("Приветствие и сообщения", "Greeting and messages", "التحية والرسائل")
    SettingsGroup.ADVANCED -> navLabel("Логи и диагностика", "Logs and diagnostics", "السجلات والتشخيص")
    SettingsGroup.HELP -> navLabel("Вопросы и поддержка", "FAQ and support", "الأسئلة الشائعة والدعم")
    SettingsGroup.HOME -> ""
}

private fun settingsGroupIcon(g: SettingsGroup): ImageVector = when (g) {
    SettingsGroup.GATEWAY -> Icons.Filled.PowerSettingsNew
    SettingsGroup.SIP -> Icons.Filled.Router
    SettingsGroup.AI -> Icons.Filled.AutoAwesome
    SettingsGroup.INTEGRATIONS -> Icons.Filled.Share
    SettingsGroup.WHATSAPP -> Icons.Filled.Forum
    SettingsGroup.VOICEMAIL -> Icons.Filled.Voicemail
    SettingsGroup.ADVANCED -> Icons.Filled.Build
    SettingsGroup.HELP -> Icons.Filled.Info
    SettingsGroup.HOME -> Icons.Filled.Settings
}

private val SETTINGS_ROW_COLORS = listOf(
    Color(0xFF549CDD), Color(0xFF76C84D), Color(0xFF8E85EE), Color(0xFFF28C48),
    Color(0xFF5FBED5), Color(0xFFE56555), Color(0xFFD669A3), Color(0xFF7C7794),
)

internal val SETTINGS_GROUPS_IN_ORDER = listOf(
    SettingsGroup.GATEWAY, SettingsGroup.SIP, SettingsGroup.AI, SettingsGroup.INTEGRATIONS,
    SettingsGroup.WHATSAPP, SettingsGroup.VOICEMAIL, SettingsGroup.ADVANCED, SettingsGroup.HELP,
)

/** Telegram-style settings home: profile card, then one grouped list of icon rows. */
@Composable
internal fun SettingsHome(onOpen: (SettingsGroup) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                VoicxAvatar("Voicx", 64.dp)
                Column {
                    Text("Voicx", style = MaterialTheme.typography.titleLarge)
                    Text("Voice SIP Agent", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column {
                SETTINGS_GROUPS_IN_ORDER.forEachIndexed { index, group ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(group) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(SETTINGS_ROW_COLORS[index % SETTINGS_ROW_COLORS.size]),
                            contentAlignment = Alignment.Center,
                        ) { Icon(settingsGroupIcon(group), contentDescription = null, tint = Color.White) }
                        Column(Modifier.weight(1f)) {
                            Text(settingsGroupTitle(group), style = MaterialTheme.typography.titleMedium)
                            Text(settingsGroupSubtitle(group), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
                    }
                    if (index < SETTINGS_GROUPS_IN_ORDER.lastIndex) HorizontalDivider(Modifier.padding(start = 68.dp))
                }
            }
        }
    }
}

/**
 * Drawer groups in Telegram order: the same [PHASE_ONE_NAVIGATION_GROUPS] destinations (each exactly once),
 * with Settings moved to the end of the list the way Telegram keeps it last.
 */
internal fun phaseOneDrawerGroups(): List<List<PhaseOnePage>> =
    PHASE_ONE_NAVIGATION_GROUPS
        .map { group -> group.filter { it != PhaseOnePage.SETTINGS } }
        .filter { it.isNotEmpty() } + listOf(listOf(PhaseOnePage.SETTINGS))

/** Telegram-style top bar: menu button on top-level pages, back arrow on contextual pages (customer detail, settings sub-pages). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhaseOneTopBar(page: PhaseOnePage, titleOverride: String?, showBack: Boolean, onMenu: () -> Unit, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(titleOverride ?: phaseOnePageTitle(page), maxLines = 1) },
        navigationIcon = {
            if (showBack) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = navLabel("Назад", "Back", "رجوع"))
                }
            } else {
                IconButton(onClick = onMenu) {
                    Icon(Icons.Filled.Menu, contentDescription = navLabel("Меню", "Menu", "القائمة"))
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primary,
            titleContentColor = MaterialTheme.colorScheme.onPrimary,
            navigationIconContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

/** Telegram-style side menu: profile header, grouped icon rows separated by dividers, Settings last. */
@Composable
internal fun PhaseOneDrawerSheet(
    page: PhaseOnePage,
    onPage: (PhaseOnePage) -> Unit,
    languageRow: @Composable () -> Unit,
) {
    ModalDrawerSheet {
        Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.linearGradient(listOf(VoicxColors.VioletDeep, VoicxColors.Violet, VoicxColors.Rose)))
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("V", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Column {
                        Text("Voicx", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("Voice SIP Agent", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                    }
                }
            }
            val groups = phaseOneDrawerGroups()
            groups.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                group.forEach { destination ->
                    NavigationDrawerItem(
                        label = { Text(navPageLabel(destination), maxLines = 1) },
                        icon = { Icon(navPageIcon(destination), contentDescription = null) },
                        selected = destination == page,
                        onClick = { onPage(destination) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Box(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { languageRow() }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun PhaseOneContent(rt: GatewayRuntime, page: PhaseOnePage, customerId: String?,
    onOpenCustomer: (String) -> Unit, onBack: () -> Unit, onNavigate: (PhaseOnePage) -> Unit = {}) {
    when (page) {
        PhaseOnePage.HOME -> DashboardPage(rt, onOpenCustomer, onNavigate)
        PhaseOnePage.CUSTOMERS -> CustomersPage(rt, onOpenCustomer)
        PhaseOnePage.DETAIL -> CustomerDetailPage(rt, customerId, onBack, onOpenCustomer)
        PhaseOnePage.DUPLICATES -> DuplicateCustomersPage(rt, onOpenCustomer)
        PhaseOnePage.CALLS -> CallsPage(rt, onOpenCustomer)
        PhaseOnePage.GEMINI, PhaseOnePage.SCHEDULES, PhaseOnePage.FOLLOWUPS, PhaseOnePage.MESSAGES -> PhaseTwoContent(rt, page)
        PhaseOnePage.CAMPAIGNS, PhaseOnePage.SALES, PhaseOnePage.QUOTES -> PhaseThreeContent(rt, page)
        PhaseOnePage.TELEGRAM, PhaseOnePage.REPORTS, PhaseOnePage.BACKUP, PhaseOnePage.DIAGNOSTICS -> PhaseFourContent(rt, page)
        PhaseOnePage.CONSENT -> ConsentCenterPage(rt, onOpenCustomer)
        PhaseOnePage.OUTREACH -> OutreachPage(rt)
        PhaseOnePage.RECONCILIATION -> ReconciliationPage(rt)
        PhaseOnePage.AUDIT -> AuditLogPage(rt)
        PhaseOnePage.LIVE -> LiveCallPage(rt)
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

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val allReady = health.takeover && health.sip.ready && health.audioReady
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(
                    Brush.linearGradient(
                        if (allReady) listOf(Color(0xFF167A4F), Color(0xFF2FB67A))
                        else listOf(VoicxColors.VioletDeep, VoicxColors.Violet, VoicxColors.Rose),
                    ),
                )
                .padding(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            navLabel("Центр операций", "Operations center", "مركز العمليات"),
                            color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (allReady) navLabel("Все системы работают", "All systems running", "كل الأنظمة تعمل")
                            else navLabel("Часть систем требует внимания", "Some systems need attention", "بعض الأنظمة تحتاج مراجعة"),
                            color = Color.White.copy(alpha = 0.88f), fontSize = 14.sp,
                        )
                    }
                    TextButton(
                        onClick = { refresh++ },
                        enabled = !loading,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.5f),
                        ),
                    ) { Text(navLabel("Обновить", "Refresh", "تحديث")) }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusPill(navLabel("Шлюз", "Gateway", "البوابة"), health.takeover)
                    StatusPill("SIP", health.sip.ready)
                    StatusPill(navLabel("Звук", "Audio", "الصوت"), health.audioReady)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric(navLabel("Клиенты", "Customers", "العملاء"), if (loading && count == 0L) "…" else count.toString(), Modifier.weight(1f), navPageIcon(PhaseOnePage.CUSTOMERS))
            Metric("SIP", if (health.sip.ready) navLabel("Готов", "Ready", "جاهز") else navLabel("Не готов", "Not ready", "غير جاهز"), Modifier.weight(1f), Icons.Filled.Router)
        }

        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(navLabel("Состояние системы", "System status", "حالة النظام"), style = MaterialTheme.typography.titleMedium)
                DashboardStatusLine(navLabel("Шлюз", "Gateway", "البوابة"), if (health.takeover) navLabel("Включён", "On", "مفعّلة") else navLabel("Выключен", "Off", "متوقفة"), health.takeover)
                DashboardStatusLine("SIP", if (health.sip.ready) navLabel("Готов", "Ready", "جاهز") else navLabel("Не готов", "Not ready", "غير جاهز"), health.sip.ready)
                DashboardStatusLine(navLabel("Звук", "Audio", "الصوت"), if (health.audioReady) navLabel("Готов", "Ready", "جاهز") else navLabel("Проверить", "Needs review", "يحتاج مراجعة"), health.audioReady)
                Text(health.calls.summary, style = MaterialTheme.typography.bodyMedium)
                Text(health.readinessDetail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (health.privilegedDetail.isNotBlank()) {
                    Text(health.privilegedDetail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Text(navLabel("Быстрые действия", "Quick actions", "اختصارات سريعة"), style = MaterialTheme.typography.titleMedium)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(
                PhaseOnePage.CUSTOMERS, PhaseOnePage.CALLS, PhaseOnePage.GEMINI, PhaseOnePage.SCHEDULES,
                PhaseOnePage.FOLLOWUPS, PhaseOnePage.MESSAGES, PhaseOnePage.SALES, PhaseOnePage.REPORTS,
            ).forEach { destination ->
                ShortcutTile(navPageIcon(destination), navPageLabel(destination)) { onNavigate(destination) }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(navLabel("Недавние клиенты", "Recent customers", "أحدث العملاء"), style = MaterialTheme.typography.titleMedium)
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
private fun Metric(label: String, value: String, modifier: Modifier, icon: ImageVector? = null) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) {
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
            }
            Column {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, ok: Boolean) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.2f)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(if (ok) Color(0xFFB9F6CA) else Color(0xFFFFCDD2)))
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ShortcutTile(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(98.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(46.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val AvatarColors = listOf(
    Color(0xFFE56555), Color(0xFFF28C48), Color(0xFF8E85EE), Color(0xFF76C84D),
    Color(0xFF5FBED5), Color(0xFF549CDD), Color(0xFFD669A3),
)

/** Telegram-style round avatar with initials on a colour picked deterministically from the name. */
@Composable
internal fun VoicxAvatar(name: String, size: Dp = 46.dp) {
    val initials = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }.ifEmpty { "?" }
    val color = AvatarColors[(name.hashCode() and 0x7fffffff) % AvatarColors.size]
    Box(
        Modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(listOf(color.copy(alpha = 0.85f), color))),
        contentAlignment = Alignment.Center,
    ) { Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.38f).sp) }
}

internal val PHASE_ONE_BOTTOM_TABS = listOf(
    PhaseOnePage.HOME, PhaseOnePage.CUSTOMERS, PhaseOnePage.CALLS, PhaseOnePage.MESSAGES, PhaseOnePage.SETTINGS,
)

/** Telegram-style bottom tab bar for the five most used destinations. */
@Composable
internal fun PhaseOneBottomBar(page: PhaseOnePage, onPage: (PhaseOnePage) -> Unit) {
    NavigationBar {
        PHASE_ONE_BOTTOM_TABS.forEach { destination ->
            NavigationBarItem(
                selected = destination == page,
                onClick = { onPage(destination) },
                icon = { Icon(navPageIcon(destination), contentDescription = null) },
                label = { Text(navPageLabel(destination), maxLines = 1, fontSize = 11.sp) },
                alwaysShowLabel = true,
            )
        }
    }
}

@Composable
private fun CustomersPage(rt: GatewayRuntime, onOpenCustomer: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filterField by remember { mutableStateOf(CustomerFilterField.ALL) }
    var data by remember { mutableStateOf(emptyList<VoicxCustomer>()) }
    var totalCount by remember { mutableLongStateOf(0L) }
    var showAdd by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val importJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) rt.importCustomersJson(uri) { result -> scope.launch { message = result; refresh++ } }
    }
    LaunchedEffect(query, filterField, refresh) {
        if (query.isNotBlank()) delay(250)
        loading = true
        loadError = ""
        data = emptyList()
        try {
            val result = withContext(Dispatchers.IO) {
                val allCount = rt.localDatabaseCustomerCount()
                val customers = if (query.isBlank()) rt.localDatabaseCustomerOptions(100, 0)
                    else rt.filterLocalCustomers(filterField, query, 100)
                allCount to customers
            }
            totalCount = result.first
            data = result.second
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
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("ابحث في ${customerFilterLabel(filterField)}") }, singleLine = true)
        Text("تصفية حسب الحقل", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            CustomerFilterField.values().forEach { field ->
                FilterChip(selected = filterField == field, onClick = { filterField = field }, label = { Text(customerFilterLabel(field)) })
            }
        }
        Text("المطابقات: ${data.size} | إجمالي العملاء: $totalCount${if (data.size >= 100) " (أول 100 نتيجة)" else ""}", style = MaterialTheme.typography.bodySmall)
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

private fun customerFilterLabel(field: CustomerFilterField): String = when (field) {
    CustomerFilterField.ALL -> "كل الحقول"
    CustomerFilterField.NAME -> "الاسم"
    CustomerFilterField.PHONE -> "الهاتف"
    CustomerFilterField.COMPANY -> "الشركة"
    CustomerFilterField.ROLE -> "الوظيفة"
    CustomerFilterField.ACTIVITY -> "النشاط"
    CustomerFilterField.LOCATION -> "الموقع"
    CustomerFilterField.GROUP -> "المجموعة"
}

@Composable
private fun CustomerCard(c: VoicxCustomer, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VoicxAvatar(c.name.ifBlank { c.phone })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.name.ifBlank { "عميل دون اسم" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = listOf(c.company, c.role).filter(String::isNotBlank).joinToString(" • ")
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val detail = listOf(c.activity, c.location).filter(String::isNotBlank).joinToString(" • ")
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.phone.isNotBlank()) {
                    Text(c.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                }
                if (c.groups.isNotEmpty()) Text(c.groups.joinToString("، "), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun CustomerDetailPage(rt: GatewayRuntime, id: String?, onBack: () -> Unit, onOpenCustomer: (String) -> Unit) {
    var customer by remember(id) { mutableStateOf<VoicxCustomer?>(null) }
    var calls by remember(id) { mutableStateOf(emptyList<CallHistoryEntry>()) }
    var messages by remember(id) { mutableStateOf(emptyList<CustomerMessageEntry>()) }
    var edit by remember { mutableStateOf(false) }
    var showOutreach by remember { mutableStateOf(false) }
    var outreachCustomer by remember(id) { mutableStateOf<VoicxCustomer?>(null) }
    var showCompanyProfile by remember { mutableStateOf(false) }
    var confirmQuickCall by remember { mutableStateOf(false) }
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
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.name, style = MaterialTheme.typography.headlineSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    OutlinedButton(onClick = { confirmQuickCall = true }, enabled = c.phone.isNotBlank()) { Text("اتصال ذكي") }
                    OutlinedButton(onClick = { showOutreach = true }) { Text("متابعة تلقائية") }
                    OutlinedButton(onClick = { edit = true }) { Text("تعديل") }
                }
            }
            if (c.company.isNotBlank()) OutlinedButton(onClick = { showCompanyProfile = true }) { Text("فتح ملف الشركة: ${c.company}") }
            CustomerSection("بيانات التواصل") {
                Info("الهاتف", c.phone); Info("الشركة", c.company); Info("الوظيفة", c.role)
                Info("البريد الشخصي", c.personalEmail); Info("البريد المهني", c.workEmail)
                Info("واتساب", if (c.phoneHasWhatsApp) "الرقم مرتبط بواتساب" else "غير مرتبط بواتساب")
            }
            CustomerSection("الاحتياجات التجارية") {
                Info("النشاط التجاري", c.activity); Info("الموقع", c.location)
                Info("احتياج الوقود", c.fuelNeed); Info("الاستهلاك اليومي", c.dailyConsumption)
                Info("الاستهلاك الشهري", c.monthlyConsumption); Info("موعد التوريد المتوقع", c.expectedSupplyAt)
                Info("المجموعات", c.groups.joinToString("، "))
            }
            CustomerSection("الموافقات والتدقيق") {
                Info("موافقات التواصل", "SMS: ${if (c.smsContactConsent) "موافق" else "غير موافق"} | البريد: ${if (c.emailContactConsent) "موافق" else "غير موافق"} | WhatsApp: ${if (c.whatsappContactConsent) "موافق" else "غير موافق"}")
                Info("مصدر بيانات الملف", c.profileSource)
                Info("آخر تحديث", java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.updatedAt)))
            }
            CustomerSection("معرفة وتعليمات المساعد") {
                Info("الملاحظات", c.notes)
                Info("تعليمات خاصة بهذا العميل", c.instructions)
            }
            Text("سجل المكالمات (${calls.size})", style = MaterialTheme.typography.titleMedium)
            if (calls.isEmpty()) Text("لا توجد مكالمات مسجلة لهذا العميل.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            calls.forEach { CallCard(it) }
            Text("الرسائل (${messages.size})", style = MaterialTheme.typography.titleMedium)
            if (messages.isEmpty()) Text("لا توجد رسائل مسجلة لهذا العميل.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            messages.forEach { m -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                Text(if (m.direction == "inbound") "واردة" else "صادرة", style = MaterialTheme.typography.labelMedium)
                Text(m.body); Text(m.timeLabel, style = MaterialTheme.typography.bodySmall)
            } } }
            if (notice.isNotBlank()) Text(notice)
            if (showOutreach) OutreachStartDialog(rt, outreachCustomer ?: c, { showOutreach = false; outreachCustomer = null }) { notice = it }
            if (showCompanyProfile) CompanyProfileDialog(rt, c.company,
                onDismiss = { showCompanyProfile = false },
                onOpenCustomer = { customerId -> showCompanyProfile = false; onOpenCustomer(customerId) },
                onOutreach = { target -> showCompanyProfile = false; outreachCustomer = target; showOutreach = true },
                onRequestCall = { target ->
                    showCompanyProfile = false
                    outreachCustomer = target
                    confirmQuickCall = true
                },
            )
            if (confirmQuickCall) AlertDialog(
                onDismissRequest = { confirmQuickCall = false },
                title = { Text("تأكيد الاتصال") },
                text = { Text("سيبدأ التطبيق محاولة اتصال ذكي إلى ${outreachCustomer?.name ?: c.name} (${outreachCustomer?.phone ?: c.phone}). هل تريد المتابعة؟") },
                confirmButton = { TextButton(onClick = {
                    val target = outreachCustomer ?: c
                    confirmQuickCall = false
                    rt.startAiCall(target.phone, target.name, target.role, target.company)
                    notice = "أُرسل طلب بدء الاتصال الذكي إلى ${target.name}. تحقق من حالة المكالمة في التطبيق."
                    outreachCustomer = null
                }) { Text("بدء الاتصال") } },
                dismissButton = { TextButton(onClick = { confirmQuickCall = false; outreachCustomer = null }) { Text("إلغاء") } },
            )
            if (edit) CustomerForm(c, { edit = false }) { updated ->
                rt.saveCustomer(updated.copy(id = c.id, createdAt = c.createdAt)) { result ->
                    scope.launch {
                        if (result.startsWith("خطأ")) {
                            notice = result
                        } else {
                            notice = "تم تحديث بيانات العميل."
                            customer = updated.copy(id = c.id, createdAt = c.createdAt)
                            edit = false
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
private fun CustomerSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun CompanyProfileDialog(
    rt: GatewayRuntime,
    company: String,
    onDismiss: () -> Unit,
    onOpenCustomer: (String) -> Unit,
    onOutreach: (VoicxCustomer) -> Unit,
    onRequestCall: (VoicxCustomer) -> Unit,
) {
    var customers by remember(company) { mutableStateOf(emptyList<VoicxCustomer>()) }
    var loading by remember(company) { mutableStateOf(true) }
    var error by remember(company) { mutableStateOf("") }
    var refresh by remember(company) { mutableIntStateOf(0) }
    LaunchedEffect(company, refresh) {
        loading = true
        error = ""
        try {
            customers = withContext(Dispatchers.IO) { rt.localCompanyCustomers(company, 100) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "تعذر تحميل أعضاء الشركة. أعد المحاولة."
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(company) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ملف الشركة مُجمّع محلياً من ملفات العملاء التي تحمل اسم الشركة نفسه.", style = MaterialTheme.typography.bodySmall)
                Text("العملاء المحمّلون: ${customers.size}${if (customers.size >= 100) " (عرض أول 100)" else ""}", style = MaterialTheme.typography.titleSmall)
                val activities = customers.map { it.activity.trim() }.filter(String::isNotBlank).distinct()
                val locations = customers.map { it.location.trim() }.filter(String::isNotBlank).distinct()
                if (activities.isNotEmpty()) Info("الأنشطة", activities.joinToString("، "))
                if (locations.isNotEmpty()) Info("المناطق", locations.joinToString("، "))
                if (loading) CircularProgressIndicator()
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { refresh++ }) { Text("إعادة المحاولة") }
                }
                customers.forEach { member ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(member.name, style = MaterialTheme.typography.titleSmall)
                            Text(listOf(member.role, member.phone).filter(String::isNotBlank).joinToString(" • "), style = MaterialTheme.typography.bodySmall)
                            val meta = listOf(member.activity, member.location).filter(String::isNotBlank).joinToString(" • ")
                            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                OutlinedButton(onClick = { member.id?.let(onOpenCustomer) }) { Text("ملف العميل") }
                                OutlinedButton(onClick = { onRequestCall(member) }, enabled = member.phone.isNotBlank()) { Text("اتصال ذكي") }
                                OutlinedButton(onClick = { onOutreach(member) }) { Text("متابعة") }
                            }
                        }
                    }
                }
                if (!loading && error.isBlank() && customers.isEmpty()) Text("لا يوجد عميل مسجل تحت هذا الاسم بعد.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

private enum class CustomerFormSection { PROFILE, NEEDS, CONTACT, AI }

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
    var groupsText by remember(initial) { mutableStateOf(initial?.groups.orEmpty().joinToString(", ")) }
    var activity by remember(initial) { mutableStateOf(initial?.activity.orEmpty()) }
    var location by remember(initial) { mutableStateOf(initial?.location.orEmpty()) }
    var fuelNeed by remember(initial) { mutableStateOf(initial?.fuelNeed.orEmpty()) }
    var dailyConsumption by remember(initial) { mutableStateOf(initial?.dailyConsumption.orEmpty()) }
    var monthlyConsumption by remember(initial) { mutableStateOf(initial?.monthlyConsumption.orEmpty()) }
    var expectedSupplyAt by remember(initial) { mutableStateOf(initial?.expectedSupplyAt.orEmpty()) }
    var error by remember { mutableStateOf("") }
    var section by remember { mutableStateOf(CustomerFormSection.PROFILE) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (initial == null) "إضافة عميل" else "تعديل العميل") },
        text = { Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                CustomerFormSection.values().forEach { item ->
                    FilterChip(selected = section == item, onClick = { section = item }, label = {
                        Text(when (item) {
                            CustomerFormSection.PROFILE -> "الملف"
                            CustomerFormSection.NEEDS -> "الاحتياجات"
                            CustomerFormSection.CONTACT -> "التواصل والموافقات"
                            CustomerFormSection.AI -> "معرفة AI"
                        })
                    })
                }
            }
            when (section) {
                CustomerFormSection.PROFILE -> {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("اسم العميل *") }, singleLine = true)
                    OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف *") }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
                    OutlinedTextField(company, { company = it }, Modifier.fillMaxWidth(), label = { Text("الشركة") }, singleLine = true)
                    OutlinedTextField(role, { role = it }, Modifier.fillMaxWidth(), label = { Text("الوظيفة") }, singleLine = true)
                    OutlinedTextField(activity, { activity = it }, Modifier.fillMaxWidth(), label = { Text("النشاط التجاري") })
                    OutlinedTextField(location, { location = it }, Modifier.fillMaxWidth(), label = { Text("الموقع / المدينة / المنطقة") })
                    OutlinedTextField(groupsText, { groupsText = it.take(400) }, Modifier.fillMaxWidth(), label = { Text("المجموعات (افصل بينها بفاصلة)") })
                }
                CustomerFormSection.NEEDS -> {
                    OutlinedTextField(fuelNeed, { fuelNeed = it }, Modifier.fillMaxWidth(), label = { Text("احتياج الوقود / النوع") })
                    OutlinedTextField(dailyConsumption, { dailyConsumption = it }, Modifier.fillMaxWidth(), label = { Text("الاستهلاك اليومي") })
                    OutlinedTextField(monthlyConsumption, { monthlyConsumption = it }, Modifier.fillMaxWidth(), label = { Text("الاستهلاك الشهري") })
                    OutlinedTextField(expectedSupplyAt, { expectedSupplyAt = it }, Modifier.fillMaxWidth(), label = { Text("موعد التوريد المتوقع") })
                }
                CustomerFormSection.CONTACT -> {
                    OutlinedTextField(personalEmail, { personalEmail = it }, Modifier.fillMaxWidth(), label = { Text("البريد الشخصي") }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email))
                    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("البريد المهني") }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email))
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = hasWhatsApp, onCheckedChange = { hasWhatsApp = it }); Text("الرقم مرتبط بواتساب") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = smsConsent, onCheckedChange = { smsConsent = it }); Text("موافقة صريحة على رسائل SMS التسويقية") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = emailConsent, onCheckedChange = { emailConsent = it }); Text("موافقة على البريد التسويقي") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = whatsappConsent, onCheckedChange = { whatsappConsent = it }); Text("موافقة على رسائل WhatsApp التسويقية") }
                    OutlinedTextField(consentSource, { consentSource = it }, Modifier.fillMaxWidth(), label = { Text("مصدر تغيير الموافقة") })
                    OutlinedTextField(consentEvidence, { consentEvidence = it }, Modifier.fillMaxWidth(), label = { Text("دليل الموافقة أو سبب الإلغاء") })
                }
                CustomerFormSection.AI -> {
                    Text("تُحفظ هذه المعرفة محلياً مع ملف العميل وتُرسل إلى Gemini كسياق مرجعي غير موثوق، ولا تمنحها صلاحية تجاوز قواعد النظام.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(notes, { notes = it.take(CustomerKnowledgePolicy.MAX_NOTES_LENGTH) }, Modifier.fillMaxWidth(),
                        label = { Text("ملاحظات داخلية عن العميل") }, supportingText = { Text("${notes.length}/${CustomerKnowledgePolicy.MAX_NOTES_LENGTH}") }, minLines = 3)
                    OutlinedTextField(instructions, { instructions = it.take(CustomerKnowledgePolicy.MAX_INSTRUCTIONS_LENGTH) }, Modifier.fillMaxWidth(),
                        label = { Text("معرفة وتفضيلات خاصة بالعميل") }, supportingText = { Text("${instructions.length}/${CustomerKnowledgePolicy.MAX_INSTRUCTIONS_LENGTH}") }, minLines = 4)
                }
            }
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
                notes = notes.trim(), instructions = instructions.trim(), groups = groupsText.split(',', '،').map { it.trim() }.filter(String::isNotBlank).distinctBy { it.lowercase(java.util.Locale.ROOT) },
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
