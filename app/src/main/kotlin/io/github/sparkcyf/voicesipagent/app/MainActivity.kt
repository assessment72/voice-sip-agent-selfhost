package io.github.sparkcyf.voicesipagent.app

import android.os.Bundle
import android.app.Activity
import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.sparkcyf.voicesipagent.gateway.BusyPolicy
import io.github.sparkcyf.voicesipagent.privileged.HealthKeys
import io.github.sparkcyf.voicesipagent.privileged.AudioMethod
import io.github.sparkcyf.voicesipagent.privileged.CallAccess
import io.github.sparkcyf.voicesipagent.privileged.ShizukuConnector
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope

class MainActivity : DialerRoleActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = GatewayRuntime.get(this)
        GatewayService.start(this)
        setContent {
            VoicxTheme {
                var showCrm by remember { mutableStateOf(false) }
                var showEmailProviderSettings by remember { mutableStateOf(false) }
                var showCampaigns by remember { mutableStateOf(false) }
                BackHandler(enabled = showCrm || showEmailProviderSettings || showCampaigns) {
                    when {
                        showEmailProviderSettings -> showEmailProviderSettings = false
                        showCampaigns -> showCampaigns = false
                        else -> showCrm = false
                    }
                }
                val message by roleMessage.collectAsState()
                when {
                    showEmailProviderSettings -> Scaffold { pad ->
                        io.github.sparkcyf.voicesipagent.app.crm.EmailProviderSettingsScreen(
                            Modifier.padding(pad), onBack = { showEmailProviderSettings = false },
                        )
                    }
                    showCampaigns -> Scaffold { pad ->
                        io.github.sparkcyf.voicesipagent.app.crm.CampaignsScreen(
                            Modifier.padding(pad), onBack = { showCampaigns = false },
                        )
                    }
                    showCrm -> Scaffold { pad ->
                        io.github.sparkcyf.voicesipagent.app.crm.CrmScreen(
                            Modifier.padding(pad), onBack = { showCrm = false },
                            onOpenProviderSettings = { showEmailProviderSettings = true },
                            onOpenCampaigns = { showCampaigns = true },
                        )
                    }
                    else -> Screen(runtime, Modifier, ::requestDialer, ::switchDialer,
                        ::chooseDialerInSettings, ::cancelDialerChange, ::setTakeoverFromUi, message,
                        onOpenCrm = { showCrm = true })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Screen(rt: GatewayRuntime, modifier: Modifier, requestDialer: () -> Unit, switchDialer: () -> Unit,
    chooseDialer: () -> Unit, cancelDialer: () -> Unit, setTakeover: (Boolean) -> Unit, roleMessage: String,
    onOpenCrm: () -> Unit) {
    val h by rt.health.collectAsState()
    val log by AppLog.tail.collectAsState()
    val cur by rt.settingsFlow.collectAsState()
    var phasePage by remember { mutableStateOf(PhaseOnePage.HOME) }
    var selectedCustomerId by remember { mutableStateOf<String?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val pageScroll = rememberScrollState()
    var settingsGroup by remember { mutableStateOf(SettingsGroup.HOME) }
    val inSettingsSub = phasePage == PhaseOnePage.SETTINGS && settingsGroup != SettingsGroup.HOME
    // Back order (the last registered enabled handler wins): close the menu, then customer detail -> customers,
    // then any other page -> home, then the system default (leave the app), like Telegram.
    BackHandler(enabled = phasePage != PhaseOnePage.HOME && phasePage != PhaseOnePage.DETAIL) {
        phasePage = PhaseOnePage.HOME
    }
    BackHandler(enabled = phasePage == PhaseOnePage.DETAIL) {
        selectedCustomerId = null
        phasePage = PhaseOnePage.CUSTOMERS
    }
    BackHandler(enabled = inSettingsSub) { settingsGroup = SettingsGroup.HOME }
    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
    LaunchedEffect(phasePage, settingsGroup) { pageScroll.scrollTo(0) }
    val goTo: (PhaseOnePage) -> Unit = {
        if (it != PhaseOnePage.DETAIL) selectedCustomerId = null
        settingsGroup = SettingsGroup.HOME
        phasePage = it
    }
    currentUiLang = UiLang.of(cur.uiLanguage)
    CompositionLocalProvider(LocalLayoutDirection provides if (currentUiLang == UiLang.AR) LayoutDirection.Rtl else LayoutDirection.Ltr) {
    ModalNavigationDrawer(
        drawerState = drawerState,
        // Swipe only closes an open menu; opening is via the menu button so sliders and horizontal lists keep their gestures.
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            PhaseOneDrawerSheet(
                page = phasePage,
                onPage = {
                    goTo(it)
                    scope.launch { drawerState.close() }
                },
                languageRow = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(when (currentUiLang) { UiLang.RU -> "Язык"; UiLang.EN -> "Language"; UiLang.AR -> "اللغة" }, style = MaterialTheme.typography.titleMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val lang = UiLang.of(cur.uiLanguage)
                            TextButton(onClick = { rt.setUiLanguage("ru") }, enabled = lang != UiLang.RU) { Text("РУ") }
                            TextButton(onClick = { rt.setUiLanguage("en") }, enabled = lang != UiLang.EN) { Text("EN") }
                            TextButton(onClick = { rt.setUiLanguage("ar") }, enabled = lang != UiLang.AR) { Text("ع") }
                            InfoButton("language")
                        }
                    }
                },
            )
        },
    ) {
    Scaffold(
        modifier = modifier,
        topBar = {
            PhaseOneTopBar(
                page = phasePage,
                titleOverride = if (inSettingsSub) settingsGroupTitle(settingsGroup) else null,
                showBack = phasePage == PhaseOnePage.DETAIL || inSettingsSub,
                onMenu = { scope.launch { drawerState.open() } },
                onBack = {
                    if (inSettingsSub) settingsGroup = SettingsGroup.HOME
                    else { selectedCustomerId = null; phasePage = PhaseOnePage.CUSTOMERS }
                },
            )
        },
        bottomBar = { if (phasePage != PhaseOnePage.DETAIL) PhaseOneBottomBar(phasePage, goTo) },
    ) { pad ->
    Column(
        Modifier.padding(pad).fillMaxSize().verticalScroll(pageScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (phasePage == PhaseOnePage.HOME) {
            VoicxBanner("Voicx", "Voice SIP Agent")
            androidx.compose.material3.OutlinedButton(onClick = onOpenCrm) {
                Text("العملاء / CRM")
            }
        }
        if (phasePage != PhaseOnePage.SETTINGS) {
            PhaseOneContent(
                rt = rt,
                page = phasePage,
                customerId = selectedCustomerId,
                onOpenCustomer = { id -> selectedCustomerId = id; phasePage = PhaseOnePage.DETAIL },
                onBack = { selectedCustomerId = null; phasePage = PhaseOnePage.CUSTOMERS },
                onNavigate = { destination ->
                    if (destination != PhaseOnePage.DETAIL) selectedCustomerId = null
                    phasePage = destination
                },
            )
        } else {
        if (settingsGroup == SettingsGroup.HOME) {
            SettingsHome { settingsGroup = it }
        }
        val sg = settingsGroup
        if (sg == SettingsGroup.GATEWAY) {
        Section(t("Перехват", "Takeover"), info = "takeover") {
            Toggle(t("Перехватывать звонки", "Take over calls"), cur.takeover, setTakeover) {
                when {
                    h.takeoverOffPending -> t("Выключится после текущего звонка", "Turning off after the current call")
                    h.takeoverOnPending -> t("Включится после завершения звонков", "Turning on after current calls end")
                    h.dialerChangeRunning -> t("Меняется звонилка по умолчанию", "Changing the default dialer")
                    h.dialerChangePending -> if (h.dialerChangeAcquire) t("Ожидание роли звонилки по умолчанию", "Waiting to become the default dialer") else t("Ожидание возврата прежней звонилки", "Waiting to restore your previous dialer")
                    cur.takeover -> if (h.cellularReady) t("Звонки переводятся на софтфон", "Calls are bridged to the PBX") else h.readinessDetail
                    h.holdsDialer && cur.keepDefaultDialer -> t("Шлюз выключен; роль звонилки сохранена", "Gateway off; keeping the default-dialer role")
                    h.holdsDialer -> t("Шлюз выключен; нужно вернуть звонилку", "Gateway off; dialer restoration needs attention")
                    else -> t("Шлюз выключен; звонки у вашей звонилки", "Gateway off; calls stay with your dialer")
                }
            }
            if (h.effectiveCallAccess == CallAccess.DIALER) {
                Text(t("Включение запросит роль звонилки по умолчанию. Выключение вернёт прежнюю, если не включено сохранение роли в Advanced.",
                        "Turning on requests the default-dialer role. Turning off restores your previous dialer unless you keep the role in Advanced settings."),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (h.settingsPending) Text(t("Настройки применятся после завершения звонков", "Settings will apply after current calls end"))
        }
        Section(t("Работа в фоне", "Background operation")) {
            val context = LocalContext.current
            Text(t("Служба работает с постоянным уведомлением и запускается после перезагрузки. Для HONOR отключи для приложения ограничения батареи.",
                "The service uses an ongoing notification and is started after reboot. On HONOR, remove battery restrictions for this app."),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }) {
                Text(t("Настройки оптимизации батареи", "Battery optimization settings"))
            }
        }
        Section(t("Состояние", "Health")) {
            val p = h.privileged
            Check("Shizuku", h.shizuku == ShizukuConnector.State.CONNECTED, "${h.shizuku} ${h.shizukuDetail}")
            Check(t("Доступ к звонкам", "Call access"), h.callAccessReady,
                if (h.effectiveCallAccess == CallAccess.DIALER) t("Звонилка по умолчанию", "Default dialer") else t("Рядом со звонилкой", "Alongside your dialer"))
            Check(t("Доступ к звуку вызова", "Call audio access"), h.audioReady)
            Check(t("Исключён из экономии батареи", "Doze allowlisted"), p?.get(HealthKeys.DOZE_ALLOWLISTED) == true)
            Check(t("Состояние SIP", "SIP status"), h.sip.ready, h.sip.detail)
            Text(h.readinessDetail, style = MaterialTheme.typography.bodySmall)
            if (h.effectiveCallAccess == CallAccess.DIALER && !h.holdsDialer) {
                Text(t("Режим звонилки по умолчанию мостит звонки. Для ручного набора верни обычную звонилку.",
                    "Default-dialer mode bridges calls through the PBX. For manual calling, switch back to your usual dialer."))
                if (cur.takeover && !h.dialerChangePending) {
                    Button(onClick = { setTakeover(true) }, enabled = h.dialerRoleAvailable && !h.dialerChangeRunning) { Text(t("Включить перехват", "Enable takeover")) }
                }
                if (!h.dialerRoleAvailable) Text(t("Выбор звонилки по умолчанию недоступен на этом устройстве.", "Default dialer selection is unavailable on this device."))
            }
            if (roleMessage.isNotEmpty()) Text(roleMessage)
            if (h.dialerChangeFailed || (h.holdsDialer && !cur.takeover && !cur.keepDefaultDialer)) {
                if (h.holdsDialer) OutlinedButton(onClick = switchDialer, enabled = !h.dialerChangeRunning) { Text(t("Вернуть прежнюю звонилку", "Restore previous dialer")) }
                OutlinedButton(onClick = chooseDialer, enabled = !h.dialerChangeRunning) { Text(t("Выбрать звонилку в настройках", "Choose dialer in Settings")) }
            }
            if (h.dialerChangePending) OutlinedButton(onClick = cancelDialer) { Text(t("Отменить смену звонилки", "Cancel dialer change")) }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (h.shizuku == ShizukuConnector.State.PERMISSION_REQUIRED || h.shizuku == ShizukuConnector.State.PERMISSION_DENIED) {
                    Button(onClick = { rt.shizuku.requestPermission() }) { Text(t("Выдать Shizuku", "Grant Shizuku")) }
                }
                OutlinedButton(onClick = { rt.runSetup() }) { Text(t("Перенастроить", "Re-run setup")) }
                OutlinedButton(onClick = { rt.restartSip() }) {
                    Text(if (cur.directOutboundSipEnabled) t("Перезапустить SIP", "Restart SIP") else t("Перерегистрация", "Re-register"))
                }
            }
        }
        Section(t("Звонок", "Call")) {
            Text(h.calls.summary)
            Text(h.session ?: t("Нет активной сессии", "No active session"))
        }
        }
        SettingsSection(rt, sg)
        if (sg == SettingsGroup.WHATSAPP) WhatsAppSettingsSection(rt)
        if (sg == SettingsGroup.VOICEMAIL) { VoicemailSettingsSection(rt); VoicemailMenuSection(rt) }
        if (sg == SettingsGroup.ADVANCED) {
        Section(t("حالة صوت المكالمة", "Call audio status")) {
            val p = h.privileged
            AdvancedDiagnostics.capabilityLines(
                p?.get(HealthKeys.DIRECT_AUDIO),
                p?.get(HealthKeys.REDIRECT_AUDIO),
                p?.get(HealthKeys.LOCAL_SUPPRESSION),
            ).forEach { Text(it) }
            Text(t("Выбранный способ: ", "Selected method: ") + AdvancedDiagnostics.methodName(cur.audioMethod))
            Text(if (p == null) t("Помощник не подключён: проверьте Shizuku.", "Helper not connected: check Shizuku.")
                else t("Помощник подключён.", "Helper connected."),
                style = MaterialTheme.typography.bodySmall)
        }
        Section(t("سجل تشغيل التطبيق", "Application log")) {
            val context = LocalContext.current
            var logFilter by remember { mutableStateOf(LogFilter.ALL) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(LogFilter.ALL to t("الكل", "All"), LogFilter.AUDIO to t("الصوت", "Audio"), LogFilter.PROBLEMS to t("المشاكل", "Problems")).forEach { (f, label) ->
                    if (logFilter == f) Button(onClick = { logFilter = f }) { Text(label) }
                    else OutlinedButton(onClick = { logFilter = f }) { Text(label) }
                }
            }
            val shownLog = AdvancedDiagnostics.filter(log, logFilter)
            val logText = shownLog.joinToString("\n")
            val callReport = AdvancedDiagnostics.lastCallReport(log).joinToString("\n")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Voicx application log", logText))
                }, enabled = log.isNotEmpty()) { Text(t("نسخ السجل", "Copy log")) }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Voicx application log")
                        putExtra(Intent.EXTRA_TEXT, logText)
                    }
                    context.startActivity(Intent.createChooser(send, t("مشاركة سجل التشغيل", "Share application log")))
                }, enabled = log.isNotEmpty()) { Text(t("مشاركة السجل", "Share log")) }
            }
            OutlinedButton(onClick = {
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Voicx last call report", callReport))
            }, enabled = callReport.isNotEmpty()) { Text(t("نسخ تقرير آخر مكالمة", "Copy last call report")) }
            Text(shownLog.takeLast(60).reversed().joinToString("\n"), fontFamily = FontFamily.Monospace,
                fontSize = 11.sp, lineHeight = 14.sp)
        }
        Section(t("ضبط محرك الصوت", "Voice engine tuning")) {
            var barge by remember(cur.voiceBargeInFrames) { mutableStateOf(cur.voiceBargeInFrames.toFloat()) }
            var echo by remember(cur.voiceEchoGuardPercent) { mutableStateOf(cur.voiceEchoGuardPercent.toFloat()) }
            Text(t("حساسية المقاطعة: ${(barge.toInt() * 20)} مللي ثانية من كلام المتصل توقف رد الذكاء الاصطناعي",
                "Interrupt sensitivity: ${barge.toInt() * 20} ms of caller speech stops the reply"))
            Slider(value = barge, onValueChange = { barge = it.roundToInt().toFloat() }, valueRange = 2f..8f, steps = 5,
                onValueChangeFinished = { rt.setVoiceTuning(barge.toInt(), echo.toInt()) })
            Text(t("أقل = أسرع مقاطعة لكن أكثر عرضة لنقرات الخط. أكثر = أثبت.",
                "Lower = faster interruption but more prone to line clicks. Higher = steadier."), style = MaterialTheme.typography.bodySmall)
            Text(t("حماية الصدى: ${echo.toInt()}%${if (echo.toInt() == 0) " (متوقفة)" else ""}",
                "Echo guard: ${echo.toInt()}%${if (echo.toInt() == 0) " (off)" else ""}"))
            Slider(value = echo, onValueChange = { echo = it.roundToInt().toFloat() }, valueRange = 0f..30f,
                onValueChangeFinished = { rt.setVoiceTuning(barge.toInt(), echo.toInt()) })
            Text(t("يتجاهل صوتاً أضعف بكثير من صوت الرد الجاري تشغيله، أي صدى لا كلام. ارفعه إن قاطع الرد نفسه؛ أنزله أو أوقفه إن لم يقاطعك المتصل الهادئ.",
                "Ignores audio far quieter than the reply being played, i.e. echo rather than speech. Raise it if the reply interrupts itself; lower or turn it off if a quiet caller cannot interrupt."),
                style = MaterialTheme.typography.bodySmall)
            Text(t("يُطبَّق من المكالمة التالية.", "Applies from the next call."), style = MaterialTheme.typography.bodySmall)
            if (cur.autoAudioOverride > 0) {
                Text(t("الوضع التلقائي يتذكر طريقة التقاط بديلة: ${AdvancedDiagnostics.methodName(cur.autoAudioOverride)}",
                    "Automatic mode remembers a fallback capture method: ${AdvancedDiagnostics.methodName(cur.autoAudioOverride)}"))
                OutlinedButton(onClick = { rt.resetAutoAudioOverride() }) { Text(t("مسح الطريقة المحفوظة", "Clear remembered method")) }
            }
        }
        var advanced by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { advanced = !advanced }) { Text(if (advanced) t("Скрыть доп. настройки", "Hide advanced settings") else t("Дополнительные настройки", "Advanced settings")) }
        if (advanced) {
            Section(t("Интеграция с системой", "Platform integration")) {
                Choice(t("Доступ к звонкам", "Call access"), listOf(CallAccess.AUTO, CallAccess.COMPANION, CallAccess.DIALER), cur.callAccess,
                    { when (it) { CallAccess.AUTO -> t("Авто", "Automatic"); CallAccess.COMPANION -> t("Рядом", "Alongside dialer"); else -> t("Звонилка", "Default dialer") } },
                    info = "call_access") {
                    rt.applySettings(cur.copy(callAccess = it))
                }
                Toggle(t("Сохранять роль звонилки при выключении", "Keep default-dialer role when gateway is off"), cur.keepDefaultDialer,
                    { rt.setKeepDefaultDialer(it) }, info = "keep_dialer") {
                    t("Применится при следующем выключении перехвата. Прежнюю звонилку можно вернуть кнопкой ниже.",
                        "Applies the next time takeover is switched off. Restore manually below when needed.")
                }
                if (h.holdsDialer) {
                    OutlinedButton(onClick = switchDialer, enabled = !h.dialerChangeRunning) { Text(t("Вернуть прежнюю звонилку", "Restore previous dialer")) }
                } else if (h.dialerRoleAvailable) {
                    OutlinedButton(onClick = requestDialer, enabled = !h.dialerChangeRunning) { Text(t("Стать звонилкой по умолчанию", "Become default dialer")) }
                }
                OutlinedButton(onClick = chooseDialer, enabled = !h.dialerChangeRunning) { Text(t("Выбрать звонилку в настройках", "Choose dialer in Settings")) }
                Choice(t("Способ захвата звука", "Cellular audio"), listOf(AudioMethod.AUTO, AudioMethod.LEGACY, AudioMethod.OFFICIAL), cur.audioMethod,
                    { when (it) { AudioMethod.AUTO -> t("Авто", "Automatic"); AudioMethod.LEGACY -> t("Прямой тракт", "Direct telephony"); else -> t("Переадресация", "Call redirection") } },
                    enabled = { it != AudioMethod.OFFICIAL || Build.VERSION.SDK_INT >= 33 }, info = "audio_method") {
                    rt.applySettings(cur.copy(audioMethod = it))
                }
                Text(t("★ Если звонок соединился, но никого не слышно — переключай именно этот параметр (подробно в ⓘ).",
                        "★ If a call connects but nobody is heard, switch this very setting (details in ⓘ)."),
                    style = MaterialTheme.typography.bodySmall)
                Text(t("Авто: если звонок захватил только цифровую тишину, следующий авто-звонок сам попробует другой способ. Не зависит от переключателя динамика ниже.",
                        "Automatic: if a call captured only digital silence, the next automatic call switches to the other method by itself. Independent of the speaker switch below."),
                    style = MaterialTheme.typography.bodySmall)
                Text(t("Глушение динамика влияет только на телефон; звук к Gemini и от него не меняется.",
                        "Muting the handset speaker only affects this phone; audio to and from Gemini is unchanged."),
                    style = MaterialTheme.typography.bodySmall)
                Toggle(t("Глушить динамик шлюза", "Mute local call output"), cur.muteEarpiece, { rt.setMuteEarpiece(it) }, info = "mute_earpiece") {
                    val backendAvailable = when (cur.audioMethod) {
                        AudioMethod.LEGACY -> h.privileged?.get(HealthKeys.DIRECT_AUDIO) == true
                        AudioMethod.OFFICIAL -> h.privileged?.get(HealthKeys.REDIRECT_AUDIO) == true
                        else -> true
                    }
                    if (!cur.muteEarpiece)
                        t("Оставляет звук вызова в динамике; микрофон глушится. С следующего звонка.",
                            "Keeps normal call output for local listening; microphone stays muted. Applies from next call.")
                    else if (h.privileged?.get(HealthKeys.LOCAL_SUPPRESSION) == true && backendAvailable)
                        t("Глушит звук вызова, если поддерживается; с следующего звонка", "Mutes call output when supported; applies from next call")
                    else t("Недоступно с текущей платформой или методом звука", "Unavailable with the current platform or audio method")
                }
                Toggle(t("Эхо-тест (зацикливание входящих)", "Loopback test (echo inbound calls)"), h.loopbackTest, { rt.setLoopbackTest(it) }, info = "loopback") { t("Возвращает входящие эхом вместо соединения с софтфоном", "Echoes incoming calls instead of connecting the PBX") }
                Toggle(t("Подробный журнал", "Debug log"), cur.sipDebugLog, { rt.setSipDebugLog(it) }, info = "debug_log") { t("Подробные логи, номера маскируются", "Info-level logs with masked numbers") }
            }
            Section(t("Диагностика", "Diagnostics")) {
                Text("Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}")
                Text("requestedCallAccess=${cur.callAccess} effective=${h.effectiveCallAccess} audio=${cur.audioMethod}")
                Text(h.privileged?.entries?.joinToString("\n") { "${it.key}=${it.value}" } ?: t("Ожидание помощника", "Waiting for helper"))
                Text(h.privilegedDetail)
                Text(h.lastSetupLog)
                Text(t("Счётчики звука не доказывают доставку. Проверяй обе стороны на слух.",
                    "Audio access and frame counters do not verify remote delivery. Verify both directions on this device."))
            }
        }
        }
        if (sg == SettingsGroup.HELP) {
            FaqSection()
            DonateFooter()
        }
        }
    }
    }
    }
    }
}

@Composable
private fun WhatsAppSettingsSection(rt: GatewayRuntime) {
    val cur by rt.settingsFlow.collectAsState()
    val context = LocalContext.current
    var endpoint by remember(cur) { mutableStateOf(cur.whatsappEndpoint) }
    var token by remember(cur) { mutableStateOf(cur.whatsappToken) }
    var localReplyText by remember(cur) { mutableStateOf(cur.whatsappLocalReplyText) }
    var result by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var statusTick by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        while (true) {
            statusTick = System.currentTimeMillis()
            delay(2_000)
        }
    }
    @Suppress("UNUSED_VARIABLE")
    val refreshMarker = statusTick
    val bridgeStatus = WhatsAppBridge.readStatus(context)
    val notificationAccess = WhatsAppBridge.notificationAccessEnabled(context)
    val statusText = when {
        !cur.whatsappEnabled -> t("الجسر متوقف", "Bridge disabled")
        !notificationAccess -> t("الجسر مفعّل، لكن صلاحية الإشعارات غير مفعّلة", "Bridge enabled, notification access is disabled")
        bridgeStatus.connected -> t("الخادم متصل", "Server connected")
        else -> t("الخادم غير متصل أو لم تتم عملية إرسال ناجحة بعد", "Server offline or no successful delivery yet")
    }
    Section(t("جسر إشعارات WhatsApp", "WhatsApp notification bridge")) {
        Text(
            t("يقرأ إشعارات WhatsApp الرسمية فقط، ثم يرسل اسم المرسل والرسالة والمجموعة إلى خادم العيادة. لا يغيّر SIP أو Gemini أو المكالمات. يعمل بعد منح صلاحية الوصول إلى الإشعارات.",
                "Reads official WhatsApp notifications only, then sends sender, message and group to the clinic server. It does not change SIP, Gemini or calls. Enable notification access below."),
            style = MaterialTheme.typography.bodySmall,
        )
        Toggle(t("تفعيل الجسر", "Enable bridge"), cur.whatsappEnabled, {
            rt.updateWhatsAppSettings(it, endpoint, token)
        })
        Text(t("التطبيقات المسموحة للرد", "Apps allowed to be answered"), style = MaterialTheme.typography.titleSmall)
        Toggle(t("واتساب", "WhatsApp"), cur.whatsappAllowPersonal, { rt.setWhatsAppApps(it, cur.whatsappAllowBusiness) })
        Toggle(t("واتساب للأعمال", "WhatsApp Business"), cur.whatsappAllowBusiness, { rt.setWhatsAppApps(cur.whatsappAllowPersonal, it) })
        if (!cur.whatsappAllowPersonal && !cur.whatsappAllowBusiness) {
            Text(t("لم تختر أي تطبيق: لن يتم الرد على أي رسالة.", "No app selected: no message will be answered."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Toggle(t("الرد المحلي التلقائي", "Local automatic replies"), cur.whatsappLocalRepliesEnabled, {
            rt.updateWhatsAppSettings(
                cur.whatsappEnabled, endpoint, token, cur.whatsappRepliesEnabled, it, localReplyText,
            )
        })
        Text(
            t("نص ثابت يُرسل من الهاتف. إذا كان رد الخادم مفعّلاً يُستخدم هذا النص احتياطياً فقط عند فشل الخادم.",
                "Fixed text sent from the phone. With server replies on, it is only the fallback when the server fails."),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = localReplyText,
            onValueChange = { localReplyText = it },
            label = { Text(t("نص الرد المحلي", "Local reply text")) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Toggle(t("إرسال رد الخادم إلى العميل تلقائياً", "Send server replies to the customer"), cur.whatsappRepliesEnabled, {
            rt.updateWhatsAppSettings(cur.whatsappEnabled, endpoint, token, it)
        })
        Text(
            statusText,
            style = MaterialTheme.typography.titleSmall,
            color = if (cur.whatsappEnabled && notificationAccess && bridgeStatus.connected)
                Color(0xFF188038) else MaterialTheme.colorScheme.error,
        )
        Text(
            if (notificationAccess)
                t("صلاحية قراءة الإشعارات مفعّلة", "Notification access is enabled")
            else t("صلاحية قراءة الإشعارات غير مفعّلة", "Notification access is not enabled"),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(t("الرسائل المعلقة: ${WhatsAppBridge.pendingCount(context)}", "Pending messages: ${WhatsAppBridge.pendingCount(context)}"), style = MaterialTheme.typography.bodySmall)
        if (bridgeStatus.lastSuccessAt > 0L) {
            Text(t("آخر إرسال ناجح: ${formatWhatsAppTime(bridgeStatus.lastSuccessAt)}", "Last successful delivery: ${formatWhatsAppTime(bridgeStatus.lastSuccessAt)}"), style = MaterialTheme.typography.bodySmall)
        }
        if (bridgeStatus.lastError.isNotBlank()) {
            Text(t("آخر خطأ: ${bridgeStatus.lastError}", "Last error: ${bridgeStatus.lastError}"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = { WhatsAppBridge.openNotificationAccessSettings(context) }) {
            Text(t("فتح صلاحية إشعارات Android", "Open Android notification access"))
        }
        Field(t("عنوان الخادم", "Server endpoint"), endpoint) { endpoint = it }
        OutlinedTextField(
            value = token, onValueChange = { token = it },
            label = { Text(t("مفتاح الاتصال", "Connection token")) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(t("يُخزّن المفتاح عبر Android Keystore. الرسائل غير المرسلة تُحفظ محلياً حتى عودة الإنترنت، مع منع التكرار.",
            "The token is encrypted with Android Keystore. Failed deliveries are queued locally until connectivity returns, with duplicate protection."),
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                rt.updateWhatsAppSettings(
                    cur.whatsappEnabled, endpoint, token, cur.whatsappRepliesEnabled,
                    cur.whatsappLocalRepliesEnabled, localReplyText,
                )
                result = t("تم حفظ إعدادات WhatsApp", "WhatsApp settings saved")
            }) {
                Text(t("حفظ", "Save"))
            }
            OutlinedButton(enabled = !testing, onClick = {
                testing = true
                result = t("جارٍ اختبار الاتصال…", "Testing connection…")
                scope.launch {
                    result = withContext(Dispatchers.IO) {
                        runCatching { "${t("تم الوصول إلى الخادم", "Server reachable")}: ${WhatsAppBridge.testConnection(context, endpoint, token)}" }
                            .getOrElse { "${t("فشل الاتصال", "Connection failed")}: ${it.message.orEmpty()}" }
                    }
                    testing = false
                }
            }) {
                Text(if (testing) t("جارٍ الاختبار…", "Testing…") else t("اختبار الاتصال", "Test connection"))
            }
        }
        if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        WhatsAppRulesSection(rt)
    }
}

private fun formatWhatsAppTime(epochMillis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))

/**
 * Optional, voluntary donation link (DonationAlerts). The app stays free (GPL-2.0-or-later);
 * this changes nothing.
 */
private const val DONATE_DA_URL = "https://www.donationalerts.com/r/hinducoder"

@Composable
private fun DonateFooter() {
    val uri = LocalUriHandler.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            t("♡ Поддержать разработку (добровольно)", "♡ Support development (optional)"),
            modifier = Modifier.clickable { runCatching { uri.openUri(DONATE_DA_URL) } },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
        )
    }
}

@Composable
private fun FaqSection() {
    var open by remember { mutableStateOf(false) }
    Section(t("Справка и частые вопросы", "Help & FAQ")) {
        OutlinedButton(onClick = { open = !open }) {
            Text(if (open) t("Скрыть", "Hide") else t("Показать справку / рекомендации клиентов", "Show help / recommended clients"))
        }
        if (open) {
            val lang = currentUiLang
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                faqEntries(lang).forEach { (q, a) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(q, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(a, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(rt: GatewayRuntime, group: SettingsGroup) {
    // Re-seed the form whenever settings change elsewhere (e.g. adb provisioning).
    val cur by rt.settingsFlow.collectAsState()
    var serverMode by remember(cur) { mutableStateOf(cur.serverMode) }
    var directOutboundSipEnabled by remember(cur) { mutableStateOf(cur.directOutboundSipEnabled) }
    var directOutboundSipUri by remember(cur) { mutableStateOf(cur.directOutboundSipUri) }
    var localPort by remember(cur) { mutableStateOf(cur.localSipPort.toString()) }
    var server by remember(cur) { mutableStateOf(cur.server) }
    var port by remember(cur) { mutableStateOf(cur.port.toString()) }
    var user by remember(cur) { mutableStateOf(cur.username) }
    var password by remember(cur) { mutableStateOf(cur.password) }
    var target by remember(cur) { mutableStateOf(cur.inboundTarget) }
    var humanHandoffTarget by remember(cur) { mutableStateOf(cur.humanHandoffTarget) }
    var prefixes by remember(cur) { mutableStateOf(cur.allowedPrefixes) }
    var domain by remember(cur) { mutableStateOf(cur.domain) }
    var stack by remember(cur) { mutableStateOf(cur.sipStack) }
    var transport by remember(cur) { mutableStateOf(SipTransport.of(cur.sipTransport) ?: SipTransport.UDP) }
    var srtp by remember(cur) { mutableStateOf(SrtpPolicy.of(cur.srtp) ?: SrtpPolicy.OPTIONAL) }
    var busy by remember(cur) { mutableStateOf(cur.busyPolicy) }
    var lease by remember(cur) { mutableStateOf(cur.registrarLeaseSec.toString()) }
    var regPassword by remember(cur) { mutableStateOf(cur.registrarPassword) }
    var bridgeUrl by remember(cur) { mutableStateOf(cur.controlBridgeUrl) }
    var bridgeDeviceId by remember(cur) { mutableStateOf(cur.controlBridgeDeviceId) }
    var bridgeToken by remember(cur) { mutableStateOf(cur.controlBridgeToken) }
    var telegramBotToken by remember(cur) { mutableStateOf(cur.telegramBotToken) }
    var telegramAllowedUserId by remember(cur) { mutableStateOf(if (cur.telegramAllowedUserId > 0) cur.telegramAllowedUserId.toString() else "") }
    var geminiApiKey by remember(cur) { mutableStateOf(cur.geminiApiKey) }
    var geminiUseOpusRelay by remember(cur) { mutableStateOf(cur.geminiUseOpusRelay) }
    // Secrets are intentionally never copied from settingsFlow into Compose state or a text field.
    var outreachManusApiKey by remember { mutableStateOf("") }
    var outreachWhatsAppAccessToken by remember { mutableStateOf("") }
    var outreachConnectorId by remember(cur) { mutableStateOf(cur.manusGmailConnectorId) }
    var outreachPhoneNumberId by remember(cur) { mutableStateOf(cur.whatsappPhoneNumberId) }
    var outreachGraphVersion by remember(cur) { mutableStateOf(cur.whatsappGraphVersion) }
    var outreachLanguage by remember(cur) { mutableStateOf(cur.whatsappTemplateLanguage) }
    var outreachTemplates by remember { mutableStateOf(CustomerOutreachTemplates.defaults) }
    var outreachStatus by remember { mutableStateOf("") }
    var outreachBusy by remember { mutableStateOf(false) }
    val outreachScope = rememberCoroutineScope()
    var geminiSpeechRate by remember(cur) { mutableStateOf(cur.geminiSpeechRate) }
    var geminiAutoSpeechRate by remember(cur) { mutableStateOf(cur.geminiAutoSpeechRate) }
    var firstCallInstruction by remember { mutableStateOf("") }
    var reminderCallInstruction by remember { mutableStateOf("") }
    var busyCallInstruction by remember { mutableStateOf("") }
    var firebaseProjectId by remember(cur) { mutableStateOf(cur.firebaseProjectId) }
    var firebaseApiKey by remember { mutableStateOf("") }
    var firebaseApplicationId by remember(cur) { mutableStateOf(cur.firebaseApplicationId) }
    var firebaseResult by remember { mutableStateOf("") }
    var smsApiKey by remember { mutableStateOf("") }
    var smsSettingsResult by remember { mutableStateOf("") }
    var smsSettingsBusy by remember { mutableStateOf(false) }
    val smsSettingsScope = rememberCoroutineScope()
    var googleSheetsId by remember(cur) { mutableStateOf(cur.googleSheetsSpreadsheetId) }
    var googleSheetsResult by remember { mutableStateOf("") }
    var telegramTestRunning by remember { mutableStateOf(false) }
    var telegramTestResult by remember { mutableStateOf("") }
    val telegramScope = rememberCoroutineScope()
    LaunchedEffect(rt) {
        rt.loadCallInstructionTemplates { templates ->
            firstCallInstruction = templates["first"].orEmpty()
            reminderCallInstruction = templates["reminder"].orEmpty()
            busyCallInstruction = templates["busy_retry"].orEmpty()
        }
        rt.loadCustomerOutreachTemplates { templates ->
            outreachScope.launch {
                withContext(Dispatchers.Main) {
                    outreachTemplates = templates.sortedBy { it.stage }
                }
            }
        }
    }
    val context = LocalContext.current
    val googleAuthLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.data == null) {
            googleSheetsResult = t("لم تُرجع Google نتيجة التفويض (رمز ${result.resultCode})", "Google returned no authorization result (code ${result.resultCode})")
        } else runCatching {
            val activity = context as? Activity ?: error("Activity unavailable")
            val auth = Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(result.data!!)
            val token = auth.accessToken.orEmpty()
            require(token.isNotBlank()) { "Google did not return an access token" }
            rt.updateGoogleSheetsSettings(googleSheetsId, token) { googleSheetsResult = it }
        }.onFailure { error ->
            googleSheetsResult = t(
                "رفض Google التفويض: ${error.javaClass.simpleName}: ${error.message.orEmpty().take(180)}",
                "Google rejected authorization: ${error.javaClass.simpleName}: ${error.message.orEmpty().take(180)}",
            )
        }
    }
    fun authorizeGoogleSheets() {
        val activity = context as? Activity
        if (activity == null || googleSheetsId.isBlank()) {
            googleSheetsResult = t("أدخل Spreadsheet ID أولاً", "Enter the Spreadsheet ID first")
            return
        }
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GoogleSheetsEventLogger.SHEETS_SCOPE)))
            .build()
        Identity.getAuthorizationClient(activity).authorize(request)
            .addOnSuccessListener { auth ->
                if (auth.hasResolution()) auth.pendingIntent?.let { pending ->
                    googleAuthLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } ?: run { googleSheetsResult = t("تعذر فتح موافقة Google", "Could not open Google consent") }
                else {
                    val token = auth.accessToken.orEmpty()
                    if (token.isBlank()) googleSheetsResult = t("لم يعط Google رمز وصول", "Google returned no access token")
                    else rt.updateGoogleSheetsSettings(googleSheetsId, token) { googleSheetsResult = it }
                }
            }
            .addOnFailureListener { googleSheetsResult = t("فشل تفويض Google. تحقق من إعداد OAuth وSHA-1.", "Google authorization failed. Check OAuth and SHA-1 setup") }
    }
    val exportSipJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            val json = org.json.JSONObject().apply {
                put("format", "voicx-sip-settings")
                put("version", 1)
                put("serverMode", cur.serverMode)
                put("directOutboundSipEnabled", cur.directOutboundSipEnabled)
                put("directOutboundSipUri", cur.directOutboundSipUri)
                put("localSipPort", cur.localSipPort)
                put("registrarLeaseSec", cur.registrarLeaseSec)
                put("registrarPassword", cur.registrarPassword)
                put("server", cur.server)
                put("port", cur.port)
                put("sipTransport", cur.sipTransport)
                put("srtp", cur.srtp)
                put("sipStack", cur.sipStack.id)
                put("username", cur.username)
                put("password", cur.password)
                put("domain", cur.domain)
                put("inboundTarget", cur.inboundTarget)
                put("humanHandoffTarget", cur.humanHandoffTarget)
                put("allowedPrefixes", cur.allowedPrefixes)
                put("busyPolicy", cur.busyPolicy.name)
                put("sipDebugLog", cur.sipDebugLog)
            }
            context.contentResolver.openOutputStream(uri)?.use { it.write(json.toString(2).toByteArray()) }
            firebaseResult = "تم تصدير إعدادات SIP إلى ملف JSON"
        }.onFailure { firebaseResult = "فشل تصدير إعدادات SIP: ${it.message.orEmpty()}" }
    }
    val importSipJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: error("تعذر قراءة الملف")
            val json = org.json.JSONObject(text)
            require(json.optString("format") == "voicx-sip-settings") { "ملف SIP غير صالح" }
            val imported = cur.copy(
                serverMode = json.optBoolean("serverMode", cur.serverMode),
                directOutboundSipEnabled = json.optBoolean("directOutboundSipEnabled", cur.directOutboundSipEnabled),
                directOutboundSipUri = json.optString("directOutboundSipUri", cur.directOutboundSipUri),
                localSipPort = json.optInt("localSipPort", cur.localSipPort),
                registrarLeaseSec = json.optInt("registrarLeaseSec", cur.registrarLeaseSec),
                registrarPassword = json.optString("registrarPassword", cur.registrarPassword),
                server = json.optString("server", cur.server),
                port = json.optInt("port", cur.port),
                sipTransport = json.optString("sipTransport", cur.sipTransport),
                srtp = json.optString("srtp", cur.srtp),
                sipStack = SipStack.of(json.optString("sipStack", cur.sipStack.id)) ?: cur.sipStack,
                username = json.optString("username", cur.username),
                password = json.optString("password", cur.password),
                domain = json.optString("domain", cur.domain),
                inboundTarget = json.optString("inboundTarget", cur.inboundTarget),
                humanHandoffTarget = json.optString("humanHandoffTarget", cur.humanHandoffTarget),
                allowedPrefixes = json.optString("allowedPrefixes", cur.allowedPrefixes),
                busyPolicy = runCatching { BusyPolicy.valueOf(json.optString("busyPolicy", cur.busyPolicy.name)) }.getOrDefault(cur.busyPolicy),
                sipDebugLog = json.optBoolean("sipDebugLog", cur.sipDebugLog),
            )
            rt.applySettings(imported)
            firebaseResult = "تم استيراد إعدادات SIP وتطبيقها"
        }.onFailure { firebaseResult = "فشل استيراد إعدادات SIP: ${it.message.orEmpty()}" }
    }
    val exportLocalDatabase = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.sqlite3")) { uri ->
        if (uri != null) rt.exportLocalDatabase(uri) { firebaseResult = it }
    }
    val importLocalDatabase = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) rt.importLocalDatabase(uri) { firebaseResult = it }
    }
    val builtin = stack == SipStack.BUILTIN
    val importFirebaseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = org.json.JSONObject(text)
            val project = json.optJSONObject("project_info")
            firebaseProjectId = project?.optString("project_id").orEmpty().ifBlank { json.optString("project_id") }
            val client = json.optJSONArray("client")?.optJSONObject(0)
            val app = client?.optJSONObject("client_info")
            firebaseApplicationId = app?.optString("mobilesdk_app_id").orEmpty().ifBlank { json.optString("application_id") }
            firebaseApiKey = client?.optJSONArray("api_key")?.optJSONObject(0)?.optString("current_key").orEmpty().ifBlank { json.optString("api_key") }
            firebaseResult = "تم استيراد إعدادات Firebase. اضغط اختبار الاتصال."
        }.onFailure { firebaseResult = "فشل استيراد google-services.json دون كشف محتواه." }
    }

    GroupSection(group, SettingsGroup.INTEGRATIONS, t("قاعدة البيانات المحلية", "Local database")) {
        Text(t("يستخدم التطبيق SQLite داخل الهاتف. لا يحتاج Firebase أو إنترنت، ويقرأ التطبيق والبوت البيانات نفسها من هذا الجهاز.", "The app uses SQLite on this phone. It does not need Firebase or internet; the app and bot share the same local data."), style = MaterialTheme.typography.bodySmall)
        Button(onClick = { rt.testLocalDatabase { firebaseResult = it } }) { Text(t("اختبار قاعدة البيانات", "Test local database")) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exportLocalDatabase.launch("voicx_local.db") }) {
                Text(t("تصدير SQLite", "Export SQLite"))
            }
            OutlinedButton(onClick = { importLocalDatabase.launch(arrayOf("application/vnd.sqlite3", "application/octet-stream", "*/*")) }) {
                Text(t("استيراد SQLite", "Import SQLite"))
            }
        }
        Text(t("قبل الاستيراد تُنشأ نسخة احتياطية تلقائياً. ملف SQLite لا يتضمن أسرار Telegram أو Gemini أو SMS. أوقف العمليات الحساسة أثناء الاستيراد.", "Import creates a local backup first. The SQLite file excludes Telegram, Gemini, and SMS secrets. Avoid sensitive operations during import."), style = MaterialTheme.typography.bodySmall)
        Text(rt.localDatabaseStatus(), style = MaterialTheme.typography.bodySmall)
        if (firebaseResult.isNotBlank()) Text(firebaseResult, style = MaterialTheme.typography.bodySmall)
        Text(if (cur.smsApiKey.isBlank()) t("لا يوجد مفتاح SMS محفوظ", "No SMS key saved") else t("مفتاح SMS محفوظ ومخفي", "Saved SMS key is hidden"), style = MaterialTheme.typography.bodySmall)
        Text(t("الإرسال يستخدم مزود Adasms الخارجي ويتطلب اتصالاً بالإنترنت؛ لا يُرسل الاختبار أي رسالة لأن المزود لا يوفر فحصاً آمناً بلا إرسال.", "Sending uses the external Adasms provider and requires internet. No test message is sent because the provider has no safe non-sending connection check."), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = smsApiKey,
            onValueChange = { smsApiKey = it; smsSettingsResult = "" },
            label = { Text("SMS API key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            enabled = !smsSettingsBusy,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    smsSettingsBusy = true
                    rt.updateSmsApiKey(smsApiKey) { result ->
                        smsSettingsScope.launch {
                            smsSettingsBusy = false
                            smsSettingsResult = result
                            if (result.startsWith("تم")) smsApiKey = ""
                        }
                    }
                },
                enabled = !smsSettingsBusy && smsApiKey.isNotBlank(),
            ) { Text(if (smsSettingsBusy) t("جارٍ الحفظ…", "Saving…") else t("حفظ المفتاح", "Save key")) }
            OutlinedButton(
                onClick = {
                    smsSettingsBusy = true
                    rt.updateSmsApiKey("") { result ->
                        smsSettingsScope.launch {
                            smsSettingsBusy = false
                            smsApiKey = ""
                            smsSettingsResult = result
                        }
                    }
                },
                enabled = !smsSettingsBusy && cur.smsApiKey.isNotBlank(),
            ) { Text(t("مسح المفتاح المحفوظ", "Clear saved key")) }
        }
        if (smsSettingsResult.isNotBlank()) Text(smsSettingsResult, style = MaterialTheme.typography.bodySmall)
    }

    GroupSection(group, SettingsGroup.INTEGRATIONS, t("تسجيل أوامر Google Sheets", "Google Sheets command logging")) {
        Text(t("يسجل أمر /status فقط في ورقة CommandEvents.", "Only /status is logged to the CommandEvents sheet."), style = MaterialTheme.typography.bodySmall)
        Field("Spreadsheet ID", googleSheetsId) { googleSheetsId = it.trim() }
        Text(if (cur.googleSheetsAccessToken.isBlank()) t("غير متصل", "Not connected") else t("متصل ومفعل", "Connected and enabled"), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { authorizeGoogleSheets() }, enabled = googleSheetsId.isNotBlank()) { Text(t("ربط Google Sheets", "Connect Google Sheets")) }
            OutlinedButton(onClick = { googleSheetsId = ""; rt.updateGoogleSheetsSettings("", "") { googleSheetsResult = it } }) { Text(t("فصل الربط", "Disconnect")) }
        }
        if (googleSheetsResult.isNotBlank()) Text(googleSheetsResult, style = MaterialTheme.typography.bodySmall)
    }

    GroupSection(group, SettingsGroup.INTEGRATIONS, t("تواصل العملاء", "Customer outreach")) {
        Text(t(
            "إعداد Gmail عبر Manus وWhatsApp. حقول المفاتيح سرية ولا تُعرض بعد حفظها. اختبارات الاتصال لا ترسل رسائل للعملاء.",
            "Configure Gmail through Manus and WhatsApp. Secret fields stay hidden after saving. Connection tests do not send customer messages."
        ), style = MaterialTheme.typography.bodySmall)
        Text(if (cur.manusApiKey.isBlank()) t("لا يوجد Manus API key محفوظ", "No Manus API key saved") else t("Manus API key محفوظ ومخفي", "Saved Manus API key is hidden"), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = outreachManusApiKey, onValueChange = { outreachManusApiKey = it },
            label = { Text("Manus API key") }, visualTransformation = PasswordVisualTransformation(),
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Field(t("معرّف موصل Gmail", "Gmail connector ID"), outreachConnectorId) { outreachConnectorId = it }
        Field(t("معرّف رقم WhatsApp", "WhatsApp Phone Number ID"), outreachPhoneNumberId) { outreachPhoneNumberId = it }
        Text(if (cur.whatsappAccessToken.isBlank()) t("لا يوجد WhatsApp access token محفوظ", "No WhatsApp access token saved") else t("WhatsApp access token محفوظ ومخفي", "Saved WhatsApp access token is hidden"), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = outreachWhatsAppAccessToken, onValueChange = { outreachWhatsAppAccessToken = it },
            label = { Text(t("WhatsApp access token", "WhatsApp access token")) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Field(t("إصدار Graph API", "Graph API version"), outreachGraphVersion) { outreachGraphVersion = it }
        Field(t("لغة قوالب WhatsApp", "WhatsApp template language"), outreachLanguage) { outreachLanguage = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !outreachBusy,
                onClick = {
                    outreachBusy = true
                    outreachStatus = ""
                    rt.updateCustomerOutreachSettings(
                        manusApiKey = outreachManusApiKey.ifBlank { cur.manusApiKey },
                        connectorId = outreachConnectorId,
                        whatsappPhoneNumberId = outreachPhoneNumberId,
                        whatsappAccessToken = outreachWhatsAppAccessToken.ifBlank { cur.whatsappAccessToken },
                        graphVersion = outreachGraphVersion,
                        language = outreachLanguage,
                    ) { result ->
                        outreachScope.launch {
                            withContext(Dispatchers.Main) {
                                val saved = result.startsWith("تم حفظ")
                                if (saved) {
                                    outreachManusApiKey = ""
                                    outreachWhatsAppAccessToken = ""
                                }
                                outreachStatus = if (saved) t("تم حفظ إعدادات التواصل. المفاتيح السرية مشفرة.", "Customer-outreach settings saved. Secret values are encrypted.") else result
                                outreachBusy = false
                            }
                        }
                    }
                },
            ) { Text(t("حفظ إعدادات التواصل", "Save outreach settings")) }
            OutlinedButton(
                enabled = !outreachBusy && (outreachManusApiKey.isNotBlank() || cur.manusApiKey.isNotBlank()),
                onClick = {
                    outreachBusy = true
                    outreachStatus = ""
                    rt.testManusApiKey(
                        apiKey = outreachManusApiKey.ifBlank { cur.manusApiKey },
                    ) { result ->
                        outreachScope.launch {
                            withContext(Dispatchers.Main) {
                                val succeeded = result.contains("success", ignoreCase = true) || result.contains("نجاح") || result.contains("connected", ignoreCase = true)
                                outreachStatus = if (succeeded) t("تم التحقق من مفتاح Manus فقط؛ لم يُختبر موصل Gmail ولم تُرسل رسالة.", "Manus API key verified only; the Gmail connector was not tested and no email was sent.")
                                    else t("تعذر التحقق من مفتاح Manus. لم يُختبر موصل Gmail ولم تُرسل رسالة.", "Could not verify the Manus API key. The Gmail connector was not tested and no email was sent.")
                                outreachBusy = false
                            }
                        }
                    }
                },
            ) { Text(t("اختبار مفتاح Manus", "Test Manus API key")) }
            OutlinedButton(
                enabled = !outreachBusy && outreachPhoneNumberId.isNotBlank() && (outreachWhatsAppAccessToken.isNotBlank() || cur.whatsappAccessToken.isNotBlank()),
                onClick = {
                    outreachBusy = true
                    outreachStatus = ""
                    rt.testWhatsAppConnection(
                        phoneNumberId = outreachPhoneNumberId,
                        accessToken = outreachWhatsAppAccessToken.ifBlank { cur.whatsappAccessToken },
                        graphVersion = outreachGraphVersion,
                    ) { result ->
                        outreachScope.launch {
                            withContext(Dispatchers.Main) {
                                val succeeded = result.contains("success", ignoreCase = true) || result.contains("نجاح") || result.contains("connected", ignoreCase = true)
                                outreachStatus = if (succeeded) t("اتصال WhatsApp ناجح. لم تُرسل أي رسالة.", "WhatsApp connection succeeded. No message was sent.")
                                    else t("تعذر تأكيد اتصال WhatsApp. تحقق من الإعدادات والإنترنت؛ لم تُرسل أي رسالة.", "Could not confirm the WhatsApp connection. Check settings and internet; no message was sent.")
                                outreachBusy = false
                            }
                        }
                    }
                },
            ) { Text(t("اختبار WhatsApp", "Test WhatsApp")) }
        }
        if (outreachStatus.isNotBlank()) Text(outreachStatus, style = MaterialTheme.typography.bodySmall)
        Text(t("قوالب التواصل العشرة", "Ten outreach templates"), style = MaterialTheme.typography.titleSmall)
        Text(t("رسائل WhatsApp لا تُرسل إلا باسم قالب معتمد في Meta؛ يجب أن يقبل نص القالب متغيرين نصيين بالترتيب: الاسم ثم الشركة. القالب الفارغ يتخطى قناة WhatsApp.", "WhatsApp sends only approved Meta templates; the template body must accept exactly two text variables in this order: customer name, then company. A blank template skips WhatsApp for that stage."), style = MaterialTheme.typography.bodySmall)
        outreachTemplates.sortedBy { it.stage }.forEach { template ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("المرحلة ${template.stage}", "Stage ${template.stage}"), style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(value = template.title, onValueChange = { value ->
                        outreachTemplates = outreachTemplates.map { if (it.stage == template.stage) it.copy(title = value) else it }
                    }, label = { Text(t("العنوان", "Title")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = template.emailSubject, onValueChange = { value ->
                        outreachTemplates = outreachTemplates.map { if (it.stage == template.stage) it.copy(emailSubject = value) else it }
                    }, label = { Text(t("موضوع البريد الإلكتروني", "Email subject")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = template.emailBody, onValueChange = { value ->
                        outreachTemplates = outreachTemplates.map { if (it.stage == template.stage) it.copy(emailBody = value) else it }
                    }, label = { Text(t("نص البريد الإلكتروني", "Email body")) }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = template.whatsappTemplateName, onValueChange = { value ->
                        outreachTemplates = outreachTemplates.map { if (it.stage == template.stage) it.copy(whatsappTemplateName = value) else it }
                    }, label = { Text(t("اسم قالب WhatsApp المعتمد", "Approved WhatsApp template name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = template.whatsappLanguage, onValueChange = { value ->
                        outreachTemplates = outreachTemplates.map { if (it.stage == template.stage) it.copy(whatsappLanguage = value) else it }
                    }, label = { Text(t("لغة قالب WhatsApp", "WhatsApp template language")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(
                        enabled = !outreachBusy,
                        onClick = {
                            outreachBusy = true
                            outreachStatus = ""
                            rt.saveCustomerOutreachTemplate(template) { result ->
                                outreachScope.launch {
                                    withContext(Dispatchers.Main) {
                                        outreachStatus = if (result.startsWith("تم حفظ")) t("تم حفظ قالب المرحلة ${template.stage}.", "Stage ${template.stage} template saved.") else result
                                        outreachBusy = false
                                    }
                                }
                            }
                        },
                    ) { Text(t("حفظ هذه المرحلة", "Save this stage")) }
                }
            }
        }
    }

    GroupSection(group, SettingsGroup.INTEGRATIONS, t("Voicx Control API", "Voicx Control API")) {
        Text(t("Необязательное подключение к частному центру управления. Требуется HTTPS через VPN или TLS-прокси. Настройки SIP не меняются.",
            "Optional connection to your private control bridge. HTTPS via VPN or TLS proxy is required. SIP settings are not changed."),
            style = MaterialTheme.typography.bodySmall)
        Field(t("عنوان الجسر HTTPS", "Bridge HTTPS URL"), bridgeUrl) { bridgeUrl = it }
        Field(t("معرّف هذا الهاتف", "This phone's device ID"), bridgeDeviceId) { bridgeDeviceId = it }
        OutlinedTextField(
            value = bridgeToken, onValueChange = { bridgeToken = it },
            label = { Text(t("رمز الجهاز (32 حرفاً على الأقل)", "Device token (at least 32 characters)")) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Text(t("يُخزّن الرمز مشفراً في Android Keystore. ترك عنوان الجسر فارغاً يعطّل إعداد الربط ويمسح بياناته المحفوظة.",
            "The token is encrypted with Android Keystore. Leaving the bridge URL empty disables the connection settings and clears the saved credentials."),
            style = MaterialTheme.typography.bodySmall)
        Button(onClick = { rt.updateControlBridgeSettings(bridgeUrl, bridgeDeviceId, bridgeToken) }) {
            Text(t("حفظ إعدادات Voicx", "Save Voicx settings"))
        }
    }

    GroupSection(group, SettingsGroup.AI, t("التحكم المباشر عبر Telegram", "Direct Telegram control")) {
        Text(t(
            "يرتبط هذا الهاتف مباشرة ببوت تيليجرام. أدخل رمز البوت ومعرّف حسابك الرقمي؛ لا يحتاج Termux أو خادماً وسيطاً. لا تشارك رمز البوت مع أحد.",
            "This phone connects directly to your Telegram bot. Enter the bot token and your numeric Telegram user ID. No Termux or relay server is used. Never share the bot token."
        ), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = telegramBotToken,
            onValueChange = { telegramBotToken = it },
            label = { Text(t("رمز البوت", "Bot token")) },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Field(t("معرّف حساب Telegram المسموح", "Allowed Telegram numeric user ID"), telegramAllowedUserId, KeyboardType.Number) {
            telegramAllowedUserId = it.filter { ch -> ch.isDigit() }
        }
        Text(t(
            "للعثور على المعرّف: افتح محادثة البوت المساعد الذي يعرض Telegram ID، ثم أدخل الرقم هنا. الأوامر لا تُقبل إلا من هذا الحساب وفي محادثة خاصة.",
            "Get your numeric ID from a trusted Telegram ID helper bot. Commands are accepted only from this account in a private chat."
        ), style = MaterialTheme.typography.bodySmall)
        Button(onClick = { rt.updateTelegramBotSettings(telegramBotToken, telegramAllowedUserId) }) {
            Text(t("حفظ اتصال Telegram", "Save Telegram connection"))
        }
        OutlinedTextField(value = geminiApiKey, onValueChange = { geminiApiKey = it }, label = { Text(t("مفتاح Gemini API", "Gemini API key")) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(t("ضغط الصوت عبر Opus Relay", "Compress audio through Opus relay"))
            Switch(checked = geminiUseOpusRelay, onCheckedChange = { geminiUseOpusRelay = it })
        }
        Text(t("اختياري: يرسل الهاتف صوت Opus منخفض المعدل إلى Control Bridge، الذي يفكّه ويرسله إلى Gemini. احفظ إعدادات الجسر أعلاه، واضبط GEMINI_API_KEY على الخادم؛ لا يلزم إدخال المفتاح في الهاتف عند التفعيل. ترك حقل المفتاح فارغاً يعطّل تحليل التسجيلات الصوتية بعد المكالمة فقط. عند الإيقاف يبقى الاتصال المباشر هو المستخدم.",
            "Optional: sends low-bitrate Opus from this phone to Control Bridge, which decodes it and forwards PCM to Gemini. Save the bridge settings above and set GEMINI_API_KEY on the server; the key need not be entered on the phone in relay mode. Leaving the phone's key field blank disables only post-call audio-file analysis. When off, direct Gemini connection remains in use."),
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            Text(t("سرعة الصوت تلقائية", "Automatic speech speed"))
            Switch(checked = geminiAutoSpeechRate, onCheckedChange = { geminiAutoSpeechRate = it })
        }
        if (geminiAutoSpeechRate) {
            Text(t("تبدأ عند 1.00×، وتتسارع تدريجيًا حتى 1.15× عند تراكم صوت الخرج، ثم تعود إلى الطبيعي لتقليل التأخير.",
                "Starts at 1.00×, smoothly rises to at most 1.15× when output audio piles up, then returns to normal to reduce delay."),
                style = MaterialTheme.typography.bodySmall)
        } else {
            Text(t("سرعة صوت Gemini يدويًا: ${String.format(java.util.Locale.US, "%.2f", geminiSpeechRate)}×", "Manual Gemini speech rate: ${String.format(java.util.Locale.US, "%.2f", geminiSpeechRate)}×"))
            Slider(value = geminiSpeechRate, onValueChange = { geminiSpeechRate = it },
                valueRange = 0.80f..1.25f, steps = 8)
            Text(t("التعديل محلي وقد يغيّر حدة الصوت قليلًا.", "Playback speed is adjusted locally and may slightly change voice pitch."),
                style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { rt.updateGeminiSettings(geminiApiKey, speechRate = geminiSpeechRate, autoSpeechRate = geminiAutoSpeechRate, useOpusRelay = geminiUseOpusRelay) }) {
            Text(t("حفظ إعداد Gemini وسرعة الصوت", "Save Gemini and speech rate"))
        }
        Section(t("نماذج تعليمات مكالمات المبيعات", "Sales call instruction templates")) {
            Text(t("تُحفظ النماذج في قاعدة SQLite، ويستخدمها Gemini مع ملاحظات العميل والرسائل وسجل مكالماته السابقة.", "Templates are stored in SQLite and combined with customer notes, messages, and previous call history."),
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = firstCallInstruction, onValueChange = { firstCallInstruction = it },
                label = { Text(t("الاتصال الأول", "First call")) }, minLines = 3, modifier = Modifier.fillMaxWidth())
            Button(onClick = { rt.saveCallInstructionTemplate("first", firstCallInstruction) }) { Text(t("حفظ تعليمات الاتصال الأول", "Save first-call instructions")) }
            OutlinedTextField(value = reminderCallInstruction, onValueChange = { reminderCallInstruction = it },
                label = { Text(t("متابعة بعد أسبوع", "One-week reminder")) }, minLines = 3, modifier = Modifier.fillMaxWidth())
            Button(onClick = { rt.saveCallInstructionTemplate("reminder", reminderCallInstruction) }) { Text(t("حفظ تعليمات التذكير", "Save reminder instructions")) }
            OutlinedTextField(value = busyCallInstruction, onValueChange = { busyCallInstruction = it },
                label = { Text(t("إعادة الاتصال بعد الانشغال", "Busy retry")) }, minLines = 3, modifier = Modifier.fillMaxWidth())
            Button(onClick = { rt.saveCallInstructionTemplate("busy_retry", busyCallInstruction) }) { Text(t("حفظ تعليمات إعادة الاتصال", "Save busy-retry instructions")) }
        }
        Toggle(t("الرد الآلي بواسطة Gemini", "Gemini auto-answer"), cur.aiAutoAnswer, { rt.setAiAutoAnswer(it) }, detail = { t("يجيب Gemini على المكالمات الواردة.", "Gemini answers incoming calls.") })
        OutlinedButton(
            enabled = !telegramTestRunning && telegramBotToken.isNotBlank(),
            onClick = {
                telegramTestRunning = true
                telegramTestResult = ""
                telegramScope.launch {
                    telegramTestResult = try {
                        val bot = withContext(Dispatchers.IO) { TelegramBotClient(telegramBotToken.trim()).testConnection() }
                        t("الاتصال ناجح: $bot", "Connection successful: $bot")
                    } catch (_: Exception) {
                        // Do not show exception text: network errors may contain the tokenized URL.
                        t("فشل الاتصال. تحقق من الرمز والإنترنت.", "Connection failed. Check the token and internet access.")
                    } finally {
                        telegramTestRunning = false
                    }
                }
            },
        ) {
            Text(if (telegramTestRunning) t("جارٍ الاختبار…", "Testing…") else t("اختبار اتصال Telegram", "Test Telegram connection"))
        }
        if (telegramTestResult.isNotEmpty()) Text(telegramTestResult, style = MaterialTheme.typography.bodySmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(t("أوامر البوت", "Bot commands"), style = MaterialTheme.typography.titleSmall)
                val commands = "/start — بدء / Start\n/menu — فتح لوحة التحكم / Open control panel\n/help — المساعدة / Help\n/status أو /health — حالة البوابة / Gateway status\n/automation_status — حالة محرك التشغيل التلقائي والموعد القادم / Automatic scheduler status and next run\n/sip — حالة SIP / SIP status\n/calls — حالة المكالمات / Call status\n/db — ملخص قاعدة البيانات / Database summary\n/customers [صفحة] — العملاء مع أزرار اتصال وSMS مجدولين / Customers with scheduled call and SMS buttons\n/find نص — بحث عن عميل / Find customer\n/add_customer رقم | اسم | وظيفة | شركة | تعليمات — إضافة عميل / Add customer\n/schedule أو /schedule_add customerId | رقم | Unix ms/seconds | ملاحظة | تكرار اختياري | انتهاء Unix اختياري — جدولة اتصال / Schedule call with optional recurrence and end time\n/schedule_edit ID | Unix ms/seconds | ملاحظة — تعديل اتصال / Edit call\n/sms_schedule customerId | رقم | Unix ms/seconds | رسالة | ملاحظة — جدولة SMS / Schedule SMS\n/sms_schedule_edit ID | Unix ms/seconds | رسالة | ملاحظة — تعديل SMS / Edit SMS\nالتكرار من أزرار العميل: مرة واحدة، يومي، أسبوعي، شهري؛ المكالمات المتكررة تستخدم سجل الحوار السابق دون إعادة الأسئلة / Recurrence buttons: once, daily, weekly, monthly; recurring calls continue the prior dialogue\n/schedules أو /list_schedules — عرض اتصالات وSMS المجدولة / List call and SMS schedules\n/list_calls — عرض اتصالات مجدولة / List scheduled calls\n/cancel_schedule ID — إلغاء اتصال مجدول وسلسلته / Cancel call and series\n/cancel_sms ID — إلغاء SMS مجدول وسلسلته / Cancel SMS and series\n/simcall <رقم> — اتصال SIM وربطه بـ SIP / Call via SIM and bridge to SIP\n/call الرقم | الاسم | الوظيفة | الشركة — اتصال SIM مع Gemini / SIM call with Gemini\n/ai_status — فحص اتصال Gemini Live API / Test Gemini Live API\n/ai_errors — آخر تشخيصات Gemini / Recent Gemini diagnostics\n/auto_answer_on — تشغيل الرد الآلي بـ Gemini / Enable Gemini auto-answer\n/auto_answer_off — إيقاف الرد الآلي بـ Gemini / Disable auto-answer\n/ai_stop — إيقاف مكالمة Gemini / Stop Gemini call\n/simcall_cancel — إنهاء اتصال SIM / End SIM call\n/account — سجل المكالمات / Call history\n/simcall_delete <id> — حذف سجل / Delete a record\n/enable — تشغيل البوابة / Enable gateway\n/disable — إيقاف التحويل / Disable takeover"
                Text(commands, style = MaterialTheme.typography.bodySmall)
                Text(t("بيانات التواصل: /add_customer رقم | اسم | وظيفة | شركة | تعليمات | بريد شخصي | بريد مهني | WhatsApp نعم/لا | موافقة البريد نعم/لا | موافقة WhatsApp نعم/لا. ابدأ فقط بأمر /outreach_start رقم؛ /outreach_sequences للعرض و/outreach_stop رقم للإيقاف.", "Contact fields: /add_customer phone | name | role | company | instructions | personal email | work email | WhatsApp yes/no | email consent yes/no | WhatsApp consent yes/no. Sending starts only with /outreach_start phone; use /outreach_sequences to view and /outreach_stop phone to stop."), style = MaterialTheme.typography.bodySmall)
                Text(t("من لوحة المواعيد في Telegram يمكنك عرض المهام التي توقفت لأن نتيجة الاتصال أو SMS غير مؤكدة. العرض لا يعيد التنفيذ ولا يرسل شيئاً.", "From the Telegram schedules panel, you can view tasks quarantined because the call or SMS outcome is unknown. Viewing does not retry or send anything."), style = MaterialTheme.typography.bodySmall)
                Text(t("إيقاف التحويل لا يقطع مكالمة جارية.", "Disabling takeover does not interrupt an active call."), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val commandList = commands.lines().map { it.substringBefore(" —") }.joinToString("\n")
                    clipboard.setPrimaryClip(ClipData.newPlainText("Telegram bot commands", commandList))
                }) { Text(t("نسخ الأوامر", "Copy commands")) }
            }
        }
    }

    GroupSection(group, SettingsGroup.SIP, t("Настройки", "Settings")) {
        // Core mode: this phone is its own SIP server, or it registers to an external PBX.
        Toggle(
            t("Прямой исходящий SIP trunk (INVITE без REGISTER)", "Direct outbound SIP trunk (INVITE without REGISTER)"),
            directOutboundSipEnabled,
            { directOutboundSipEnabled = it },
        ) {
            t("Voicx отправляет отдельный SIP INVITE на полный URI trunk. Это не SIP registrar и не требует REGISTER. Встроенный стек поддерживает только UDP/RTP и G.711; этот путь не реализует TLS/SRTP/обход NAT.",
                "Voicx sends a per-call SIP INVITE to the full trunk URI. This is not a SIP registrar and does not use REGISTER. The built-in stack supports UDP/RTP and G.711 only; this path does not implement TLS/SRTP/NAT traversal.")
        }
        if (directOutboundSipEnabled) {
            Field(t("Полный SIP URI trunk", "Full SIP trunk URI"), directOutboundSipUri) { directOutboundSipUri = it }
            Text(t("Введите полный URI назначения, выданный Cloudonix (только пример формы: sip:<user>@<host>:5060). Не считайте Configuration ID именем пользователя или DNID. Host не используется как registrar.",
                "Enter the complete destination URI provided by Cloudonix (shape only: sip:<user>@<host>:5060). Do not assume Configuration ID is the SIP user or DNID. The host is not used as a registrar."), style = MaterialTheme.typography.bodySmall)
            val directUriValid = runCatching {
                io.github.sparkcyf.voicesipagent.sip.DirectSipTarget.parse(directOutboundSipUri)
            }.isSuccess
            if (!directUriValid) Text(
                t("Прямой URI пуст или неверен. Старый адрес PBX не копируется автоматически; вставьте полный URI, подтверждённый Cloudonix, затем нажмите «Сохранить и применить».",
                    "The direct URI is empty or invalid. The legacy PBX host is not copied automatically; enter the full Cloudonix-confirmed URI and select Save & apply."),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Toggle(t("Режим «устройство в себе» (встроенный SIP-сервер)", "Device-in-itself mode (built-in SIP server)"), serverMode, { serverMode = it }, info = "server_mode") {
            if (directOutboundSipEnabled) t("Режим Direct trunk имеет приоритет над сохранённым выбором registrar; REGISTER в Cloudonix не отправляется.",
                "Direct trunk mode takes precedence over the saved registrar choice; it will not send REGISTER to Cloudonix.")
            else if (serverMode) t("Этот телефон сам — SIP-сервер; софтфон (baresip) регистрируется прямо на него. Внешний сервер не нужен, поля PBX ниже необязательны.",
                "This phone hosts the SIP registrar; your softphone (e.g. baresip) registers straight to it. No external PBX is needed, so the PBX fields below are optional.")
            else t("Выкл: шлюз регистрируется на внешнюю SIP-АТС. Заполни PBX host, user и password ниже.",
                "Off: this gateway registers to an external PBX / SIP server. Fill in PBX host, user and password below.")
        }
        Field(t("Порт регистратора", "Local SIP port (registrar listens here)"), localPort, KeyboardType.Number, info = "local_port") { localPort = it }
        if (serverMode) Text(t("Укажи в софтфоне  <IP этого телефона>:$localPort  по UDP.", "Point your softphone at  <this phone's IP>:$localPort  over UDP."),
            style = MaterialTheme.typography.bodySmall)
        Field(t("Аренда регистрации (сек)", "Registration lease (sec)"), lease, KeyboardType.Number, info = "lease") { lease = it }
        if (serverMode) {
            OutlinedTextField(
                value = regPassword, onValueChange = { regPassword = it },
                label = { Text(t("Пароль для софтфона (защита регистратора)", "Softphone password (registrar auth)")) },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Text(t("Пусто = без пароля, регистрироваться может кто угодно. Задай пароль перед выходом в интернет и введи тот же пароль в софтфоне.",
                "Empty = no password, anyone may register. Set one before exposing the gateway to the internet, and enter the same password in your softphone."),
                style = MaterialTheme.typography.bodySmall)
        }
        Choice(t("SIP-стек", "SIP stack"), SipStack.entries, stack, { it.id }, info = "sip_stack") {
            stack = it
            // The built-in stack is UDP only.
            if (it == SipStack.BUILTIN) transport = SipTransport.UDP
        }
        if (stack == SipStack.PJSUA2) {
            Text(
                t("PJSUA2 не включён в этот APK, поэтому SIP с таким выбором не запустится. Для Direct trunk через UDP/RTP/G.711 выберите Built-in вручную или установите APK с PJSUA2. Автоматического переключения нет.",
                    "PJSUA2 is not bundled in this APK, so SIP will not start with this selection. Choose Built-in explicitly for the supported UDP/RTP/G.711 direct trunk, or install a build that includes PJSUA2. No automatic fallback occurs."),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            if (directOutboundSipEnabled) OutlinedButton(onClick = {
                stack = SipStack.BUILTIN
                transport = SipTransport.UDP
            }) {
                Text(t("Выбрать Built-in для этого trunk", "Select Built-in for this trunk"))
            }
        }
        Choice(t("Транспорт", "Transport"), SipTransport.entries, transport, { it.id }, enabled = { !builtin || it == SipTransport.UDP }, info = "transport") {
            // Follow the default port when it was still the previous transport's default.
            if (port == transport.defaultPort.toString()) port = it.defaultPort.toString()
            transport = it
        }
        Choice(t("SRTP (только TLS)", "SRTP (TLS only)"), SrtpPolicy.entries, srtp, { it.id }, enabled = { !builtin && transport == SipTransport.TLS }, info = "srtp") {
            srtp = it
        }
        LabelWithInfo(if (serverMode) t("Внешняя АТС (необязательно в режиме «устройство в себе»)", "External PBX (optional in device-in-itself mode)") else t("Внешняя АТС", "External PBX"),
            "pbx", style = MaterialTheme.typography.bodySmall)
        Field(t("Адрес АТС (PBX host)", "PBX host"), server) { server = it }
        Field(t("Порт АТС", "PBX port"), port, KeyboardType.Number) { port = it }
        Field(t("SIP-домен (пусто = адрес АТС)", "SIP domain (empty = PBX host)"), domain) { domain = it }
        Field(t("Логин / extension", "Extension / user"), user) { user = it }
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text(t("Пароль", "Password")) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Field(t("Куда переводить входящие (пусто = логин)", "Cellular inbound -> SIP target (blank = username)"), target, info = "inbound_target") { target = it }
        Field(t("Добавочный номер сотрудника (внешняя АТС)", "Employee extension (external PBX)"), humanHandoffTarget) { humanHandoffTarget = it }
        Text(if (serverMode) t("Встроенный SIP-сервер переводит звонок на единственный зарегистрированный софтфон. Для отдельных добавочных номеров сотрудников переключите режим на внешнюю АТС.",
            "Built-in SIP server mode transfers to the single registered softphone. Use external PBX mode to reach distinct employee extensions.")
        else t("Укажите добавочный номер или SIP URI сотрудника. Клиент остаётся с Gemini, пока сотрудник не ответит; если он не ответит, разговор вернётся к ИИ.",
            "Enter the employee extension or SIP URI. The caller stays with Gemini until the employee answers; if unanswered, the AI call is restored."), style = MaterialTheme.typography.bodySmall)
        Field(t("Префиксы для исходящих (через запятую, пусто = любой)", "Allowed dial-out prefixes (comma separated, empty = any)"), prefixes, info = "prefixes") { prefixes = it }
        Choice(t("Второй звонок при занятости", "Second call while busy"), BusyPolicy.entries, busy,
            { when (it) { BusyPolicy.REJECT -> t("Отклонять", "Reject"); BusyPolicy.IGNORE -> t("Отдать звонилке", "Leave to phone") } }, info = "busy") {
            busy = it
        }
        Button(onClick = {
            rt.applySettings(
                cur.copy(
                    serverMode = serverMode,
                    localSipPort = localPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: cur.localSipPort,
                    registrarLeaseSec = lease.toIntOrNull()?.takeIf { it in 30..86400 } ?: cur.registrarLeaseSec,
                    registrarPassword = regPassword,
                    server = server, port = port.toIntOrNull() ?: transport.defaultPort, username = user, password = password,
                    inboundTarget = target, humanHandoffTarget = humanHandoffTarget, allowedPrefixes = prefixes, domain = domain,
                    sipStack = stack, sipTransport = transport.id, srtp = srtp.id, busyPolicy = busy,
                    directOutboundSipEnabled = directOutboundSipEnabled,
                    directOutboundSipUri = directOutboundSipUri,
                ),
            )
        }) { Text(t("Сохранить и применить", "Save & apply")) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exportSipJson.launch("voicx-sip-settings.json") }) {
                Text(t("تصدير SIP JSON", "Export SIP JSON"))
            }
            OutlinedButton(onClick = { importSipJson.launch(arrayOf("application/json", "text/*")) }) {
                Text(t("استيراد SIP JSON", "Import SIP JSON"))
            }
        }
        Text(t("الملف يتضمن إعدادات SIP وكلمات مرور SIP. احفظه في مكان آمن ولا تشاركه.", "The file includes SIP settings and SIP passwords. Keep it secure and do not share it."), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(
    label: String,
    options: List<T>,
    selected: T,
    name: (T) -> String,
    enabled: (T) -> Boolean = { true },
    info: String? = null,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LabelWithInfo(label, info, style = MaterialTheme.typography.bodySmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            options.forEachIndexed { i, opt ->
                SegmentedButton(
                    modifier = Modifier.fillMaxHeight(),
                    selected = opt == selected,
                    onClick = { onSelect(opt) },
                    enabled = enabled(opt),
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(name(opt)) }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, info: String? = null, detail: () -> String = { "" }) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            LabelWithInfo(label, info)
            Text(detail(), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, info: String? = null, onChange: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = type), modifier = Modifier.weight(1f),
        )
        if (info != null) InfoButton(info)
    }
}

/** Renders [Section] only while the Settings sub-page [current] is the [target] one. */
@Composable
private fun GroupSection(current: SettingsGroup, target: SettingsGroup, title: String, info: String? = null, content: @Composable () -> Unit) {
    if (current == target) Section(title, info, content)
}

@Composable
private fun Section(title: String, info: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LabelWithInfo(title, info, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Check(label: String, ok: Boolean, detail: String = "") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "●" else "○", color = if (ok) Color(0xFF2E7D32) else Color(0xFFC62828))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}
