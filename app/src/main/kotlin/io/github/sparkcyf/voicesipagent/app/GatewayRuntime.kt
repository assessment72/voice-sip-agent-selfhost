package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Bundle
import android.os.Build
import android.os.BatteryManager
import android.telecom.TelecomManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.app.role.RoleManager
import android.Manifest
import android.net.Uri
import io.github.sparkcyf.voicesipagent.gateway.BridgeSession
import io.github.sparkcyf.voicesipagent.gateway.CallBridge
import io.github.sparkcyf.voicesipagent.gateway.EchoEndpoint
import io.github.sparkcyf.voicesipagent.gateway.VoicemailEndpoint
import io.github.sparkcyf.voicesipagent.gateway.VoicemailMessage
import io.github.sparkcyf.voicesipagent.gateway.GatewayConfig
import io.github.sparkcyf.voicesipagent.privileged.HealthKeys
import io.github.sparkcyf.voicesipagent.privileged.AudioMethod
import io.github.sparkcyf.voicesipagent.privileged.CallAccess
import io.github.sparkcyf.voicesipagent.privileged.DialerRoleResult
import io.github.sparkcyf.voicesipagent.privileged.CallAccessRequirements
import io.github.sparkcyf.voicesipagent.privileged.ShizukuConnector
import io.github.sparkcyf.voicesipagent.sip.SipAccount
import io.github.sparkcyf.voicesipagent.sip.SipConfig
import io.github.sparkcyf.voicesipagent.sip.SipLog
import io.github.sparkcyf.voicesipagent.sip.DirectSipTarget
import io.github.sparkcyf.voicesipagent.sip.SipUserAgent
import io.github.sparkcyf.voicesipagent.telephony.CellularEndpoint
import io.github.sparkcyf.voicesipagent.telephony.CallSnapshot
import io.github.sparkcyf.voicesipagent.telephony.GatewayInCallService
import io.github.sparkcyf.voicesipagent.voice.CallEndpoint
import io.github.sparkcyf.voicesipagent.voice.EndpointStatus
import io.github.sparkcyf.voicesipagent.voice.HangupCause
import io.github.sparkcyf.voicesipagent.voice.LegState
import io.github.sparkcyf.voicesipagent.voice.PcmFormat
import io.github.sparkcyf.voicesipagent.voice.Party
import io.github.sparkcyf.voicesipagent.voice.redactNumber
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.TimeUnit
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor

data class HealthState(
    val shizuku: ShizukuConnector.State = ShizukuConnector.State.SHIZUKU_NOT_RUNNING,
    val shizukuDetail: String = "",
    /** Null until the privileged service has reported. */
    val privileged: Map<String, Boolean>? = null,
    val privilegedDetail: String = "",
    val sip: EndpointStatus = EndpointStatus(false, "not configured"),
    val takeover: Boolean = true,
    /** Takeover was switched off during a call; it takes effect when that call ends. */
    val takeoverOffPending: Boolean = false,
    val takeoverOnPending: Boolean = false,
    val inCallServiceBound: Boolean = false,
    val loopbackTest: Boolean = false,
    val session: String? = null,
    val lastSetupLog: String = "",
    val holdsDialer: Boolean = false,
    val dialerRoleAvailable: Boolean = false,
    val effectiveCallAccess: Int = CallAccess.AUTO,
    val callAccessReady: Boolean = false,
    val audioReady: Boolean = false,
    val cellularReady: Boolean = false,
    val readinessDetail: String = "Checking gateway setup",
    val calls: CallSnapshot = CallSnapshot(),
    val settingsPending: Boolean = false,
    val dialerChangePending: Boolean = false,
    val dialerChangeRunning: Boolean = false,
    val dialerChangeFailed: Boolean = false,
    val dialerChangeAcquire: Boolean = false,
) {
    val privilegedReady: Boolean
        get() = callAccessReady && audioReady && shizuku == ShizukuConnector.State.CONNECTED

    /**
     * The gateway host is intentionally persistent even when call takeover is disabled.
     * Keeping the foreground service alive allows health monitoring and recovery without
     * changing SIP/call behavior; actual SIP and call bridging remain gated by [takeover].
     *
     * Android may still stop a process (force-stop, OEM policy, resource pressure), so this
     * is a best-effort persistence policy rather than an OS-level guarantee.
     */
    val needsForegroundService: Boolean
        get() = true
}

/**
 * Owns every long-lived component and wires them together:
 * Shizuku -> privileged setup -> cellular endpoint readiness; settings -> SIP UA; both -> CallBridge.
 * The bridge's B side is the SIP UA normally, or [EchoEndpoint] in loopback-test mode.
 * Switching takeover off withdraws companion access and SIP, then restores the previous dialer
 * unless the user chose to retain the role. Role-qualified recovery components stay enabled.
 */
class GatewayRuntime private constructor(context: Context) {
    private val app = context.applicationContext
    private val worker = newWorker()
    private val outreachWorker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "VoicxCustomerOutreach").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val smsInboundWorker = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "VoicxSmsInbound").apply { isDaemon = true } }
    val settingsStore = SettingsStore(app)
    private val salesAdminStore = SalesAdminStore(app)
    private val _settings = MutableStateFlow(settingsStore.load())
    val settingsFlow: StateFlow<GatewaySettings> = _settings
    val settings: GatewaySettings get() = _settings.value
    private val firebaseStore = VoicxFirebaseStore(app)
    private val customers = VoicxCustomerRepository(firebaseStore)
    private val customerOutreach = CustomerOutreachCoordinator(app, customers, { settings }) { AppLog.i(it) }
    init { customerOutreach.onNeedsReview = { message -> onAdminAlert?.invoke(message) } }
    private val smsWriter = GeminiSmsWriter { settings.geminiApiKey }
    private val googleSheetsEvents = GoogleSheetsEventLogger()

    // Service entry points can run before the worker initializes. Use the actual saved switch and
    // role immediately so opening the app or receiving BOOT_COMPLETED cannot flash an idle notification.
    private val _health = MutableStateFlow(run {
        val holds = holdsDialer()
        HealthState(takeover = settings.takeover, holdsDialer = holds,
            effectiveCallAccess = CallAccess.effective(settings.callAccess, Build.VERSION.SDK_INT, holds))
    })
    val health: StateFlow<HealthState> = _health
    private val _dialerMessage = MutableStateFlow("")
    val dialerMessage: StateFlow<String> = _dialerMessage

    val shizuku = ShizukuConnector(app) { AppLog.i(it) }
    // Built-in Kotlin SIP stack is G.711 (narrowband) only.
    private fun audioFormat() = PcmFormat.NARROWBAND

    val cellular = CellularEndpoint(app,
        PrivilegedAudioOpener(
            shizuku, { settings.audioMethod }, { settings.muteEarpiece }, ::audioFormat,
            initialAutoOverride = settings.autoAudioOverride.takeIf { it > 0 },
            saveAutoOverride = { value ->
                worker.execute { settingsStore.save(settings.copy(autoAudioOverride = value ?: -1).also { _settings.value = it }) }
            },
        ),
        logger = { AppLog.i(it) },
    )
    private val gemini = GeminiAiEndpoint(
        apiKey = { settings.geminiApiKey },
        model = { settings.geminiModel },
        relayConfig = {
            if (!settings.geminiUseOpusRelay) null else GeminiRelayConfig(
                settings.controlBridgeUrl, settings.controlBridgeDeviceId, settings.controlBridgeToken,
            )
        },
        useOpusRelay = { settings.geminiUseOpusRelay },
        speechRate = { settings.geminiSpeechRate },
        autoSpeechRate = { settings.geminiAutoSpeechRate },
        salesContext = { salesAdminStore.assistantContext() },
        callerLookup = { number ->
            val clean = runCatching { PhoneNumberNormalizer.normalizeYemen(number) }.getOrNull()
            val customer = clean?.let { runCatching { customers.findByPhone(it) }.getOrNull() }
            if (clean == null || customer == null) null else GeminiAiEndpoint.CallContext(
                name = customer.name, role = customer.role, company = customer.company,
                instructions = CustomerKnowledgePolicy.promptContext(customer),
                memories = (runCatching { customers.memoriesFor(clean) }.getOrDefault("") + "\n" +
                    runCatching { customers.salesContextForCall(clean) }.getOrDefault("")).take(10000),
                direction = ConversationDirection.INCOMING, knownCustomer = true,
            )
        },
        recordingFactory = { callId, startNanos ->
            runCatching { CallAudioRecorder(java.io.File(app.filesDir, "call_recordings"), callId, PcmFormat.NARROWBAND.sampleRate, startNanos) }
                .onFailure { AppLog.w("could not start private call audio recorder", it) }.getOrNull()
        },
        report = { report ->
            // Snapshot and detach this report from mutable current-call state before persistence.
            val (reportScheduleId, reportCampaignCustomerId) = synchronized(scheduledCallLock) {
                val ids = scheduledCallId to scheduledCampaignCustomerId
                scheduledCallId = null
                scheduledCampaignCustomerId = null
                ids
            }
            worker.execute {
                runCatching { customers.saveCallReport(report, reportScheduleId, reportCampaignCustomerId) }
                    .onFailure { AppLog.w("could not save Gemini call report", it) }
                val customerAudioPath = trustedRecordingPath(report.customerAudioPath, "customer.wav")
                val geminiAudioPath = trustedRecordingPath(report.geminiAudioPath, "gemini.wav")
                val audioPaths = listOf(customerAudioPath, geminiAudioPath).filter(String::isNotBlank)
                var audioAnalysis = if (audioPaths.size == 2 && settings.geminiApiKey.isNotBlank()) {
                    runCatching {
                        TransientRetry.run { GeminiCallReanalyzer().analyze(settings.geminiApiKey, report.conversationTranscript, audioPaths) }
                    }.onFailure { AppLog.w("automatic post-call audio analysis failed", it) }.getOrNull()
                } else null
                if (audioPaths.size == 2 && audioAnalysis == null && settings.geminiApiKey.isNotBlank()) {
                    audioAnalysis = runCatching {
                        "تعذر تحليل ملفي الصوت؛ أُجري التحليل النصي فقط، ولا يمكن تأكيد جودة الصوت من دون الملفين.\n" +
                            TransientRetry.run { GeminiCallReanalyzer().analyze(settings.geminiApiKey, report.conversationTranscript) }
                    }.onFailure { AppLog.w("post-call transcript analysis fallback failed", it) }.getOrNull()
                }
                if (report.customerAudioPath.isNotBlank() && report.geminiAudioPath.isNotBlank() && audioAnalysis.isNullOrBlank()) {
                    val quick = CallQualityAnalyzer.analyze(report.conversationTranscript)
                    audioAnalysis = buildString {
                        appendLine("لم يكتمل تحليل الصوت بواسطة Gemini؛ هذا فحص نصي/قياسي فقط ولا يحكم على جودة الموجة الصوتية.")
                        appendLine("مؤشرات مسجلة: صمت ${report.inputSilentFrames} من ${report.inputMeasuredFrames} إطار، فشل رفع ${report.inputSendFailures}، إطارات تسجيل متروكة ${report.audioDroppedFrames}.")
                        appendLine("المشكلات: ${quick.issues.joinToString("؛ ").ifBlank { "لم يكشف الفحص النصي مشكلات مؤكدة" }}")
                        append("التحسين التالي: ${quick.nextStep.label}")
                    }.take(8_000)
                }
                audioAnalysis?.takeIf(String::isNotBlank)?.let { completedAnalysis ->
                    runCatching { customers.saveCallAudioAnalysis(report.callId, completedAnalysis) }
                        .onFailure { AppLog.w("could not save automatic audio analysis", it) }
                }
                val customer = report.number?.let {
                    runCatching { customers.findByPhone(PhoneNumberNormalizer.normalizeYemen(it)) }.getOrNull()
                }
                val disposition = SalesCallDispositionPolicy.classify(report.inputText, report.cause)
                val reason = "نتيجة المكالمة: ${report.cause?.name.orEmpty()}؛ كلام العميل: ${report.inputText.take(500)}"
                runCatching {
                    when (disposition) {
                        SalesCallDisposition.QUOTE_REQUEST -> {
                            customers.createSalesAdminLead(customer, report)
                            report.number?.takeIf(String::isNotBlank)?.let {
                                customers.cancelPendingCallsForPhone(it, "customer requested quotation; routed to management")
                            }
                            reportCampaignCustomerId?.let { customers.setCampaignDecision(it, "interested", reason) }
                            onAiReport?.invoke(listOf("📩 طلب عرض سعر جديد حُوّل إلى الإدارة.\nالعميل: ${customer?.name.orEmpty()}\nالشركة: ${customer?.company.orEmpty()}\nالرقم: ${report.number.orEmpty()}\nطلب العميل: ${report.inputText.take(900)}\nتم إلغاء اتصالات المتابعة المعلقة لهذا الرقم."))
                        }
                        SalesCallDisposition.OPTED_OUT -> {
                            report.number?.takeIf(String::isNotBlank)?.let {
                                customers.suppressCustomerPhone(it, "customer requested no further contact")
                            }
                            reportCampaignCustomerId?.let { customers.setCampaignDecision(it, "opted_out", reason) }
                        }
                        SalesCallDisposition.NOT_INTERESTED -> {
                            report.number?.takeIf(String::isNotBlank)?.let {
                                customers.cancelPendingCallsForPhone(it, "customer said not interested")
                            }
                            reportCampaignCustomerId?.let { customers.setCampaignDecision(it, "paused", reason) }
                        }
                        SalesCallDisposition.BUSY_OR_UNAVAILABLE -> {
                            customer?.takeIf { !customers.isPhoneOptedOut(it.phone) }?.let {
                                customers.scheduleAutomaticFollowUp(it, System.currentTimeMillis() + 3L * 60 * 60 * 1000, "busy_retry", reason, report.callId)
                            }
                            reportCampaignCustomerId?.let { customers.setCampaignDecision(it, "follow_up", reason) }
                        }
                        SalesCallDisposition.REMINDER -> {
                            customer?.takeIf { !customers.isPhoneOptedOut(it.phone) }?.let {
                                customers.scheduleAutomaticFollowUp(it, System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000, "reminder", reason, report.callId)
                            }
                            reportCampaignCustomerId?.let {
                                customers.setCampaignDecision(it, "follow_up", reason)
                                customers.scheduleCampaignSmsAfterCall(it)
                            }
                        }
                        SalesCallDisposition.NO_FOLLOW_UP -> Unit
                    }
                    reportCampaignCustomerId?.let { customers.advanceCampaign(it) }
                }.onFailure { AppLog.w("could not process sales follow-up after call", it) }
                val analysisMessages = audioAnalysis?.chunked(3_500)?.mapIndexed { index, chunk ->
                    "تحليل صوت المكالمة بعد الإنهاء · callId=${report.callId} · ${index + 1}\n$chunk"
                }.orEmpty()
                onAiReport?.invoke(report.telegramMessages() + analysisMessages)
                reportScheduleId?.let { id ->
                    val status = if (report.cause == HangupCause.NORMAL && report.failureDetail.isBlank()) "completed" else "failed"
                    runCatching { customers.updateScheduleStatus(id, status, report.failureDetail.ifBlank { report.cause?.name.orEmpty() }) }
                        .onFailure { AppLog.w("could not complete scheduled call $id", it) }
                }
            }
        },
    )
    @Volatile var onAiReport: ((List<String>) -> Unit)? = null
    @Volatile var onAdminAlert: ((String) -> Unit)? = null
    @Volatile var onGatewayCallEvent: ((io.github.sparkcyf.voicesipagent.telephony.GatewayCallEvent) -> Unit)? = null
    /** Built-in SIP user agent. */
    @Volatile private var sip: CallEndpoint? = null
    @Volatile private var bridge: CallBridge? = null
    private var echo: EchoEndpoint? = null
    @Volatile
    private var telegramSimCall: TelegramSimCall? = null
    private val scheduledCallLock = Any()
    @Volatile
    private var scheduledCallId: String? = null
    @Volatile
    private var scheduledCampaignCustomerId: String? = null
    private var started = false
    private var pendingSettings: GatewaySettings? = null
    private var restartPending = false
    private var loopbackPending: Boolean? = null
    private var aiAutoAnswerPending: Boolean? = null
    private var voicemailPending: Boolean? = null
    private var voicemail: VoicemailEndpoint? = null
    private var setupPending = false
    private var foregroundRequested: Boolean? = null
    private var serviceToken: Any? = null
    private var foregroundRunning = false
    private val gatewayEnabled get() = foregroundRunning && _health.value.takeover
    private var pendingDialerChange: DialerChange? = null
    private var dialerRetry: ScheduledFuture<*>? = null
    private var healthCheck: ScheduledFuture<*>? = null
    private var scheduleCheck: ScheduledFuture<*>? = null
    private var customerOutreachCheck: ScheduledFuture<*>? = null
    @Volatile private var lastScheduleCheckAt: Long = 0L
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val dialerHandoffStore = DialerHandoffStore(app)
    private val dialerHandoff = DialerHandoff(app.packageName, dialerHandoffStore, object : DialerHandoff.Backend {
        private fun service() = shizuku.service ?: error("Shizuku not connected. Use system dialer selection.")
        override fun state() = DialerRoleResult.fromBundle(service().dialerState()).let {
            it.state ?: error(it.message.ifEmpty { "Could not read the default dialer." })
        }
        override fun acquire(expectedHolder: String) = DialerRoleResult.fromBundle(service().becomeDefaultDialer(expectedHolder))
        override fun restore(previousHolder: String) = DialerRoleResult.fromBundle(service().restoreDefaultDialer(previousHolder))
    })
    private val takeoverControl = TakeoverControl(object : TakeoverControl.Host {
        override val enabled get() = _health.value.takeover
        override val active get() = hasActiveWork()
        override val needsDialer get() = _health.value.effectiveCallAccess == CallAccess.DIALER
        override val holdsDialer get() = _health.value.holdsDialer
        override val keepDialer get() = settings.keepDefaultDialer
        override fun saveEnabled(on: Boolean) {
            if (settings.takeover != on) {
                settingsStore.save(settings.copy(takeover = on).also { _settings.value = it })
            }
        }
        override fun cancelDialerChange() = clearDialerChange()
        override fun prepareDialerChange(acquire: Boolean) = prepareDialerChangeRequest(acquire)
        override fun showPending(on: Boolean?) {
            _health.update { it.copy(takeoverOffPending = on == false, takeoverOnPending = on == true) }
        }
        override fun applyEnabled() = applyTakeover()
    })

    private val sipLog = object : SipLog {
        override fun info(msg: String) = AppLog.i("sip: $msg")
        override fun warn(msg: String, t: Throwable?) = AppLog.w("sip: $msg", t)
    }

    init {
        VoiceTuningSource.provider = { VoiceTuning(settings.voiceBargeInFrames, settings.voiceEchoGuardPercent) }
        gemini.onHandoffRequested = {
            val employeeEndpoint: CallEndpoint? = sip
            val destination = settings.humanHandoffTarget.trim().ifBlank {
                if (settings.serverMode) "employee" else ""
            }
            val activeBridge: CallBridge? = bridge
            if (destination.isBlank() || employeeEndpoint == null || !employeeEndpoint.status.ready) {
                false
            } else {
                activeBridge?.handoffTo(employeeEndpoint, destination) == true ||
                    gemini.handoffDirectTo(employeeEndpoint, destination)
            }
        }
        gemini.onHangupRequested = {
            val activeBridge: CallBridge? = bridge
            if (activeBridge?.hangupActive() != true) gemini.stop()
        }
    }
    fun start() = worker.execute {
        if (started) return@execute
        started = true
        cellular.onOwnedCallEvent = { event -> onGatewayCallEvent?.invoke(event) }
        cellular.onCallsChanged = { snapshot ->
            _health.update { it.copy(calls = snapshot, inCallServiceBound = CellularEndpoint.isInCallServiceBound) }
            worker.execute {
                syncForegroundService()
                if (!cellular.hasCalls && _health.value.session == null) applyDeferredChanges()
            }
        }
        AppLog.i("runtime starting (takeover=${settings.takeover}, serverMode=${settings.serverMode}, geminiOpusRelay=${settings.geminiUseOpusRelay})")
        shizuku.addListener { state, svc ->
            val detail = shizuku.detail
            worker.execute {
                if (shizuku.state != state || shizuku.service !== svc) return@execute
                _health.update { it.copy(shizuku = state, shizukuDetail = detail) }
                if (state == ShizukuConnector.State.CONNECTED && svc != null) {
                    if (pendingDialerChange?.acquire == true) attemptDialerChange()
                    runSetup()
                } else {
                    updatePrivileged(null, detail)
                }
            }
        }
        configureCallAccess()
        if (settings.firebaseEnabled && settings.firebaseProjectId.isNotBlank()) firebaseStore.connect(settings.firebaseProjectId, settings.firebaseApiKey, settings.firebaseApplicationId)
        _health.update { it.copy(takeover = settings.takeover) }
        updateReadiness()
        if (!_health.value.takeover) shizuku.stop()
    }

    /** Track ownership before promotion so destruction also cancels a failed start. */
    internal fun onServiceCreated(service: Any) = worker.execute {
        serviceToken = service
        foregroundRunning = false
    }

    /** Called only after startForeground succeeds. All gateway work stays off the main thread. */
    internal fun onForegroundStarted(service: Any) = worker.execute {
        if (serviceToken !== service) return@execute
        foregroundRunning = true
        foregroundRequested = true
        startCustomerOutreachScheduler()
        startGateway()
        updateReadiness()
    }

    internal fun onForegroundStopped(service: Any) = worker.execute {
        if (serviceToken !== service) return@execute
        serviceToken = null
        foregroundRunning = false
        stopCustomerOutreachScheduler()
        // Destruction releases resources, never changes roles or immediately restarts the service.
        // An explicit launch or a later switch-on can request it again.
        foregroundRequested = _health.value.needsForegroundService
        if (pendingDialerChange != null) clearDialerChange()
        stopGateway()
        configureCallAccess()
        updateReadiness()
    }

    private fun startGateway() {
        if (!gatewayEnabled || healthCheck != null) return
        configureCallAccess()
        startBackgroundTasks()
        startSip()
        rebuildBridge()
    }

    /** Stop producers before their dependencies; retain the helper for an explicit role handoff. */
    private fun stopGateway() {
        stopBackgroundTasks()
        runCatching { stopBridge() }.onFailure { AppLog.w("bridge cleanup failed", it) }
        runCatching { stopSip(releaseLibrary = true) }.onFailure { AppLog.w("SIP cleanup failed", it) }
        shizuku.service?.let { svc ->
            runCatching { svc.setupCallAccess(app.packageName, false, _health.value.effectiveCallAccess) }
                .onFailure { AppLog.w("companion cleanup failed", it) }
        }
        if (pendingDialerChange == null) runCatching { shizuku.stop() }
            .onFailure { AppLog.w("Shizuku cleanup failed", it) }
        _health.update { it.copy(privileged = null, sip = EndpointStatus(false,
            if (it.takeover) "gateway stopped" else "takeover off")) }
    }

    private fun startBackgroundTasks() {
        if (healthCheck != null) return
        worker.allowCoreThreadTimeOut(false)
        shizuku.start()
        watchNetwork()
        // Telecom or Shizuku restarts can disrupt call access. Recheck health and repair companion
        // setup while idle if access is unavailable; a missing override alone does not trigger setup.
        healthCheck = worker.scheduleWithFixedDelay(::periodicCheck, 60, 60, TimeUnit.SECONDS)
        scheduleCheck = worker.scheduleWithFixedDelay(::runDueSchedules, 5, 30, TimeUnit.SECONDS)
    }

    private fun stopBackgroundTasks() {
        healthCheck?.cancel(false)
        healthCheck = null
        scheduleCheck?.cancel(false)
        scheduleCheck = null
        dialerRetry?.cancel(false)
        dialerRetry = null
        val callback = networkCallback
        networkCallback = null
        if (callback != null) runCatching {
            app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        }.onFailure { AppLog.w("network callback cleanup failed", it) }
        setupPending = false
        worker.allowCoreThreadTimeOut(true)
    }

    /** Customer outreach continues with the foreground host even when SIP takeover is switched off. */
    private fun startCustomerOutreachScheduler() {
        if (customerOutreachCheck != null) return
        customerOutreachCheck = outreachWorker.scheduleWithFixedDelay(
            {
                runCatching { customerOutreach.runOnePass() }
                    .onFailure { AppLog.w("customer outreach scheduler pass failed", it) }
            },
            10,
            30,
            TimeUnit.SECONDS,
        )
        AppLog.i("customer outreach scheduler started")
    }

    private fun stopCustomerOutreachScheduler() {
        customerOutreachCheck?.cancel(false)
        customerOutreachCheck = null
        AppLog.i("customer outreach scheduler stopped with foreground service")
    }

    // ------------------------------------------------------------ privileged setup / health

    fun runSetup() = worker.execute {
        if (!gatewayEnabled) { setupPending = false; return@execute }
        if (hasActiveWork()) {
            setupPending = true
            _health.update { it.copy(settingsPending = true) }
            return@execute
        }
        setupPending = false
        val svc = shizuku.service ?: return@execute updatePrivileged(null, "Shizuku not connected")
        try {
            refreshRoleState()
            val b = svc.setupCallAccess(app.packageName, _health.value.takeover, _health.value.effectiveCallAccess)
            _health.update { it.copy(lastSetupLog = b.getString("setup_log").orEmpty()) }
            applyHealthBundle(b)
        } catch (e: Exception) {
            AppLog.w("privileged setup failed", e)
            updatePrivileged(null, "setup failed: ${e.message}")
        }
    }

    private fun periodicCheck() {
        if (healthCheck == null) return
        runAutomaticReports()
        // Keep a long-running scheduled customer conversation leased so another recovery
        // worker cannot mistake it for an abandoned call and dial the same customer again.
        val activeScheduledCallId = synchronized(scheduledCallLock) { scheduledCallId }
        activeScheduledCallId?.let { id ->
            runCatching { customers.renewCallScheduleLease(id) }
                .onFailure { AppLog.w("could not renew scheduled call lease $id", it) }
        }
        refreshRoleState()
        val svc = shizuku.service ?: return updateReadiness()
        try {
            val b = svc.health(app.packageName)
            applyHealthBundle(b)
            if (_health.value.takeover && _health.value.effectiveCallAccess == CallAccess.COMPANION &&
                !_health.value.callAccessReady && !hasActiveWork()) {
                AppLog.i("health degraded; re-running setup")
                runSetup()
            }
        } catch (e: Exception) {
            AppLog.w("health check failed", e)
        }
        _health.update { it.copy(inCallServiceBound = CellularEndpoint.isInCallServiceBound) }
    }

    private fun applyHealthBundle(b: Bundle) {
        val map = HealthKeys.BOOLEAN_KEYS.associateWith { b.getBoolean(it) }
        updatePrivileged(map, b.getString(HealthKeys.AUDIO_DETAIL).orEmpty())
    }

    private fun updatePrivileged(map: Map<String, Boolean>?, detail: String) {
        _health.update { it.copy(privileged = map, privilegedDetail = detail) }
        updateReadiness()
        if (map != null) AppLog.i("privileged health: ${map.entries.joinToString { "${it.key}=${it.value}" }} $detail")
    }

    private fun holdsDialer() = app.getSystemService(TelecomManager::class.java).defaultDialerPackage == app.packageName

    private fun refreshRoleState() {
        val holds = holdsDialer()
        val available = app.getSystemService(RoleManager::class.java).isRoleAvailable(RoleManager.ROLE_DIALER)
        _health.update { it.copy(holdsDialer = holds,
            dialerRoleAvailable = available,
            effectiveCallAccess = CallAccess.effective(settings.callAccess, Build.VERSION.SDK_INT, holds)) }
    }

    private fun configureCallAccess() {
        refreshRoleState()
        cellular.setPreferredDialerService(_health.value.holdsDialer)
        if (!cellular.hasCalls) CellularEndpoint.setCompanionComponentEnabled(app,
            gatewayEnabled && _health.value.effectiveCallAccess == CallAccess.COMPANION && Build.VERSION.SDK_INT >= 31)
        // The dialer activity/UI service remain enabled, including when takeover is off.
    }

    fun refreshCallAccess() = worker.execute {
        configureCallAccess()
        updateReadiness()
        // Changing companion registration can change binding. Defer app-controlled setup while
        // Telecom has any call, including calls outside the bridge.
        if (gatewayEnabled) {
            if (!hasActiveWork()) runSetup() else setupPending = true
        }
    }

    @Suppress("DEPRECATION")
    private fun componentEnabled(type: Class<*>, service: Boolean): Boolean = runCatching {
        val component = ComponentName(app, type)
        val pm = app.packageManager
        val info = if (service) pm.getServiceInfo(component, PackageManager.GET_META_DATA)
            else pm.getActivityInfo(component, 0)
        val setting = pm.getComponentEnabledSetting(component)
        val enabled = setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && info.enabled)
        enabled && info.applicationInfo.enabled && (!service ||
            (info as android.content.pm.ServiceInfo).permission == Manifest.permission.BIND_INCALL_SERVICE)
    }.getOrDefault(false)

    private fun updateReadiness() {
        refreshRoleState()
        val h = _health.value
        val p = h.privileged
        val requirements = CallAccessRequirements(h.effectiveCallAccess, Build.VERSION.SDK_INT,
            h.holdsDialer, h.dialerRoleAvailable,
            componentEnabled(GatewayDialerActivity::class.java, false) && componentEnabled(GatewayDialerService::class.java, true),
            componentEnabled(GatewayInCallService::class.java, true),
            p?.get(HealthKeys.MANAGE_ONGOING_CALLS) == true, p?.get(HealthKeys.COMPANION_OVERRIDE) == true,
            listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE).all {
                app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            })
        val access = requirements.ready
        val audio = when (settings.audioMethod) {
            AudioMethod.OFFICIAL -> p?.get(HealthKeys.REDIRECT_AUDIO) == true
            AudioMethod.LEGACY -> p?.get(HealthKeys.DIRECT_AUDIO) == true
            else -> p?.get(HealthKeys.DIRECT_AUDIO) == true || p?.get(HealthKeys.REDIRECT_AUDIO) == true
        }
        val detail = when {
            h.dialerChangeRunning -> "Changing the default dialer"
            h.takeoverOnPending -> "Enabling gateway after current calls end"
            h.takeoverOffPending -> "Turning gateway off after current calls end"
            h.dialerChangePending -> if (h.dialerChangeAcquire)
                "Waiting to become the default dialer" else "Waiting to restore the previous dialer"
            !h.takeover -> if (h.holdsDialer) "Gateway off; this app still holds the dialer role" else "Gateway off"
            !gatewayEnabled -> "Gateway service not running"
            !access -> requirements.problem!!
            h.shizuku != ShizukuConnector.State.CONNECTED -> "Shizuku not connected"
            !audio -> "Selected call audio unavailable: ${h.privilegedDetail}"
            !h.loopbackTest && !settings.aiAutoAnswer && !settings.voicemailEnabled && !h.sip.ready -> "SIP unavailable: ${h.sip.detail}"
            else -> "Gateway ready"
        }
        val ready = !h.dialerChangeRunning && gatewayEnabled && access && audio && h.shizuku == ShizukuConnector.State.CONNECTED &&
            (h.loopbackTest || settings.aiAutoAnswer || settings.voicemailEnabled || h.sip.ready)
        _health.update { it.copy(callAccessReady = access, audioReady = audio, cellularReady = ready, readinessDetail = detail) }
        cellular.setReadiness(ready, detail)
        syncForegroundService()
    }

    private fun syncForegroundService() {
        val h = _health.value
        if (foregroundRequested == h.needsForegroundService) return
        if (GatewayService.sync(app, h)) foregroundRequested = h.needsForegroundService
    }

    private fun hasActiveWork() = telegramSimCall != null || cellular.hasCalls || bridge?.session != null || _health.value.session != null || gemini.hasActiveCall()

    fun showDialerMessage(message: String) { _dialerMessage.value = message }

    /** Called only from an explicit, unlocked UI action. */
    fun changeDefaultDialer(acquire: Boolean) = worker.execute {
        clearDialerChange()
        prepareDialerChangeRequest(acquire)
        attemptDialerChange()
    }

    private fun clearDialerChange() {
        dialerRetry?.cancel(false)
        dialerRetry = null
        pendingDialerChange = null
        _health.update { it.copy(dialerChangePending = false, dialerChangeFailed = false, dialerChangeAcquire = false) }
        _dialerMessage.value = ""
        if (!_health.value.takeover) shizuku.stop()
    }

    private fun prepareDialerChangeRequest(acquire: Boolean) {
        _health.update { it.copy(dialerChangeAcquire = acquire) }
        try {
            val prepared = if (acquire) {
                // Null can mean an empty role; the helper rechecks the holder before any change.
                val holder = app.getSystemService(TelecomManager::class.java).defaultDialerPackage.orEmpty()
                dialerHandoff.prepareAcquisition(PreviousDialer(android.os.Process.myUid() / 100_000, holder))
            } else dialerHandoff.prepare(false)
            pendingDialerChange = prepared.change
            prepared.result?.let(::finishDialerChange)
        } catch (e: Exception) {
            finishDialerChange(DialerRoleResult(DialerRoleResult.FAILED,
                "Could not prepare the dialer change: ${e.message}. Use system default-app settings."))
        }
    }

    private fun finishDialerChange(result: DialerRoleResult) {
        clearDialerChange()
        _health.update { it.copy(dialerChangeFailed = result.status == DialerRoleResult.FAILED) }
        _dialerMessage.value = result.message
        AppLog.i("dialer change: ${result.status} ${result.message}")
        refreshCallAccess()
    }

    private fun attemptDialerChange() {
        val change = pendingDialerChange ?: return
        dialerRetry?.cancel(false)
        dialerRetry = null
        if (change.acquire && (!_health.value.takeover || shizuku.service == null)) {
            _health.update { it.copy(dialerChangePending = true) }
            _dialerMessage.value = "Waiting for Shizuku. You can cancel the dialer change."
            updateReadiness()
            return
        }
        if (hasActiveWork()) { deferDialerChange(); return }
        takeoverControl.applyIfIdle()
        _health.update { it.copy(dialerChangeRunning = true, dialerChangePending = false) }
        val result = try {
            updateReadiness()
            dialerHandoff.execute(change)
        } catch (e: Exception) {
            DialerRoleResult(DialerRoleResult.FAILED, "Dialer change failed: ${e.message}. Use system default-app settings.")
        } finally {
            _health.update { it.copy(dialerChangeRunning = false) }
        }
        if (result.deferred) deferDialerChange() else finishDialerChange(result)
        updateReadiness()
    }

    private fun deferDialerChange() {
        if (!_health.value.takeover) {
            finishDialerChange(DialerRoleResult(DialerRoleResult.FAILED,
                "Gateway off. Choose your phone app in system Settings after current calls end."))
            return
        }
        _health.update { it.copy(dialerChangePending = true) }
        _dialerMessage.value = "Waiting for current calls to end. You can cancel the dialer change."
        // Before acquisition our InCallService may not see the other dialer's calls. The helper
        // queries Telecom, including self-managed calls, on each retry and before each command.
        dialerRetry = worker.schedule({ dialerRetry = null; attemptDialerChange() }, 1, TimeUnit.SECONDS)
    }

    fun cancelDialerChange() = worker.execute {
        val wasPending = pendingDialerChange != null
        clearDialerChange()
        if (wasPending) _dialerMessage.value = "Dialer change cancelled."
    }

    /** Public role-dialog fallback still saves a return destination before Android can kill us. */
    fun rememberDialerForSystemRequest(): Boolean {
        val previous = app.getSystemService(TelecomManager::class.java).defaultDialerPackage
            ?: return false.also { showDialerMessage("Could not read the previous dialer. Use system default-app settings.") }
        if (previous == app.packageName) return true
        val saved = dialerHandoffStore.save(PreviousDialer(android.os.Process.myUid() / 100_000, previous))
        if (!saved) showDialerMessage("Could not save the previous dialer; no role change was attempted.")
        return saved
    }

    private fun sipStatus(endpoint: CallEndpoint, status: EndpointStatus) = worker.execute {
        if (sip !== endpoint) return@execute
        _health.update { it.copy(sip = status) }
        updateReadiness()
    }

    // ------------------------------------------------------------ SIP

    private fun startSip() {
        if (!gatewayEnabled) return
        stopSip()
        val s = settings
        if (!s.takeover) {
            _health.update { it.copy(sip = EndpointStatus(false, "takeover off")) }
            return
        }
        if (s.sipStack != SipStack.BUILTIN) {
            val detail = "SIP_FAILED (PJSUA2 selected but not included in this app build; refusing silent Built-in fallback)"
            AppLog.w(detail)
            _health.update { it.copy(sip = EndpointStatus(false, detail)) }
            return
        }
        if (!s.sipConfigured) {
            val detail = if (s.directOutboundSipEnabled) "SIP_FAILED (missing or invalid direct SIP URI / auth pair)"
                else "SIP_FAILED (incomplete SIP configuration)"
            _health.update { it.copy(sip = EndpointStatus(false, detail)) }
            return
        }
        val directTarget = if (s.directOutboundSipEnabled) runCatching {
            DirectSipTarget.parse(s.directOutboundSipUri)
        }.getOrElse { error ->
            _health.update { it.copy(sip = EndpointStatus(false, "SIP_FAILED (invalid direct SIP URI: ${error.message})")) }
            return
        } else null
        val transport = SipTransport.of(s.sipTransport)
        val srtp = SrtpPolicy.of(s.srtp)
        if (srtp == null) {
            AppLog.w("unknown SRTP policy '${s.srtp}'")
            _health.update { it.copy(sip = EndpointStatus(false, "unknown srtp ${s.srtp}")) }
            return
        }
        if (transport == null || transport != SipTransport.UDP) {
            AppLog.w("SIP transport '${s.sipTransport}' not supported by the selected Built-in stack (UDP only)")
            _health.update { it.copy(sip = EndpointStatus(false, "transport ${s.sipTransport} unsupported (UDP only)")) }
            return
        }
        try {
            val ep: CallEndpoint = SipUserAgent(
                SipConfig(
                    account = SipAccount(
                        server = directTarget?.host ?: s.server,
                        port = directTarget?.port ?: s.port,
                        username = s.username.ifBlank { if (directTarget != null) "gateway" else "" },
                        password = s.password,
                        domain = directTarget?.host ?: s.domain.ifBlank { s.server },
                        displayName = "gateway",
                    ),
                    localPort = s.localSipPort,
                    serverMode = s.serverMode && directTarget == null,
                    registrarLeaseSec = s.registrarLeaseSec,
                    registrarPassword = s.registrarPassword,
                    directOutboundUri = directTarget?.uri,
                ),
                sipLog,
            ).also { ua ->
                ua.addStatusListener { ep, st -> sipStatus(ep, st) }
                ua.start()
            }
            sip = ep
            _health.update { it.copy(sip = ep.status) }
            AppLog.i("SIP stack active: builtin${if (directTarget != null) " direct-outbound (REGISTER disabled)" else if (s.serverMode) " server registrar" else " registrar client"}")
        } catch (e: Throwable) {
            AppLog.w("SIP start failed", e)
            _health.update { it.copy(sip = EndpointStatus(false, "SIP_FAILED (start: ${e.message})")) }
        }
    }

    private fun stopSip(releaseLibrary: Boolean = false) {
        val previous = sip
        sip = null
        (previous as? SipUserAgent)?.stop()
    }

    private fun refreshSipRegistration() {
        (sip as? SipUserAgent)?.refreshRegistration()
    }

    private fun watchNetwork() {
        if (networkCallback != null) return
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var lastAddrs: String? = null
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                if (networkCallback !== this) return
                val addrs = lp.linkAddresses.joinToString { it.address.hostAddress.orEmpty() }
                if (addrs != lastAddrs) {
                    if (lastAddrs != null) {
                        AppLog.i("network addresses changed; re-registering")
                        worker.execute {
                            if (networkCallback === this && _health.value.takeover) refreshSipRegistration()
                        }
                    }
                    lastAddrs = addrs
                }
            }
        }
        networkCallback = callback
        cm.registerDefaultNetworkCallback(callback)
    }

    // ------------------------------------------------------------ bridge

    private fun stopBridge() {
        val previous = bridge
        bridge = null
        val previousEcho = echo
        echo = null
        val previousVoicemail = voicemail
        voicemail = null
        _health.update { it.copy(session = null) }
        try { previous?.stop() } finally {
            previousEcho?.close()
            previousVoicemail?.close()
        }
    }

    private fun rebuildBridge() {
        stopBridge()
        if (!gatewayEnabled) return
        val s = settings
        if (!s.takeover) {
            bridge = null
            AppLog.i("bridge idle: takeover off")
            return
        }
        val loopback = _health.value.loopbackTest
        val sideB: CallEndpoint? = when {
            s.directOutboundSipEnabled -> sip
            loopback -> EchoEndpoint(format = audioFormat()).also { echo = it }
            settings.voicemailEnabled -> newVoicemail().also { voicemail = it }
            settings.aiAutoAnswer -> gemini
            else -> sip
        }
        if (sideB == null) {
            bridge = null
            AppLog.i("bridge idle: SIP not configured")
            return
        }
        // In server mode the SIP side dials whichever phone is registered, so the target only has
        // to be non-empty; "phone" is a readable placeholder when no DID/username is configured.
        val inboundTarget = s.inboundTarget.ifBlank {
            if (s.directOutboundSipEnabled) s.directOutboundSipUri
            else
            s.username.ifBlank { if (s.voicemailEnabled) "voicemail" else if (s.aiAutoAnswer) "gemini" else if (s.serverMode) "phone" else "" }
        }
        val b = CallBridge(
            sideA = cellular,
            sideB = sideB,
            routeAtoB = { inboundTarget },
            routeBtoA = { leg -> leg.target?.takeIf { it != s.username } },
            config = GatewayConfig(
                cellularInboundTarget = inboundTarget,
                busyPolicy = s.busyPolicy,
                allowedDialPrefixes = s.allowedPrefixes.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            ),
            dialPolicyForA = { n -> if (cellular.isEmergencyNumber(n)) HangupCause.FORBIDDEN else null },
            log = { AppLog.i("bridge: $it") },
        )
        b.addListener { session ->
            val description = describe(session)
            worker.execute {
                if (bridge !== b) return@execute
                _health.update { it.copy(session = description) }
                syncForegroundService()
                if (session.endedAtMs != null) {
                    val inboundLeg = session.inbound
                    val outboundLeg = session.outbound
                    val source = when {
                        inboundLeg.kind == "sip" || outboundLeg?.kind == "sip" -> "sip"
                        inboundLeg.kind == "gemini" || outboundLeg?.kind == "gemini" -> "ai"
                        else -> ""
                    }
                    if (source.isNotBlank()) {
                        val phone = inboundLeg.remote.number ?: outboundLeg?.remote?.number.orEmpty()
                        if (phone.isNotBlank()) runCatching {
                            customers.recordBridgeCall(
                                phone = phone,
                                direction = inboundLeg.direction.name,
                                startedAt = session.startedAtMs,
                                endedAt = session.endedAtMs ?: System.currentTimeMillis(),
                                cause = (inboundLeg.endCause ?: outboundLeg?.endCause)?.name ?: "ENDED",
                                source = source,
                            )
                        }.onFailure { AppLog.w("could not persist bridge call history", it) }
                    }
                    if (!cellular.hasCalls) applyDeferredChanges()
                }
            }
        }
        bridge = b
        b.start()
        AppLog.i("bridge listening: cellular <-> ${sideB.name}; SIP state=${_health.value.sip.detail}; this is not evidence of an established SIP call")
    }

    private fun newVoicemail() = VoicemailEndpoint(
        greeting = { VoicemailStore.greeting(app, audioFormat().sampleRate) },
        // Runs on the call thread; file and network work moves to the worker.
        onMessage = { message -> worker.execute { storeVoicemail(message) } },
        answerDelayMs = settings.voicemailAnswerDelaySeconds * 1000L,
        format = audioFormat(),
        // Runs on the media thread: hand off immediately and do the work on the runtime worker.
        onDigit = { digit -> worker.execute { handleVoicemailDigit(digit) } },
    )

    /** A caller pressed a key during voicemail: transfer to the matching employee over SIP, if one is set. */
    private fun handleVoicemailDigit(digit: Char) {
        if (!settings.voicemailEnabled || !settings.voicemailMenuEnabled) return
        val employee = VoicemailMenu.find(settings.voicemailEmployees, digit) ?: return
        val sipEndpoint: CallEndpoint? = sip
        if (sipEndpoint == null || !sipEndpoint.status.ready) {
            AppLog.w("voicemail menu: key pressed but SIP is not ready; caller stays in voicemail")
            return
        }
        // handoffTo keeps the caller in voicemail until the employee answers and restores it if nobody does.
        val started = bridge?.handoffTo(sipEndpoint, employee.sipTarget) == true
        AppLog.i("voicemail menu: key $digit -> transfer started=$started")
    }

    /** Saves the key-press menu and regenerates the greeting so it announces the current employees. */
    fun saveVoicemailMenu(enabled: Boolean, employees: List<VoicemailEmployee>, callback: (String) -> Unit = {}) = worker.execute {
        val clean = VoicemailMenu.normalize(employees)
        val updated = settings.copy(voicemailMenuEnabled = enabled && clean.isNotEmpty(), voicemailEmployees = clean)
        settingsStore.save(updated); _settings.value = updated
        generateGreeting(spokenGreeting(updated)) { message ->
            callback(if (enabled && clean.isEmpty()) "أضف موظفاً واحداً على الأقل لتفعيل القائمة. $message" else message)
        }
    }

    private fun spokenGreeting(s: GatewaySettings) =
        VoicemailMenu.spokenGreeting(s.voicemailGreeting, s.voicemailMenuEnabled, s.voicemailEmployees)

    /** Read at the start of each call. */
    fun setVoiceTuning(bargeInFrames: Int, echoGuardPercent: Int) = worker.execute {
        val updated = settings.copy(
            voiceBargeInFrames = bargeInFrames.coerceIn(VoiceTuning.MIN_BARGE_IN_FRAMES, VoiceTuning.MAX_BARGE_IN_FRAMES),
            voiceEchoGuardPercent = echoGuardPercent.coerceIn(0, VoiceTuning.MAX_ECHO_PERCENT),
        )
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("voice tuning: bargeInFrames=${updated.voiceBargeInFrames} echoGuard=${updated.voiceEchoGuardPercent}% (from next call)")
    }

    fun resetAutoAudioOverride() = worker.execute {
        settingsStore.save(settings.copy(autoAudioOverride = -1).also { _settings.value = it })
        AppLog.i("automatic audio method memory cleared (applies after app restart)")
    }

    private fun storeVoicemail(message: VoicemailMessage) {
        runCatching { VoicemailStore.save(app, message) }
            .onSuccess { file ->
                val caller = message.number.orEmpty().ifBlank { "رقم غير معروف" }
                val seconds = message.message.size / message.sampleRate
                AppLog.i(if (file == null) "voicemail: caller left no message" else "voicemail: message saved ($seconds s)")
                if (file != null) onAdminAlert?.invoke("📼 رسالة صوتية جديدة من $caller ($seconds ثانية). استمع إليها من قسم البريد الصوتي في التطبيق.")
            }
            .onFailure { AppLog.w("could not save voicemail message", it) }
    }

    fun setVoicemail(on: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        if (on) aiAutoAnswerPending = null
        if (hasActiveWork()) {
            voicemailPending = on
            _health.update { it.copy(settingsPending = true) }
            callback("سيُطبق ${if (on) "تشغيل" else "إيقاف"} البريد الصوتي بعد انتهاء المكالمة الحالية.")
            return@execute
        }
        voicemailPending = null
        applyVoicemail(on)
        callback(if (on) "تم تشغيل البريد الصوتي." else "تم إيقاف البريد الصوتي.")
    }

    private fun applyVoicemail(on: Boolean) {
        val updated = settings.copy(voicemailEnabled = on, aiAutoAnswer = settings.aiAutoAnswer && !on)
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("voicemail ${if (on) "ON" else "OFF"}")
        if (on && !VoicemailStore.greetingFile(app).isFile) generateGreeting(spokenGreeting(updated)) { AppLog.i("voicemail greeting: $it") }
        rebuildBridge()
        updateReadiness()
    }

    fun saveVoicemailSettings(greeting: String, delaySeconds: Int, callback: (String) -> Unit = {}) = worker.execute {
        val updated = settings.copy(
            voicemailGreeting = greeting.trim().ifBlank { DEFAULT_VOICEMAIL_GREETING }.take(600),
            voicemailAnswerDelaySeconds = delaySeconds.coerceIn(1, 30),
        )
        val delayChanged = updated.voicemailAnswerDelaySeconds != settings.voicemailAnswerDelaySeconds
        settingsStore.save(updated); _settings.value = updated
        // The delay is read when the bridge is built; never rebuild under a live call.
        if (delayChanged && updated.voicemailEnabled) {
            if (hasActiveWork()) voicemailPending = voicemailPending ?: true else rebuildBridge()
        }
        generateGreeting(spokenGreeting(updated), callback)
    }

    private fun generateGreeting(text: String, done: (String) -> Unit) {
        runCatching { VoicemailGreeting.generate(app, text, done) }
            .onFailure { AppLog.w("could not generate voicemail greeting", it); done("فشل توليد رسالة الترحيب.") }
    }

    fun updateWhatsAppRules(
        groups: Boolean, handoff: Boolean, hours: Boolean, open: String, close: String,
        closedDays: Set<Int>, outsideText: String, excluded: String, callback: (String) -> Unit = {},
    ) = worker.execute {
        if (hours && (WhatsAppRules.parseTime(open) == null || WhatsAppRules.parseTime(close) == null)) {
            callback("اكتب الوقت بالصيغة 09:00 (نظام 24 ساعة).")
            return@execute
        }
        val updated = settings.copy(
            whatsappReplyInGroups = groups, whatsappHandoffEnabled = handoff, whatsappHoursEnabled = hours,
            whatsappOpenTime = open.trim(), whatsappCloseTime = close.trim(), whatsappClosedDays = closedDays,
            whatsappOutsideHoursText = outsideText.trim().ifBlank { DEFAULT_OUTSIDE_HOURS_TEXT },
            whatsappExcluded = excluded.trim(),
        )
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("WhatsApp reply rules saved: groups=$groups, handoff=$handoff, hours=$hours")
        callback("تم حفظ قواعد الرد.")
    }

    fun setWhatsAppApps(personal: Boolean, business: Boolean) = worker.execute {
        val updated = settings.copy(whatsappAllowPersonal = personal, whatsappAllowBusiness = business)
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("WhatsApp allowed apps: personal=$personal, business=$business")
    }

    private fun describe(s: BridgeSession): String? {
        if (s.endedAtMs != null) return null
        val out = s.outbound
        return "${s.origin}: ${redactNumber(s.inbound.remote.number)} ${s.inbound.state} -> ${out?.kind} ${out?.state ?: LegState.NEW}"
    }

    // ------------------------------------------------------------ external controls

    /**
     * Saves only remote-control configuration. This intentionally does not restart SIP,
     * alter takeover, or start a network worker.
     */
    fun updateControlBridgeSettings(url: String, deviceId: String, token: String) = worker.execute {
        val cleanUrl = url.trim().trimEnd('/')
        val cleanId = deviceId.trim()
        if (cleanUrl.isNotEmpty()) {
            val parsed = runCatching { java.net.URI(cleanUrl) }.getOrNull()
            require(parsed?.scheme.equals("https", ignoreCase = true) &&
                !parsed?.host.isNullOrBlank() && parsed?.userInfo == null &&
                parsed?.query == null && parsed?.fragment == null) {
                "Control bridge URL must be a valid HTTPS URL"
            }
            require(cleanId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid device id" }
            require(token.length >= 32) { "Device token must be at least 32 characters" }
        }
        val updated = settings.copy(
            controlBridgeUrl = cleanUrl,
            controlBridgeDeviceId = if (cleanUrl.isEmpty()) "" else cleanId,
            controlBridgeToken = if (cleanUrl.isEmpty()) "" else token,
        )
        settingsStore.save(updated)
        _settings.value = updated
        AppLog.i(if (cleanUrl.isEmpty()) "Voicx remote control disabled" else "Voicx bridge settings saved")
    }

    /** Saves the direct Telegram bot credential without changing SIP or takeover state. */
    fun updateTelegramBotSettings(token: String, allowedUserId: String) = worker.execute {
        val clean = token.trim()
        require(clean.isEmpty() || (clean.length >= 30 && Regex("^[0-9]+:[A-Za-z0-9_-]+$").matches(clean))) {
            "Invalid Telegram bot token format"
        }
        val allowedId = allowedUserId.trim().toLongOrNull()?.takeIf { it > 0 } ?: 0L
        require(clean.isEmpty() || allowedId > 0) { "Enter the numeric Telegram user ID allowed to control this phone" }
        if (settings.telegramBotToken != clean) settingsStore.saveTelegramUpdateOffset(0L)
        val updated = settings.copy(telegramBotToken = clean, telegramAllowedUserId = if (clean.isEmpty()) 0L else allowedId)
        settingsStore.save(updated)
        _settings.value = updated
        AppLog.i(if (clean.isEmpty()) "Telegram control disabled" else "Telegram bot settings saved")
    }

    fun updateGeminiSettings(apiKey: String, model: String = settings.geminiModel, speechRate: Float = settings.geminiSpeechRate, autoSpeechRate: Boolean = settings.geminiAutoSpeechRate, useOpusRelay: Boolean = settings.geminiUseOpusRelay) = worker.execute {
        val cleanKey = apiKey.trim()
        require(cleanKey.isEmpty() || cleanKey.length >= 20) { "Invalid Gemini API key" }
        require(!useOpusRelay || (settings.controlBridgeUrl.isNotBlank() &&
            settings.controlBridgeDeviceId.matches(Regex("[A-Za-z0-9_-]{1,64}")) && settings.controlBridgeToken.length >= 32)) {
            "Save valid Control Bridge URL, device ID, and device token before enabling the Opus relay"
        }
        val cleanModel = model.trim().ifEmpty { "gemini-2.5-flash-native-audio-preview-12-2025" }
        val updated = settings.copy(geminiApiKey = cleanKey, geminiModel = cleanModel, geminiUseOpusRelay = useOpusRelay, geminiSpeechRate = speechRate.coerceIn(0.80f, 1.25f), geminiAutoSpeechRate = autoSpeechRate)
        settingsStore.save(updated); _settings.value = updated
    }

    private fun geminiCallConfigured(): Boolean = if (settings.geminiUseOpusRelay) {
        settings.controlBridgeUrl.isNotBlank() &&
            settings.controlBridgeDeviceId.matches(Regex("[A-Za-z0-9_-]{1,64}")) &&
            settings.controlBridgeToken.length >= 32
    } else settings.geminiApiKey.isNotBlank()

    fun updateGoogleSheetsSettings(spreadsheetId: String, accessToken: String = settings.googleSheetsAccessToken, callback: (String) -> Unit = {}) = worker.execute {
        val updated = settings.copy(googleSheetsSpreadsheetId = spreadsheetId.trim(), googleSheetsAccessToken = accessToken.trim())
        settingsStore.save(updated); _settings.value = updated
        callback("Google Sheets settings saved")
    }

    fun logGoogleSheetsCommand(command: String, arguments: String, userId: Long, status: String, result: String = "", error: String = "") {
        worker.execute {
            runCatching { googleSheetsEvents.appendCommandEvent(settings, command, arguments, userId, status, result, error) }
                .onFailure { AppLog.w("Google Sheets event logging failed: ${it.message}") }
        }
    }

    /** Save Manus and WhatsApp credentials via SettingsStore's Android Keystore encryption. */
    fun updateCustomerOutreachSettings(
        manusApiKey: String,
        connectorId: String,
        whatsappPhoneNumberId: String,
        whatsappAccessToken: String,
        graphVersion: String,
        language: String,
        callback: (String) -> Unit = {},
    ) = worker.execute {
        val key = manusApiKey.trim()
        val connector = connectorId.trim()
        val phoneId = whatsappPhoneNumberId.trim()
        val token = whatsappAccessToken.trim()
        val graph = graphVersion.trim()
        val templateLanguage = language.trim()
        val result = runCatching {
            require(key.isBlank() || key.length >= 16) { "Manus API key format is invalid" }
            require(connector.isNotBlank()) { "Gmail connector ID is required" }
            require(phoneId.isBlank() || phoneId.matches(Regex("[0-9]{1,40}"))) { "WhatsApp Phone Number ID is invalid" }
            require(graph.matches(Regex("v[0-9]+\\.[0-9]+"))) { "Graph API version is invalid" }
            require(templateLanguage.matches(Regex("[A-Za-z]{2,3}([_-][A-Za-z0-9]{2,8})?"))) { "WhatsApp template language is invalid" }
            val updated = settings.copy(
                manusApiKey = key,
                manusGmailConnectorId = connector,
                whatsappPhoneNumberId = phoneId,
                whatsappAccessToken = token,
                whatsappGraphVersion = graph,
                whatsappTemplateLanguage = templateLanguage,
            )
            settingsStore.save(updated)
            _settings.value = updated
            "تم حفظ إعدادات التواصل؛ المفاتيح محفوظة مشفرة."
        }.getOrElse { "تعذر حفظ إعدادات التواصل: ${it.message ?: it.javaClass.simpleName}" }
        callback(result)
    }

    /** Credential-only read; this verifies Manus authentication and does not test Gmail or send email. */
    fun testManusApiKey(apiKey: String, callback: (String) -> Unit) {
        outreachWorker.execute {
            val result = runCatching {
                ManusV2Client(apiKey.trim(), "").checkApiKey()
            }.fold(
                onSuccess = { if (it) "success: Manus API key verified; no email was sent." else "failure: Manus did not confirm this API key." },
                onFailure = { "failure: Manus connection could not be verified (${it.javaClass.simpleName}); no email was sent." },
            )
            callback(result)
        }
    }

    /** GET-only WhatsApp Phone Number check; this does not send a test message. */
    fun testWhatsAppConnection(
        phoneNumberId: String,
        accessToken: String,
        graphVersion: String,
        callback: (String) -> Unit,
    ) {
        outreachWorker.execute {
            val result = runCatching {
                WhatsAppCloudApiClient(accessToken.trim(), phoneNumberId.trim(), graphVersion.trim()).checkPhoneNumberConnection()
            }.fold(
                onSuccess = { if (it) "success: WhatsApp Phone Number access verified; no message was sent." else "failure: WhatsApp access was not verified." },
                onFailure = { "failure: WhatsApp connection could not be verified (${it.javaClass.simpleName}); no message was sent." },
            )
            callback(result)
        }
    }

    fun loadCustomerOutreachTemplates(callback: (List<CustomerOutreachTemplate>) -> Unit) {
        outreachWorker.execute {
            callback(runCatching { customerOutreach.loadTemplates() }.getOrDefault(CustomerOutreachTemplates.defaults))
        }
    }

    fun saveCustomerOutreachTemplate(template: CustomerOutreachTemplate, callback: (String) -> Unit = {}) {
        outreachWorker.execute {
            val result = runCatching {
                require(template.stage in 1..CustomerOutreachTemplates.COUNT) { "قيمة المرحلة غير صالحة" }
                require(template.title.isNotBlank() && template.emailSubject.isNotBlank() && template.emailBody.isNotBlank()) {
                    "العنوان وموضوع البريد ونصه مطلوبة"
                }
                require(template.emailSubject.length <= 180 && template.emailBody.length <= 10_000) { "القالب أطول من الحد المسموح" }
                val unknownTokens = Regex("\\{([^}]+)}").findAll(template.emailSubject + "\n" + template.emailBody)
                    .map { it.groupValues[1] }.filter { it !in setOf("name", "company") }.toSet()
                require(unknownTokens.isEmpty()) { "متغيرات غير مدعومة في القالب؛ المسموح {name} و{company}" }
                require(template.whatsappTemplateName.isBlank() || template.whatsappTemplateName.matches(Regex("[a-z0-9_]{1,512}"))) {
                    "اسم قالب WhatsApp يجب أن يطابق الاسم المعتمد في Meta"
                }
                require(template.whatsappLanguage.matches(Regex("[A-Za-z]{2,3}([_-][A-Za-z0-9]{2,8})?"))) {
                    "رمز لغة قالب WhatsApp غير صالح"
                }
                customerOutreach.saveTemplate(template)
                "تم حفظ قالب المرحلة ${template.stage}."
            }.getOrElse { "تعذر حفظ القالب: ${it.message ?: it.javaClass.simpleName}" }
            callback(result)
        }
    }

    fun startCustomerOutreach(customerId: String, firstAt: Long, minDays: Int, maxDays: Int, callback: (String) -> Unit) = outreachWorker.execute {
        callback(runCatching { customerOutreach.start(customerId.trim(), firstAt, minDays, maxDays) }
            .fold(
                onSuccess = { "تم جدولة تسلسل التواصل ${it.id} للعميل ${it.customerId} من ${ScheduleCommandParser.displayTime(it.firstAt)}؛ القنوات المؤهلة فقط ستُرسل مع إعادة فحص الموافقة قبل كل مرحلة." },
                onFailure = { "تعذر بدء التسلسل: ${it.message ?: it.javaClass.simpleName}" },
            ))
    }

    fun stopCustomerOutreach(sequenceId: String, callback: (String) -> Unit) = outreachWorker.execute {
        val stopped = runCatching { customerOutreach.stop(sequenceId.trim()) }.getOrDefault(false)
        callback(if (stopped) "أُوقف تسلسل التواصل. إن كانت نتيجة رسالة خارجية قيد الانتظار، فحالته تحتاج مراجعة ولن يعاد إرسالها تلقائياً." else "لم يمكن إيقاف التسلسل؛ تحقق من المعرف والحالة النهائية.")
    }

    fun listCustomerOutreach(callback: (String) -> Unit) = outreachWorker.execute {
        val report = runCatching {
            customerOutreach.listSequences().take(30).joinToString("\n") { sequence ->
                val customerName = customers.findById(sequence.customerId)?.name.orEmpty().ifBlank { "عميل" }
                val review = sequence.lastError.takeIf { sequence.status == "needs_review" }?.let { "\n   مراجعة: ${it.take(220)}" }.orEmpty()
                "${sequence.id} | $customerName | ${sequence.stage}/${CustomerOutreachTemplates.COUNT} | ${sequence.status} | ${ScheduleCommandParser.displayTime(sequence.runAt)}$review"
            }.ifBlank { "لا توجد تسلسلات تواصل." }
        }.getOrElse { "تعذر تحميل التسلسلات: ${it.javaClass.simpleName}" }
        callback(report)
    }

    /** Structured sequence rows for the outreach screen; no email bodies or recipients are exposed. */
    internal fun loadOutreachRows(callback: (List<OutreachRow>) -> Unit) = outreachWorker.execute {
        callback(runCatching {
            customerOutreach.listSequences().take(100).map { sequence ->
                OutreachRow(
                    id = sequence.id,
                    customerName = customers.findById(sequence.customerId)?.name.orEmpty().ifBlank { "عميل" },
                    stage = sequence.stage, status = sequence.status, runAt = sequence.runAt,
                    needsReviewReason = sequence.lastError.takeIf { sequence.status == "needs_review" }.orEmpty(),
                )
            }
        }.getOrDefault(emptyList()))
    }

    fun loadCallInstructionTemplates(callback: (Map<String, String>) -> Unit) = worker.execute {
        callback(mapOf(
            "first" to customers.callInstructionTemplate("first"),
            "reminder" to customers.callInstructionTemplate("reminder"),
            "busy_retry" to customers.callInstructionTemplate("busy_retry"),
        ))
    }

    fun saveCallInstructionTemplate(stage: String, instruction: String, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching { customers.saveCallInstructionTemplate(stage, instruction) }
            .fold({ "تم حفظ نموذج تعليمات الاتصال في SQLite." }, { "تعذر حفظ النموذج: ${it.message ?: it.javaClass.simpleName}" }))
    }

    /** WhatsApp notification bridge settings are isolated from gateway/SIP lifecycle. */
    fun updateWhatsAppSettings(
        enabled: Boolean,
        endpoint: String,
        token: String,
        repliesEnabled: Boolean = settings.whatsappRepliesEnabled,
        localRepliesEnabled: Boolean = settings.whatsappLocalRepliesEnabled,
        localReplyText: String = settings.whatsappLocalReplyText,
    ) = worker.execute {
        val cleanEndpoint = endpoint.trim().trimEnd('/').ifBlank { DEFAULT_WHAUTO_ENDPOINT }
        val parsed = runCatching { java.net.URI(cleanEndpoint) }.getOrNull()
        require(parsed?.scheme.equals("https", ignoreCase = true) && !parsed?.host.isNullOrBlank() &&
            parsed?.userInfo == null && parsed?.query == null && parsed?.fragment == null) {
            "WhatsApp endpoint must be a valid HTTPS URL"
        }
        val updated = settings.copy(
            whatsappEnabled = enabled,
            whatsappLocalRepliesEnabled = localRepliesEnabled,
            whatsappLocalReplyText = localReplyText.trim().ifBlank { settings.whatsappLocalReplyText },
            whatsappRepliesEnabled = repliesEnabled,
            whatsappEndpoint = cleanEndpoint,
            whatsappToken = token.trim(),
        )
        settingsStore.save(updated)
        _settings.value = updated
        AppLog.i("WhatsApp settings saved: bridge=$enabled, serverReplies=$repliesEnabled, localReplies=$localRepliesEnabled, key=${if (token.isBlank()) "missing" else "set"}")
        WhatsAppBridge.retryPending()
    }

    fun setWhatsAppEnabled(on: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        val updated = settings.copy(whatsappEnabled = on)
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("WhatsApp notification bridge ${if (on) "enabled" else "disabled"} via Telegram")
        callback(if (on) "تم تشغيل جسر WhatsApp." else "تم إيقاف جسر WhatsApp.")
    }

    fun setWhatsAppRepliesEnabled(on: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        val updated = settings.copy(whatsappRepliesEnabled = on)
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("WhatsApp clinic replies ${if (on) "enabled" else "disabled"} via Telegram")
        callback(if (on) "تم تشغيل إرسال رد الخادم إلى العملاء." else "تم إيقاف إرسال رد الخادم إلى العملاء.")
    }

    fun setWhatsAppLocalRepliesEnabled(on: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        val updated = settings.copy(whatsappLocalRepliesEnabled = on)
        settingsStore.save(updated); _settings.value = updated
        AppLog.i("WhatsApp local replies ${if (on) "enabled" else "disabled"} via Telegram")
        callback(if (on) "تم تشغيل الرد المحلي التلقائي لـ WhatsApp." else "تم إيقاف الرد المحلي التلقائي لـ WhatsApp.")
    }

    fun setAiAutoAnswer(on: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        if (on && !geminiCallConfigured()) {
            callback("تعذر تشغيل الرد الآلي: احفظ مفتاح Gemini أو أكمل إعداد Gemini Opus relay.")
            return@execute
        }
        if (on) voicemailPending = null
        if (settings.aiAutoAnswer == on && aiAutoAnswerPending == null && !(on && settings.voicemailEnabled)) {
            callback(if (on) "الرد الآلي بواسطة Gemini مفعّل بالفعل." else "الرد الآلي بواسطة Gemini متوقف بالفعل.")
            return@execute
        }
        if (hasActiveWork()) {
            aiAutoAnswerPending = on
            _health.update { it.copy(settingsPending = true) }
            callback("تم قبول الطلب؛ سيُطبق ${if (on) "تشغيل" else "إيقاف"} الرد الآلي بواسطة Gemini بعد انتهاء المكالمة الحالية.")
            return@execute
        }
        applyAiAutoAnswer(on)
        callback(if (on) "تم تشغيل الرد الآلي للمكالمات الواردة بواسطة Gemini." else "تم إيقاف الرد الآلي بواسطة Gemini.")
    }

    private fun applyAiAutoAnswer(on: Boolean) {
        settingsStore.save(settings.copy(aiAutoAnswer = on, voicemailEnabled = settings.voicemailEnabled && !on).also { _settings.value = it })
        AppLog.i("Gemini auto-answer ${if (on) "ON" else "OFF"}")
        rebuildBridge()
        updateReadiness()
    }

    private val outboundCallStarting = java.util.concurrent.atomic.AtomicBoolean(false)
    fun startAiCall(number: String, name: String, role: String, company: String) = worker.execute {
        if (!outboundCallStarting.compareAndSet(false, true)) { AppLog.w("duplicate outbound AI call request rejected"); return@execute }
        try {
            require(geminiCallConfigured()) { "Configure a Gemini API key or the authenticated Opus relay first" }
            val clean = PhoneNumberNormalizer.normalizeYemen(number)
            check(cellular.status.ready && cellular.hasReadySim() && !cellular.hasCalls && _health.value.session == null) { "SIM or cellular call resource is not ready" }
            check(!hasActiveWork()) { "Another call is already active" }
            val customer = runCatching { customers.findByPhone(clean) ?: customers.findByPhone(number.trim()) }.getOrNull()
            val firstTemplate = customers.callInstructionTemplate("first")
            val priorContext = customers.salesContextForCall(clean)
            gemini.setContext(GeminiAiEndpoint.CallContext(
                name = customer?.name?.ifBlank { name.trim() } ?: name.trim(),
                role = customer?.role?.ifBlank { role.trim() } ?: role.trim(),
                company = customer?.company?.ifBlank { company.trim() } ?: company.trim(),
                instructions = buildString {
                    appendLine("نموذج تعليمات الاتصال الأول من قاعدة البيانات:")
                    appendLine(firstTemplate)
                    customer?.let { appendLine(CustomerKnowledgePolicy.promptContext(it)) }
                }.take(7000),
                memories = (runCatching { customers.memoriesFor(clean) }.getOrDefault("") + "\n" + priorContext).take(10000),
                knownCustomer = customer != null,
            ))
            gemini.startOutbound(cellular, clean, Party(clean, name.trim().ifBlank { null }))
        } catch (e: Exception) { AppLog.w("outbound AI call rejected before dialing: ${e.message}") }
        finally { outboundCallStarting.set(false) }
    }

    private fun runDueSchedules() {
        lastScheduleCheckAt = System.currentTimeMillis()
        if (!gatewayEnabled) return
        runDueSmsSchedules()
        repeat(3) {
            val schedule = runCatching { customers.claimDueSchedule() }.getOrElse {
                AppLog.w("could not claim scheduled call", it)
                return
            } ?: return
            val optedOut = runCatching { customers.isPhoneOptedOut(schedule.phone) }.getOrDefault(true)
            val campaignBlocked = runCatching { customers.campaignCustomerBlocked(schedule.campaignCustomerId) }.getOrDefault(true)
            if (optedOut || campaignBlocked) {
                customers.updateScheduleStatus(schedule.id.orEmpty(), "cancelled", "contact is opted out or campaign customer is blocked")
                return@repeat
            }
            if (hasActiveWork()) {
                customers.deferSchedule(schedule.id.orEmpty(), System.currentTimeMillis() + 60_000L, "gateway busy")
                AppLog.w("scheduled call ${schedule.id} deferred because gateway is busy")
                return@repeat
            }
            if (!geminiCallConfigured() || !cellular.status.ready || !cellular.hasReadySim() || cellular.hasCalls || _health.value.session != null) {
                customers.deferSchedule(schedule.id.orEmpty(), System.currentTimeMillis() + 60_000L, "call prerequisites are temporarily unavailable")
                AppLog.w("scheduled call ${schedule.id} deferred until call prerequisites are ready")
                return@repeat
            }
            try {
                check(!hasActiveWork()) { "gateway busy" }
                val normalizedPhone = PhoneNumberNormalizer.normalizeYemen(schedule.phone)
                val customer = customers.findById(schedule.customerId) ?: customers.findByPhone(normalizedPhone)
                gemini.setContext(GeminiAiEndpoint.CallContext(
                    name = customer?.name.orEmpty(), role = customer?.role.orEmpty(), company = customer?.company.orEmpty(),
                    instructions = buildString {
                        val stage = when {
                            schedule.note.contains("stage:busy_retry") -> "busy_retry"
                            schedule.note.contains("stage:reminder") -> "reminder"
                            else -> "reminder"
                        }
                        appendLine("نموذج تعليمات مرحلة الاتصال من قاعدة البيانات:")
                        appendLine(customers.callInstructionTemplate(stage))
                        customer?.let { appendLine(CustomerKnowledgePolicy.promptContext(it)) }
                        schedule.note.takeIf(String::isNotBlank)?.let {
                            appendLine("سبب الاتصال وتعليماته الخاصة:")
                            appendLine(it.trim())
                        }
                        if (schedule.recurrence != "none") {
                            appendLine("هذا اتصال متابعة متكرر (${schedule.recurrence}).")
                            appendLine("ابدأ من آخر نقطة في الحوار السابق، واستخدم سجل المكالمات والرسائل المرفق كسياق تكاملي.")
                            appendLine("لا تعِد أسئلة سبق أن أجاب عنها العميل؛ لخّص ما تعرفه واسأل فقط عن التغيير أو الخطوة التالية.")
                            appendLine("حافظ على استمرارية الاسم والاحتياجات والوعود السابقة، ولا تدّعِ معرفة معلومات غير موجودة في السجل.")
                        }
                    }.trim().take(9000),
                    memories = (customers.memoriesFor(normalizedPhone) + "\n" + customers.salesContextForCall(normalizedPhone)).take(12000),
                    knownCustomer = customer != null,
                ))
                synchronized(scheduledCallLock) {
                    scheduledCallId = schedule.id
                    scheduledCampaignCustomerId = schedule.campaignCustomerId
                }
                customers.updateScheduleStatus(schedule.id.orEmpty(), "running")
                gemini.startOutbound(cellular, normalizedPhone, Party(normalizedPhone, customer?.name?.ifBlank { null }))
                AppLog.i("scheduled Gemini call started: ${schedule.id}")
            } catch (e: Exception) {
                synchronized(scheduledCallLock) {
                    if (scheduledCallId == schedule.id) {
                        scheduledCallId = null
                        scheduledCampaignCustomerId = null
                    }
                }
                customers.updateScheduleStatus(schedule.id.orEmpty(), "failed", e.message ?: e.javaClass.simpleName)
                AppLog.w("scheduled Gemini call failed: ${schedule.id}", e)
            }
        }
    }

    /** Sends due marketing/notification SMS independently from the call queue. */
    private fun runDueSmsSchedules() {
        repeat(3) {
            val schedule = runCatching { customers.claimDueSmsSchedule() }.getOrElse {
                AppLog.w("could not claim scheduled SMS", it)
                return
            } ?: return
            val scheduledCustomer = runCatching { customers.findById(schedule.customerId) }.getOrNull()
            val optedOut = runCatching { customers.isChannelOptedOut(schedule.phone, "sms") }.getOrDefault(true)
            val campaignBlocked = runCatching { customers.campaignCustomerBlocked(schedule.campaignCustomerId) }.getOrDefault(true)
            val hasRecordedConsent = scheduledCustomer?.id?.let { runCatching { customers.hasCurrentConsent(it, "sms") }.getOrDefault(false) } ?: false
            if (!CustomerSmsConsentPolicy.canSend(scheduledCustomer, hasRecordedConsent, optedOut, campaignBlocked)) {
                customers.updateSmsScheduleStatus(schedule.id.orEmpty(), "cancelled", "customer missing, explicit SMS consent absent, opted out, or campaign customer blocked")
                return@repeat
            }
            if (settings.smsApiKey.isBlank()) {
                customers.deferSmsSchedule(schedule.id.orEmpty(), System.currentTimeMillis() + 5 * 60_000L, "SMS provider key is not configured yet")
                AppLog.w("scheduled SMS ${schedule.id} deferred until SMS provider configuration is ready")
                return@repeat
            }
            try {
                val normalizedPhone = PhoneNumberNormalizer.normalizeYemen(schedule.phone)
                val stage = customers.sequenceStage(schedule)
                val finalMessage = if (stage != null && stage > 1) {
                    val sequenceId = schedule.note.split(':').getOrNull(1).orEmpty()
                    val sequence = customers.customerSmsSequence(sequenceId) ?: error("سجل تسلسل الرسائل غير موجود")
                    val customer = customers.findById(sequence.text("customerId")) ?: error("بيانات العميل غير موجودة")
                    val conversationStart = sequence.long("firstSentAt")
                    val replyWindowStart = CustomerSmsSequencePolicy.replyWindowStart(
                        stage, sequence.long("firstSentAt"), sequence.long("secondSentAt"),
                    )
                    val historyDocs = customers.customerSmsHistorySince(customer.id.orEmpty(), conversationStart)
                    val replies = customers.customerSmsRepliesSince(customer.id.orEmpty(), replyWindowStart).map { it.text("body") }
                    val draft = if (replies.isEmpty()) schedule.message else {
                        val history = historyDocs.map { "${it.text("direction")}: ${it.text("body")}" }
                        smsWriter.createFollowUp(customer, stage, replies, history, salesAdminStore.assistantContext())
                    }
                    val latestReplies = customers.customerSmsRepliesSince(customer.id.orEmpty(), replyWindowStart).map { it.text("body") }
                    if (latestReplies.size > replies.size) {
                        val latestHistory = customers.customerSmsHistorySince(customer.id.orEmpty(), conversationStart)
                            .map { "${it.text("direction")}: ${it.text("body")}" }
                        smsWriter.createFollowUp(customer, stage, latestReplies, latestHistory, salesAdminStore.assistantContext())
                    } else draft
                } else schedule.message
                val latestCustomer = customers.findById(schedule.customerId)
                val latestConsent = latestCustomer?.id?.let { customers.hasCurrentConsent(it, "sms") } ?: false
                if (customers.isChannelOptedOut(normalizedPhone, "sms") ||
                    !CustomerSmsConsentPolicy.canSend(latestCustomer, latestConsent, optedOut = false, campaignBlocked = false)) {
                    customers.updateSmsScheduleStatus(schedule.id.orEmpty(), "cancelled", "SMS consent was revoked before submission")
                    return@repeat
                }
                SmsApiClient(settings.smsApiKey).send(normalizedPhone, finalMessage).getOrThrow()
                if (stage != null) customers.completeCustomerSmsStage(schedule, finalMessage)
                else {
                    customers.updateSmsScheduleStatus(schedule.id.orEmpty(), "sent")
                    customers.recordOutgoingSms(normalizedPhone, finalMessage, scheduleId = schedule.id.orEmpty())
                }
                AppLog.i("scheduled SMS sent: ${schedule.id}")
            } catch (e: Exception) {
                customers.updateSmsScheduleStatus(schedule.id.orEmpty(), "failed", e.message ?: e.javaClass.simpleName)
                AppLog.w("scheduled SMS failed: ${schedule.id}", e)
            }
        }
    }

    fun stopAiCall() = worker.execute { gemini.stop() }

    fun checkAiConnection(callback: (String) -> Unit) = worker.execute {
        gemini.checkConnection(callback)
    }

    fun testFirebaseConnection(projectId: String, apiKey: String, applicationId: String, callback: (String) -> Unit) = worker.execute {
        val result = firebaseStore.test(projectId.trim(), apiKey.trim(), applicationId.trim())
        callback(result.fold({ "نجح اختبار الاتصال خلال ${it} ms" }, { firebaseStore.lastError.ifBlank { "فشل اختبار الاتصال" } }))
    }
    fun testLocalDatabase(callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            firebaseStore.requireDatabase().all("customers").size
            "نجح اختبار قاعدة SQLite المحلية"
        }.getOrElse { "فشل اختبار قاعدة SQLite المحلية: ${it.message.orEmpty()}" })
    }
    fun localDatabaseStatus(): String = "SQLite محلية متصلة؛ البيانات محفوظة داخل الهاتف"
    fun localDatabaseSummary(): String = runCatching {
        val db = firebaseStore.requireDatabase()
        listOf("customers", "customer_memories", "customer_messages", "customer_sms_sequences", "customer_outreach_sequences", "customer_outreach_events", "outreach_templates", "contact_consent_audit", "contact_channel_suppressions", "call_summaries", "call_schedules", "sms_schedules", "campaigns", "campaign_customers", "sales_admin_leads", "schedule_reconciliation_audit")
            .joinToString("\n") { "$it: ${db.count(it)}" }
    }.getOrElse { "تعذر قراءة قاعدة البيانات المحلية: ${it.javaClass.simpleName}" }
    fun automaticSchedulingReport(): String = runCatching {
        val calls = customers.listSchedules(100)
        val sms = customers.listSmsSchedules(100)
        val outreach = customerOutreach.listSequences()
        val now = System.currentTimeMillis()
        val pending = calls.count { it.status == "pending" } + sms.count { it.status == "queued" }
        val running = calls.count { it.status == "running" } + sms.count { it.status == "running" }
        val review = calls.count { it.status == ScheduleLeasePolicy.RECONCILIATION_STATUS } + sms.count { it.status == ScheduleLeasePolicy.RECONCILIATION_STATUS }
        val outreachActive = outreach.count { it.status in setOf("scheduled", "running", "waiting_email") }
        val outreachReview = outreach.count { it.status == "needs_review" }
        val outreachNext = outreach.filter { it.status == "scheduled" && it.runAt >= now }.minOfOrNull { it.runAt }
        val next = (calls.filter { it.status == "pending" && it.runAt >= now }.map { it.runAt } +
            sms.filter { it.status == "queued" && it.runAt >= now }.map { it.runAt }).minOrNull()
        val last = lastScheduleCheckAt.takeIf { it > 0L }?.let(ScheduleCommandParser::displayTime) ?: "لم تبدأ بعد"
        "محرك التشغيل التلقائي: ${if (gatewayEnabled) "مفعل" else "متوقف"}\n" +
            "آخر فحص: $last\n" +
            "قيد الانتظار: $pending | قيد التنفيذ: $running | تحتاج مراجعة: $review\n" +
            "الموعد القادم: ${next?.let(ScheduleCommandParser::displayTime) ?: "لا يوجد"}\n" +
            "المكالمات وSMS تُنفذ كل 30 ثانية عند تشغيل Gateway.\n" +
            "تسلسل العملاء: ${if (customerOutreachCheck?.isCancelled == false) "عامل خدمة الخلفية يعمل" else "خدمة الخلفية متوقفة"} | نشطة: $outreachActive | للمراجعة: $outreachReview | القادمة: ${outreachNext?.let(ScheduleCommandParser::displayTime) ?: "لا يوجد"}."
    }.getOrElse { "تعذر قراءة حالة التشغيل التلقائي: ${it.message ?: it.javaClass.simpleName}" }
    fun maintainLocalDatabase(callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching {
            val removed = customers.purgeOldOperationalData()
            "اكتملت صيانة SQLite. تم حذف $removed سجلًا تشغيليًا منتهيًا؛ لم تُحذف بيانات العملاء أو سجلات المراجعة."
        }.getOrElse { "فشلت صيانة قاعدة البيانات: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun localDatabaseCustomers(): String = runCatching {
        customers.listCustomers(5).joinToString("\n") {
            "${it.reference} | ${it.name} | ${it.role} | ${it.company} | ${it.phone} | شخصي: ${it.personalEmail.ifBlank { "—" }} | مهني: ${it.workEmail.ifBlank { "—" }} | WhatsApp: ${if (it.phoneHasWhatsApp) "مرتبط" else "غير مرتبط"} | موافقة البريد/WhatsApp: ${if (it.emailContactConsent) "نعم" else "لا"}/${if (it.whatsappContactConsent) "نعم" else "لا"}"
        }
            .ifBlank { "لا يوجد عملاء" }
    }.getOrElse { "تعذر قراءة العملاء: ${it.javaClass.simpleName}" }
    fun localDatabaseCustomerOptions(limit: Int = 20, offset: Int = 0): List<VoicxCustomer> =
        runCatching { customers.listCustomers(limit.coerceIn(1, 100), offset.coerceAtLeast(0)) }.getOrDefault(emptyList())
    fun localDatabaseCustomerCount(): Long = runCatching { customers.customerCount() }.getOrDefault(0L)
    fun localCustomer(id: String): VoicxCustomer? = runCatching { customers.findById(id) }.getOrNull()
    fun searchLocalCustomers(query: String, limit: Int = 50): List<VoicxCustomer> =
        runCatching { customers.search(query, limit.coerceIn(1, 200)) }.getOrDefault(emptyList())
    fun filterLocalCustomers(field: CustomerFilterField, value: String, limit: Int = 100): List<VoicxCustomer> =
        runCatching { customers.filterCustomers(field, value, limit.coerceIn(1, 100)) }.getOrDefault(emptyList())
    fun localCompanyCustomers(company: String, limit: Int = 100): List<VoicxCustomer> =
        runCatching {
            val key = company.trim()
            CompanyDirectoryPolicy.members(customers.allCustomers(), key, limit)
        }.getOrDefault(emptyList())
    fun localCallHistory(phone: String? = null, limit: Int = 50): List<CallHistoryEntry> =
        runCatching { customers.listCallHistory(phone, limit) }.getOrDefault(emptyList())
    private fun trustedRecordingPath(path: String, expectedName: String): String {
        if (path.isBlank()) return ""
        return runCatching {
            val root = java.io.File(app.filesDir, "call_recordings").canonicalFile
            val file = java.io.File(path).canonicalFile
            val prefix = root.path + java.io.File.separator
            file.path.takeIf { it.startsWith(prefix) && file.name == expectedName && file.isFile && file.length() > 44 }.orEmpty()
        }.getOrDefault("")
    }
    internal fun callDetail(id: String): CallDetail? = runCatching { customers.callDetail(id)?.let { detail ->
        detail.copy(
            customerAudioPath = trustedRecordingPath(detail.customerAudioPath, "customer.wav"),
            geminiAudioPath = trustedRecordingPath(detail.geminiAudioPath, "gemini.wav"),
        )
    } }.getOrNull()
    internal fun reanalyzeCall(id: String): Result<String> = runCatching {
        val saved = callDetail(id) ?: error("المكالمة غير موجودة")
        val transcript = saved.transcript
        val audio = listOf(saved.customerAudioPath, saved.geminiAudioPath).filter(String::isNotBlank)
        val result = if (audio.size == 2) {
            runCatching { GeminiCallReanalyzer().analyze(settings.geminiApiKey, transcript, audio) }
                .recoverCatching { error ->
                    require(transcript.isNotBlank()) { error.message ?: "تعذر تحليل الملفين الصوتيين" }
                    "تعذر تحليل الصوت هذه المرة (${error.message ?: "خطأ اتصال"})؛ أُعيد التحليل من التفريغ النصي فقط، ولا يمكن التحقق من جودة الصوت.\n" +
                        GeminiCallReanalyzer().analyze(settings.geminiApiKey, transcript)
                }.getOrThrow()
        } else GeminiCallReanalyzer().analyze(settings.geminiApiKey, transcript)
        customers.saveCallReanalysis(id, result)
        if (audio.size == 2) customers.saveCallAudioAnalysis(saved.callId, result)
        val callId = customers.callDetail(id)?.callId.orEmpty()
        val chunks = result.chunked(3_500).mapIndexed { index, part ->
            "إعادة تحليل مكالمة محفوظة · callId=$callId\nالجزء ${index + 1}:\n$part"
        }
        onAiReport?.invoke(chunks)
        result
    }
    fun localCustomerMessages(customerId: String, limit: Int = 50): List<CustomerMessageEntry> =
        runCatching { customers.listCustomerMessages(customerId, limit) }.getOrDefault(emptyList())
    fun localDatabaseSchedules(): String = runCatching {
        val calls = customers.listSchedules(10).joinToString("\n") { "اتصال | ${it.phone} | ${it.runAt} | ${it.status} | ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)}" }
        val sms = customers.listSmsSchedules(10).joinToString("\n") { "SMS | ${it.phone} | ${it.runAt} | ${it.status} | ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)}" }
        listOf(calls, sms).filter(String::isNotBlank).joinToString("\n").ifBlank { "لا توجد جدولة" }
    }.getOrElse { "تعذر قراءة الجدولة: ${it.javaClass.simpleName}" }
    fun exportLocalDatabase(uri: Uri, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching {
            app.contentResolver.openOutputStream(uri)?.use { firebaseStore.requireDatabase().exportTo(it) }
                ?: error("تعذر فتح ملف التصدير")
            "تم تصدير قاعدة SQLite المحلية بنجاح. لا يتضمن الملف مفاتيح Telegram أو Gemini أو SMS."
        }.getOrElse { "فشل تصدير قاعدة البيانات: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun importLocalDatabase(uri: Uri, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching {
            app.contentResolver.openInputStream(uri)?.use { input ->
                val backup = firebaseStore.requireDatabase().importFrom(input)
                "تم استيراد قاعدة البيانات. أُنشئت نسخة احتياطية محلية: ${backup.name}"
            } ?: error("تعذر فتح ملف الاستيراد")
        }.getOrElse { "فشل استيراد قاعدة البيانات: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun saveFirebaseSettings(projectId: String, apiKey: String, applicationId: String, enable: Boolean, callback: (String) -> Unit = {}) = worker.execute {
        val cleanProject = projectId.trim(); val cleanKey = apiKey.trim(); val cleanAppId = applicationId.trim()
        require(cleanProject.matches(Regex("[a-z0-9-]{6,63}"))) { "Firebase Project ID غير صالح" }
        require(cleanKey.isNotBlank() && cleanAppId.isNotBlank()) { "بيانات Firebase غير مكتملة" }
        if (enable) firebaseStore.connect(cleanProject, cleanKey, cleanAppId).getOrElse { error(firebaseStore.lastError.ifBlank { "تعذر الاتصال بـ Firebase" }) } else firebaseStore.disconnect()
        val updated = settings.copy(firebaseProjectId = cleanProject, firebaseApiKey = cleanKey, firebaseApplicationId = cleanAppId, firebaseEnabled = enable, firebaseLastSuccessAt = firebaseStore.lastSuccessAt ?: settings.firebaseLastSuccessAt)
        settingsStore.save(updated); _settings.value = updated
        callback(if (enable) "تم تفعيل اتصال Firebase" else "تم حفظ إعدادات Firebase دون تفعيل الاتصال")
    }
    fun disconnectFirebase() = worker.execute { firebaseStore.disconnect(); settingsStore.save(settings.copy(firebaseEnabled = false).also { _settings.value = it }) }
    fun firebaseStatus(): String = when (firebaseStore.state) {
        FirebaseState.CONNECTED -> "مزامنة Firebase متصلة؛ آخر نجاح: ${firebaseStore.lastSuccessAt ?: 0L}"
        FirebaseState.ERROR -> "مزامنة Firebase غير متاحة: ${firebaseStore.lastError}. البيانات المحلية SQLite ما زالت تعمل."
        FirebaseState.DISCONNECTED -> "مزامنة Firebase متوقفة؛ البيانات محفوظة محلياً في SQLite."
    }
    /** Import JSON customer records without replacing any existing customer. */
    fun importCustomersJson(uri: Uri, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching {
            val raw = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("تعذر فتح ملف JSON")
            val trimmed = raw.trim()
            require(trimmed.isNotEmpty()) { "ملف JSON فارغ" }
            val entries = if (trimmed.startsWith("[")) org.json.JSONArray(trimmed) else {
                val root = org.json.JSONObject(trimmed)
                root.optJSONArray("customers") ?: root.optJSONArray("clients") ?: org.json.JSONArray().put(root)
            }
            var imported = 0
            var skippedExisting = 0
            var skippedInvalid = 0
            val seen = mutableSetOf<String>()
            fun value(obj: org.json.JSONObject, vararg keys: String): String {
                keys.forEach { key ->
                    val v = obj.opt(key)
                    if (v != null && v != org.json.JSONObject.NULL) {
                        val s = v.toString().trim()
                        if (s.isNotBlank()) return s
                    }
                }
                return ""
            }
            for (index in 0 until entries.length()) {
                val obj = entries.optJSONObject(index)
                if (obj == null) { skippedInvalid++; continue }
                val phone = value(obj, "phone", "mobile", "number", "رقم الهاتف", "الهاتف")
                val name = value(obj, "name", "customerName", "الاسم", "اسم العميل")
                if (phone.isBlank() || name.isBlank()) { skippedInvalid++; continue }
                val normalized = PhoneNumberNormalizer.normalizeYemen(phone)
                if (!seen.add(normalized) || customers.findByPhone(normalized) != null) {
                    skippedExisting++
                    continue
                }
                customers.upsert(VoicxCustomer(
                    phone = normalized, name = name,
                    role = value(obj, "role", "job", "الوظيفة", "المسمى الوظيفي"),
                    company = value(obj, "company", "organization", "الشركة", "المؤسسة"),
                    personalEmail = value(obj, "personalEmail", "personal_email", "البريد الشخصي"),
                    workEmail = value(obj, "workEmail", "work_email", "email", "البريد المهني", "البريد"),
                    notes = value(obj, "notes", "note", "ملاحظات"),
                    instructions = value(obj, "instructions", "assistantInstructions", "تعليمات المساعد"),
                    groups = (obj.optJSONArray("groups") ?: obj.optJSONArray("المجموعات"))?.let { a ->
                        (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf(String::isNotBlank) }
                    } ?: emptyList(),
                    phoneHasWhatsApp = obj.optBoolean("phoneHasWhatsApp", false),
                    emailContactConsent = obj.optBoolean("emailContactConsent", false),
                    whatsappContactConsent = obj.optBoolean("whatsappContactConsent", false),
                    contactFieldsProvided = true,
                    activity = value(obj, "activity", "industry", "businessType", "النشاط", "النشاط التجاري"),
                    location = value(obj, "location", "city", "region", "الموقع", "المدينة", "المنطقة"),
                    fuelNeed = value(obj, "fuelNeed", "fuelType", "need", "احتياج الوقود", "نوع الوقود"),
                    dailyConsumption = value(obj, "dailyConsumption", "daily_usage", "الاستهلاك اليومي"),
                    monthlyConsumption = value(obj, "monthlyConsumption", "monthly_usage", "الاستهلاك الشهري"),
                    expectedSupplyAt = value(obj, "expectedSupplyAt", "supplyDate", "deliveryTime", "موعد التوريد", "تاريخ التوريد"),
                    profileSource = value(obj, "profileSource", "source", "مصدر البيانات").ifBlank { "json_import" },
                ))
                imported++
            }
            "اكتمل الاستيراد: أُضيف $imported عميل، وتُخطّي $skippedExisting رقم مكرر أو موجود مسبقاً، ورُفض $skippedInvalid سجل غير صالح."
        }.getOrElse { "فشل استيراد JSON: ${it.message ?: it.javaClass.simpleName}" })
    }

    fun saveCustomer(customer: VoicxCustomer, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching {
            val id = customers.upsert(customer)
            customers.findById(id)?.reference ?: id
        }.getOrElse { "خطأ حفظ العميل: ${it.javaClass.simpleName}" })
    }

    /** Generate three personalized messages, persist them, and automatically queue the first at the chosen time. */
    fun prepareCustomerSmsSequence(phone: String, firstAt: Long, callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            require(settings.geminiApiKey.isNotBlank()) { "مفتاح Gemini API غير مضبوط" }
            val normalized = PhoneNumberNormalizer.normalizeYemen(phone)
            require(!customers.isPhoneOptedOut(normalized)) { "العميل ألغى الاشتراك في الرسائل" }
            val customer = customers.findByPhone(normalized) ?: error("الرقم غير مسجل كعميل؛ أضف العميل أولاً")
            val drafts = smsWriter.createThreeMessages(customer, salesAdminStore.assistantContext())
            val id = customers.createCustomerSmsSequence(customer.id.orEmpty(), firstAt, drafts[0], drafts[1], drafts[2])
            check(customers.activateCustomerSmsSequence(id)) { "تعذر تفعيل موعد الرسالة الأولى" }
            "تم إنشاء الرسائل الثلاث وحفظها للعميل ${customer.name}، وجدولة الأولى تلقائياً.\nالمعرّف: $id\n1) ${drafts[0]}\n2) ${drafts[1]}\n3) ${drafts[2]}\nيمكن تعديل أي رسالة/موعد قبل إرسالها عبر: /sms_sequence_edit $id | المرحلة 1 أو 2 أو 3 | YYYY-MM-DD HH:mm | النص"
        }.getOrElse { "تعذر إعداد رسائل العميل: ${it.message ?: it.javaClass.simpleName}" })
    }

    /** Generate and schedule individualized three-message sequences for every customer in a group. */
    fun prepareCustomerSmsSequences(targetGroup: String, firstAt: Long, callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            require(settings.geminiApiKey.isNotBlank()) { "مفتاح Gemini API غير مضبوط" }
            require(firstAt > System.currentTimeMillis()) { "موعد الرسالة الأولى يجب أن يكون في المستقبل" }
            val targets = customers.smsSequenceCustomers(targetGroup)
            require(targets.isNotEmpty()) { "لا يوجد عملاء في المجموعة المحددة" }
            var scheduled = 0
            var skipped = 0
            val failures = mutableListOf<String>()
            targets.forEach { customer ->
                try {
                    if (customers.isPhoneOptedOut(customer.phone)) {
                        skipped++
                    } else {
                        val drafts = smsWriter.createThreeMessages(customer, salesAdminStore.assistantContext())
                        val id = customers.createCustomerSmsSequence(customer.id.orEmpty(), firstAt, drafts[0], drafts[1], drafts[2])
                        if (customers.activateCustomerSmsSequence(id)) scheduled++
                        else failures += "${customer.name.ifBlank { customer.phone }}: تعذر تفعيل الجدولة"
                    }
                } catch (e: Exception) {
                    failures += "${customer.name.ifBlank { customer.phone }}: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            buildString {
                append("اكتمل إعداد تسلسلات الرسائل: جُدولت الأولى لـ$scheduled عميل، وتُرك $skipped بسبب إلغاء الاشتراك.")
                if (failures.isNotEmpty()) append("\nتعذر إعداد ${failures.size}: ${failures.take(8).joinToString("؛ ")}")
                append("\nالاستهداف: ${targetGroup.ifBlank { "all" }}. الثانية والثالثة تُجدولان تلقائياً بعد إرسال المرحلة السابقة.")
            }
        }.getOrElse { "تعذر إعداد رسائل المجموعة: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun confirmCustomerSmsSequence(id: String, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching { customers.activateCustomerSmsSequence(id) }
            .fold({ if (it) "تم تفعيل التسلسل؛ الرسالة الأولى مجدولة، والثانية بعد 7 أيام على الأقل من إرسال الأولى، والثالثة بعد 7 أيام على الأقل من الثانية." else "لم يتم التفعيل؛ تحقق من المعرّف أو حالة العميل." },
                { "تعذر التفعيل: ${it.message ?: it.javaClass.simpleName}" }))
    }
    fun listCustomerSmsSequences(callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            customers.listCustomerSmsSequences().joinToString("\n") { sequence ->
                val local = java.time.Instant.ofEpochMilli(sequence.long("firstAt")).atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                "${sequence.id} | ${sequence.text("phone")} | ${sequence.text("status")} | الأولى: $local"
            }.ifBlank { "لا توجد تسلسلات رسائل للعملاء." }
        }.getOrElse { "تعذر قراءة تسلسلات الرسائل: ${it.javaClass.simpleName}" })
    }
    fun editCustomerSmsSequence(id: String, stage: Int, runAt: Long, message: String, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching { customers.updateCustomerSmsSequence(id, stage, runAt, message) }
            .fold({ if (it) "تم حفظ تعديل الرسالة $stage وموعدها." else "لم يتم التعديل؛ تحقق من المعرّف والحالة." },
                { "تعذر التعديل: ${it.message ?: it.javaClass.simpleName}" }))
    }
    fun listCampaigns(callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            customers.listCampaigns().joinToString("\\n\\n") { item ->
                val whenAt = ScheduleCommandParser.displayTime(item.startAt)
                "الحملة: ${item.name} | ${item.status}\\nID: ${item.id}\\nالاستهداف: ${item.targetGroup.ifBlank { "all" }} | القناة: ${item.channel} | البداية: $whenAt\\nالعملاء: ${item.targetCount} | نشط: ${item.activeCount} | مهتمون: ${item.interestedCount} | إلغاء اشتراك: ${item.optedOutCount}"
            }.ifBlank { "لا توجد حملات محفوظة." }
        }.getOrElse { "تعذر تحميل الحملات: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun cancelCampaign(id: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.cancelCampaign(id.trim()) }.fold(
            { if (it) "تم إيقاف الحملة وإلغاء مهامها المجدولة غير المنفذة." else "لم يتم العثور على الحملة." },
            { "تعذر إيقاف الحملة: ${it.message ?: it.javaClass.simpleName}" },
        ))
    }
    fun createSalesQuoteDraft(draft: SalesQuoteDraft, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.createSalesQuoteDraft(draft) }.fold(
            { "تم حفظ مسودة عرض السعر $it. لم يتم إرسالها أو اعتمادها." },
            { "تعذر حفظ مسودة العرض: ${it.message ?: it.javaClass.simpleName}" },
        ))
    }
    fun listSalesQuoteDrafts(callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            customers.listSalesQuoteDrafts().joinToString("\\n\\n") { d ->
                "رقم العرض: ${d.text("number")} | الحالة: ${d.text("status")}\\nالعميل: ${d.text("customerName")} | ${d.text("company")} | ${d.text("customerPhone")}\\nالبند: ${d.text("product")} | الكمية: ${d.text("quantity")} ${d.text("unit")}\\nسعر الوحدة: ${d.text("unitPrice")} ${d.text("currency")} | الإجمالي: ${d.text("total")} ${d.text("currency")} | الصلاحية: ${d.int("validityDays")} يوم\\nملاحظات: ${d.text("notes")}"
            }.ifBlank { "لا توجد مسودات عروض أسعار." }
        }.getOrElse { "تعذر تحميل عروض الأسعار: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun loadSalesAdminLeads(callback: (String) -> Unit) = worker.execute {
        callback(salesAdminLeadsReport())
    }
    fun createCampaign(campaign: Campaign, callback: (String) -> Unit = {}) = worker.execute {
        callback(runCatching { customers.createCampaign(campaign) }.getOrElse { "خطأ إنشاء الحملة: ${it.javaClass.simpleName}" })
    }
    fun followUp(phone: String, nextCallAt: Long?, nextSmsAt: Long?, note: String, callback: (String) -> Unit = {}) = worker.execute {
        val cc = customers.latestCampaignCustomer(phone)
        callback(if (cc == null) "لم أعثر على عضوية حملة لهذا الرقم." else if (customers.scheduleFollowUp(cc, nextCallAt, nextSmsAt, note)) "تم حفظ متابعة العميل." else "تعذر حفظ المتابعة؛ قد يكون العميل في الإدارة أو ألغى الاشتراك.")
    }
    fun markInterested(phone: String, note: String, callback: (String) -> Unit = {}) = worker.execute {
        val cc = customers.latestCampaignCustomer(phone)
        if (cc == null) callback("لم أعثر على عضوية حملة لهذا الرقم.") else { customers.setCampaignDecision(cc, "interested", note); callback("تم تحويل العميل إلى مجموعة المهتمين وإيقاف تذكيراته.") }
    }
    fun pauseCustomer(phone: String, reason: String, callback: (String) -> Unit = {}) = worker.execute {
        val cc = customers.latestCampaignCustomer(phone)
        if (cc == null) callback("لم أعثر على عضوية حملة لهذا الرقم.") else { customers.setCampaignDecision(cc, "paused", reason); callback("تم إيقاف تذكيرات العميل.") }
    }
    fun resumeCustomer(phone: String, callAt: Long, smsAt: Long?, note: String, callback: (String) -> Unit = {}) = worker.execute {
        val cc = customers.latestCampaignCustomer(phone)
        callback(if (cc == null) "لم أعثر على عضوية حملة لهذا الرقم." else if (customers.scheduleFollowUp(cc, callAt, smsAt, note)) "تم استئناف العميل بموعد صريح." else "تعذر استئناف العميل.")
    }
    fun searchCustomers(query: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            customers.search(query, 5).joinToString("\n") {
                "${it.reference} | ${it.name} | ${it.role} | ${it.company} | ${it.phone} | شخصي: ${it.personalEmail.ifBlank { "—" }} | مهني: ${it.workEmail.ifBlank { "—" }} | WhatsApp: ${if (it.phoneHasWhatsApp) "مرتبط" else "غير مرتبط"} | موافقات البريد/WA: ${if (it.emailContactConsent) "نعم" else "لا"}/${if (it.whatsappContactConsent) "نعم" else "لا"}"
            }
        }.getOrElse { "خطأ البحث: ${it.javaClass.simpleName}" }.ifBlank { "لا توجد نتائج" })
    }
    fun filterCustomers(field: CustomerFilterField, value: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            val matches = customers.filterCustomers(field, value, 100)
            val rows = matches.take(30).joinToString("\n") { "${it.reference} | ${it.company} | ${it.role} | ${it.name} | ${it.phone}" }
            "الفلتر: ${if (field == CustomerFilterField.COMPANY) "الشركة" else "الوظيفة"} تحتوي «${value.trim()}»\nالنتائج: ${matches.size}${if (matches.size > 30) " (أول 30)" else ""}\n$rows".take(3900)
        }.getOrElse { "تعذر فلترة العملاء: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun createGroupFromFilter(field: CustomerFilterField, value: String, groupName: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching {
            val members = customers.addGroupFromFilter(field, value, groupName)
            if (members.isEmpty()) "لم يُنشأ أي تغيير؛ لا توجد نتائج مطابقة للفلتر."
            else {
                val rows = members.take(12).joinToString("\n") { "${it.reference} | ${it.name} | ${it.company} | ${it.role}" }
                "أُضيف ${members.size} عميلاً إلى المجموعة «${groupName.trim()}» دون حذف مجموعاتهم السابقة.\nالترتيب: الشركة ثم الوظيفة ثم الاسم.\n$rows${if (members.size > 12) "\n… و${members.size - 12} آخرون" else ""}"
            }
        }.getOrElse { "تعذر إنشاء المجموعة: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun listCustomerGroups(callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.listCustomerGroups().joinToString("\n") { "${it.name} | ${it.memberCount} عميل" } }
            .getOrElse { "تعذر قراءة المجموعات: ${it.message ?: it.javaClass.simpleName}" }.ifBlank { "لا توجد مجموعات للعملاء." })
    }
    fun scheduleGroupCalls(group: String, runAt: Long, note: String, recurrence: String, recurrenceUntil: Long?, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.scheduleGroupCalls(group, runAt, note, recurrence, recurrenceUntil) }
            .fold({ batch -> "جُدول ${batch.targetCount} اتصالاً للمجموعة «$group» بالترتيب، وبين كل عميل دقيقة. تخطّي ${batch.skippedOptOut} لإلغاء التواصل.\nدفعة الإلغاء: ${batch.id}\nالتكرار: ${ScheduleCommandParser.recurrenceDescription(recurrence, recurrenceUntil)}" },
                { "تعذر جدولة اتصالات المجموعة: ${it.message ?: it.javaClass.simpleName}" }))
    }
    fun scheduleGroupSms(group: String, runAt: Long, message: String, recurrence: String, recurrenceUntil: Long?, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.scheduleGroupSms(group, runAt, message, recurrence, recurrenceUntil) }
            .fold({ batch -> "جُدول ${batch.targetCount} رسالة SMS للمجموعة «$group» بالترتيب، وبين كل عميل دقيقة. تخطّي ${batch.skippedOptOut} لإلغاء التواصل.\nدفعة الإلغاء: ${batch.id}\nالتكرار: ${ScheduleCommandParser.recurrenceDescription(recurrence, recurrenceUntil)}" },
                { "تعذر جدولة رسائل المجموعة: ${it.message ?: it.javaClass.simpleName}" }))
    }
    fun cancelGroupSchedules(batchId: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.cancelGroupSchedules(batchId.trim()) }.fold(
            { "تم إلغاء $it موعداً معلّقاً في الدفعة ${batchId.trim()}؛ وأُوقف تكرار المهام الجاري تنفيذها." },
            { "تعذر إلغاء دفعة المجموعة: ${it.message ?: it.javaClass.simpleName}" },
        ))
    }
    fun saveCallSchedule(schedule: CallSchedule, callback: (String) -> Unit) = worker.execute { callback(runCatching { customers.saveSchedule(schedule) }.getOrElse { "خطأ جدولة الاتصال: ${it.javaClass.simpleName}" }) }
    fun saveManualCallSchedule(
        customerId: String,
        phone: String,
        runAt: Long,
        note: String,
        recurrence: String = "none",
        recurrenceUntil: Long? = null,
        callback: (String) -> Unit,
    ) = worker.execute {
        callback(runCatching {
            require(customerId.isNotBlank()) { "معرّف العميل مطلوب" }
            require(runAt > System.currentTimeMillis()) { "وقت الاتصال يجب أن يكون في المستقبل" }
            val repeat = ScheduleCommandParser.recurrence(recurrence) ?: error("التكرار غير معروف؛ استخدم مرة أو يومي أو أسبوعي أو شهري")
            require(recurrenceUntil == null || repeat != "none") { "حدد تكراراً قبل إدخال تاريخ الانتهاء" }
            require(recurrenceUntil == null || recurrenceUntil > runAt) { "تاريخ الانتهاء يجب أن يكون بعد أول موعد" }
            val normalized = PhoneNumberNormalizer.normalizeYemen(phone)
            val customer = customers.findById(customerId) ?: error("العميل غير موجود: $customerId")
            require(customer.phone == normalized) { "الرقم لا يطابق رقم العميل في قاعدة البيانات" }
            val id = customers.saveSchedule(CallSchedule(
                customerId = customer.id.orEmpty(), phone = normalized, runAt = runAt,
                note = note.trim().take(1000),
                recurrence = repeat, recurrenceUntil = recurrenceUntil,
                idempotencyKey = ScheduleCommandParser.manualCallKey(customer.id.orEmpty(), normalized, runAt, note, repeat, recurrenceUntil),
            ))
            val recurrenceText = if (repeat == "none") "مرة واحدة" else "${ScheduleCommandParser.recurrenceLabel(repeat)}${recurrenceUntil?.let { " حتى ${ScheduleCommandParser.displayTime(it)}" } ?: " حتى الإلغاء"}"
            "تم حفظ موعد الاتصال $id للعميل ${customer.name.ifBlank { customer.id.orEmpty() }} في ${ScheduleCommandParser.displayTime(runAt)}. التكرار: $recurrenceText. سيُنفذ تلقائياً عند تشغيل البوابة."
        }.getOrElse { "تعذر حفظ موعد الاتصال: ${it.message ?: it.javaClass.simpleName}" })
    }
    fun cancelCallSchedule(id: String, callback: (Boolean) -> Unit) = worker.execute { callback(runCatching { customers.cancelCallSchedule(id.trim()) }.getOrDefault(false)) }
    fun editCallSchedule(id: String, runAt: Long, note: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.editCallSchedule(id.trim(), runAt, note) }.fold(
            onSuccess = { if (it) "تم تعديل موعد الاتصال $id إلى ${ScheduleCommandParser.displayTime(runAt)}." else "تعذر تعديل الموعد؛ تأكد من المعرف وأن حالته pending وليست قيد التنفيذ." },
            onFailure = { "تعذر تعديل موعد الاتصال: ${it.message ?: it.javaClass.simpleName}" },
        ))
    }
    fun scheduleReconciliationItems(limit: Int = 8): List<ScheduleReconciliationItem> =
        runCatching { customers.listSchedulesNeedingReconciliation(limit.coerceIn(1, 20)) }.getOrDefault(emptyList())

    internal fun resolveScheduleReconciliation(
        type: ScheduleType,
        scheduleId: String,
        decision: ScheduleReconciliationPolicy.Decision,
        callback: (String) -> Unit,
    ) = worker.execute {
        callback(runCatching { customers.resolveScheduleReconciliation(type, scheduleId, decision) }
            .fold({ if (it) "تم تحديث حالة المهمة وتسجيل دليل المراجعة." else "لم تعد المهمة موجودة؛ لم يتغير شيء." },
                { "تعذرت المصالحة: ${it.message ?: it.javaClass.simpleName}" }))
    }

    /** Read-only report for schedules quarantined after an unknown external outcome. */
    fun scheduleReconciliationReport(): String = runCatching {
        val items = customers.listSchedulesNeedingReconciliation(8)
        if (items.isEmpty()) return@runCatching "لا توجد مهام تحتاج إلى مصالحة. لا توجد اتصالات أو رسائل معلقة بنتيجة مجهولة."
        val formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val lines = items.joinToString("\n\n") { item ->
            val kind = if (item.type == ScheduleType.CALL) "اتصال" else "SMS"
            val at = runCatching {
                java.time.Instant.ofEpochMilli(item.runAt).atZone(java.time.ZoneId.systemDefault()).format(formatter)
            }.getOrDefault("غير محدد")
            val phone = TelegramSimCall.maskNumber(item.phone)
            "النوع: $kind | ID: ${item.id}\nالرقم: $phone | الموعد: $at | المحاولات: ${item.attempts}\nالسبب: ${item.error.ifBlank { "لا يوجد وصف محفوظ" }.take(180)}"
        }
        "⚠️ مهام تحتاج مراجعة بشرية (${items.size} معروضة):\n\n$lines\n\nهذه القائمة للعرض فقط. لا تُعاد أي مهمة تلقائياً عند عودة الاتصال."
    }.getOrElse { "تعذر قراءة مهام المصالحة: ${it.javaClass.simpleName}" }
    fun salesAdminLeadsReport(): String = runCatching { customers.salesAdminLeadsReport() }.getOrElse { "تعذر تحميل طلبات الإدارة: ${it.javaClass.simpleName}" }
    internal fun consentCenterSnapshot(): ConsentCenterSnapshot = customers.consentCenterSnapshot()
    internal fun liveCallSnapshot(): LiveCallSnapshot? = runCatching { gemini.liveCallSnapshot() }.getOrNull()

    /** Ends the live AI call using the same path as a spoken hang-up request. */
    fun requestLiveCallHangup() = worker.execute {
        AppLog.i("live monitor: operator requested hangup")
        runCatching { gemini.onHangupRequested?.invoke() }
    }

    /** Asks the existing handoff path to transfer the live call to the configured employee phone. */
    fun requestLiveCallHandoff(callback: (Boolean) -> Unit) = worker.execute {
        AppLog.i("live monitor: operator requested handoff")
        callback(runCatching { gemini.onHandoffRequested?.invoke() == true }.getOrDefault(false))
    }

    /** Read-only merged timeline of sensitive operations (reconciliation decisions and consent changes). */
    internal fun auditTimeline(limit: Int = 100): List<AuditRow> {
        val reconciliation = AuditTimeline.fromReconciliation(customers.listRecentScheduleReconciliationAudit(limit))
        val consent = AuditTimeline.fromConsent(customers.consentCenterSnapshot().events)
        return AuditTimeline.merge(reconciliation, consent, limit = limit)
    }
    internal fun scheduleBoard(): List<ScheduleItem> {
        val (calls, sms) = customers.scheduleBoardData()
        return SchedulesBoardModel.build(calls, sms, customers.allCustomers(), System.currentTimeMillis(), java.time.ZoneId.systemDefault())
    }

    private val whatsappTestLog by lazy { WhatsAppTestLog(app) }

    /** Sends one approved-template message to the owner's own number. Never touches customer records or consent state. */
    fun sendWhatsAppTest(recipient: String, templateName: String, callback: (String) -> Unit) {
        outreachWorker.execute {
            val message = runCatching {
                val current = settings
                if (current.whatsappAccessToken.isBlank() || current.whatsappPhoneNumberId.isBlank())
                    return@runCatching "أدخل Phone Number ID والرمز في الإعدادات أولاً."
                val now = System.currentTimeMillis()
                when (val decision = WhatsAppTestPolicy.decide(recipient, allCustomers().map { it.phone }, whatsappTestLog.times(), now)) {
                    is WhatsAppTestDecision.Blocked -> decision.reason
                    is WhatsAppTestDecision.Allowed -> {
                        whatsappTestLog.record(now) // count the attempt before sending so retries cannot bypass the limit
                        val submission = WhatsAppCloudApiClient(current.whatsappAccessToken.trim(), current.whatsappPhoneNumberId.trim(), current.whatsappGraphVersion.trim())
                            .sendApprovedTemplate(decision.recipientDigits, templateName.trim(), current.whatsappTemplateLanguage.trim(), listOf("اختبار", "رسالة تجريبية من Voicx"))
                        "قبلت Meta الطلب (معرّف الرسالة: ${submission.messageId ?: "غير متاح"}). القبول لا يعني التسليم؛ تحقق من وصولها على هاتفك."
                    }
                }
            }.getOrElse { "فشل الإرسال التجريبي: ${it.message?.take(200) ?: it.javaClass.simpleName}" }
            callback(message)
        }
    }

    internal fun allCustomers(): List<VoicxCustomer> = customers.allCustomers()
    internal fun reportDatasets(): List<ReportDataset> = customers.reportDatasets()
    internal fun reportCampaigns(): List<Pair<String, String>> = customers.reportCampaigns()
    internal val reportScheduleState by lazy { ReportScheduleState(app) }

    /** Sends the daily/weekly/monthly reports that became due. Failures never break the worker loop. */
    private fun runAutomaticReports() = runCatching {
        val state = reportScheduleState
        if (!state.enabled()) return@runCatching
        val zone = java.time.ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val datasets = reportDatasets()
        ReportSchedulePolicy.due(now, zone, state.lastSent()).forEach { due ->
            if (due.action == ReportAction.SEND) {
                val title = when (due.period) {
                    ReportPeriod.DAY -> "التقرير اليومي"
                    ReportPeriod.WEEK -> "التقرير الأسبوعي"
                    ReportPeriod.MONTH -> "التقرير الشهري"
                }
                val previous = ReportPeriods.before(due.period, due.range, zone)
                val sink = onAdminAlert ?: return@forEach // keep it pending until Telegram is connected
                sink(ReportsEngine.summaryText(title, datasets, due.range, previous, zone))
            }
            state.mark(due.period, due.range.startMs)
        }
    }.onFailure { AppLog.w("automatic report failed", it) }

    fun sendReportNow(period: ReportPeriod): Boolean {
        val sink = onAdminAlert ?: return false
        val zone = java.time.ZoneId.systemDefault()
        val range = ReportPeriods.current(period, System.currentTimeMillis(), zone)
        val previous = ReportPeriods.before(period, range, zone)
        sink(ReportsEngine.summaryText("تقرير ${period.label}", reportDatasets(), range, previous, zone))
        return true
    }
    fun contactConsentAuditReport(): String = runCatching { customers.contactConsentAuditReport() }
        .getOrElse { "تعذر تحميل سجل الموافقات: ${it.javaClass.simpleName}" }
    fun listCallSchedules(callback: (String) -> Unit) = worker.execute { callback(runCatching { customers.listSchedules().joinToString("\n") { "${it.id} | ${it.phone} | ${ScheduleCommandParser.displayTime(it.runAt)} | ${it.status} | التكرار: ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)} | ${ScheduleCommandParser.compactScheduleText(it.note)}" } }.getOrElse { "خطأ قراءة الجدولة: ${it.message ?: it.javaClass.simpleName}" }.ifBlank { "لا توجد مواعيد" }) }
    fun listAllSchedules(callback: (String) -> Unit) = worker.execute { callback(runCatching {
        val calls = customers.listSchedules(50).joinToString("\n") { "اتصال | ${it.id} | ${it.phone} | ${ScheduleCommandParser.displayTime(it.runAt)} | ${it.status} | التكرار: ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)} | ${ScheduleCommandParser.compactScheduleText(it.note)}" }
        val sms = customers.listSmsSchedules(50).joinToString("\n") { "SMS | ${it.id} | ${it.phone} | ${ScheduleCommandParser.displayTime(it.runAt)} | ${it.status} | التكرار: ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)} | ${ScheduleCommandParser.compactScheduleText(it.note)} | ${ScheduleCommandParser.compactScheduleText(it.message, 80)}" }
        listOf(calls, sms).filter(String::isNotBlank).joinToString("\n").ifBlank { "لا توجد مواعيد مجدولة" }
    }.getOrElse { "خطأ قراءة الجدولة: ${it.message ?: it.javaClass.simpleName}" }) }
    fun saveSmsSchedule(schedule: SmsSchedule, callback: (String) -> Unit) = worker.execute { callback(runCatching { customers.saveSmsSchedule(schedule) }.getOrElse { "خطأ جدولة SMS: ${it.javaClass.simpleName}" }) }
    fun cancelSmsSchedule(id: String, callback: (Boolean) -> Unit) = worker.execute { callback(runCatching { customers.cancelSmsSchedule(id.trim()) }.getOrDefault(false)) }
    fun editSmsSchedule(id: String, runAt: Long, message: String, note: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { customers.editSmsSchedule(id.trim(), runAt, message, note) }.fold(
            onSuccess = { if (it) "تم تعديل موعد SMS $id إلى ${ScheduleCommandParser.displayTime(runAt)}." else "تعذر تعديل SMS؛ تأكد من المعرف وأن حالته queued وليست قيد التنفيذ." },
            onFailure = { "تعذر تعديل موعد SMS: ${it.message ?: it.javaClass.simpleName}" },
        ))
    }
    fun listSmsSchedules(callback: (String) -> Unit) = worker.execute { callback(runCatching { customers.listSmsSchedules().joinToString("\n") { "${it.id} | ${it.phone} | ${ScheduleCommandParser.displayTime(it.runAt)} | ${it.status} | التكرار: ${ScheduleCommandParser.recurrenceDescription(it.recurrence, it.recurrenceUntil)} | ${ScheduleCommandParser.compactScheduleText(it.note)} | ${ScheduleCommandParser.compactScheduleText(it.message, 80)}" } }.getOrElse { "خطأ قراءة جدولة SMS: ${it.message ?: it.javaClass.simpleName}" }.ifBlank { "لا توجد رسائل مجدولة" }) }
    fun sendSms(phone: String, message: String, callback: (String) -> Unit) = worker.execute {
        callback(runCatching { PhoneNumberNormalizer.normalizeYemen(phone) }.fold({ normalized ->
            val customer = runCatching { customers.findByPhone(normalized) }.getOrNull()
            val optedOut = runCatching { customers.isChannelOptedOut(normalized, "sms") }.getOrDefault(true)
            if (optedOut) "مرفوض: العميل ألغى الاشتراك وطلب عدم التواصل."
            else if (!CustomerSmsConsentPolicy.canSend(customer, customer?.id?.let { runCatching { customers.hasCurrentConsent(it, "sms") }.getOrDefault(false) } ?: false, optedOut = false, campaignBlocked = false)) "مرفوض: لا توجد موافقة صريحة موثقة على رسائل SMS التسويقية."
            else SmsApiClient(settings.smsApiKey).send(normalized, message).fold({
                customers.recordOutgoingSms(normalized, message)
                it
            }, { "فشل SMS: ${it.message ?: it.javaClass.simpleName}" })
        }, { "فشل SMS: ${it.message}" }))
    }
    fun updateSmsApiKey(key: String, callback: (String) -> Unit = {}) = worker.execute {
        val cleanKey = key.trim()
        runCatching {
            val updated = settings.copy(smsApiKey = cleanKey)
            settingsStore.save(updated)
            _settings.value = updated
        }.onSuccess {
            callback(if (cleanKey.isBlank()) "تم مسح مفتاح SMS المحفوظ." else "تم حفظ مفتاح SMS مشفراً على الجهاز.")
        }.onFailure {
            callback("تعذر حفظ إعداد SMS: ${it.javaClass.simpleName}")
        }
    }

    /** Starts an authenticated Telegram-originated SIM call and bridges it to the registered SIP phone. */
    fun startTelegramSimCall(rawNumber: String, notify: (String) -> Unit) = worker.execute {
        val number = runCatching { PhoneNumberNormalizer.normalizeYemen(rawNumber) }.getOrElse {
            notify("رقم جوال يمني غير صالح. مثال: /simcall 730501035")
            return@execute
        }
        val h = _health.value
        val sipEndpoint = sip
        when {
            telegramSimCall != null || gemini.hasActiveCall() -> notify("هناك مكالمة نشطة بالفعل. أنهِها قبل بدء اتصال آخر.")
            !gatewayEnabled || !h.takeover -> notify("البوابة متوقفة؛ فعّلها أولاً قبل إجراء اتصال SIM.")
            !cellular.status.ready || !cellular.hasReadySim() || !h.callAccessReady || !h.audioReady -> notify("اتصال SIM/SIP غير جاهز: تحقق من الشريحة والصلاحيات وShizuku والصوت.")
            sipEndpoint == null || !sipEndpoint.status.ready -> notify("لا يوجد هاتف SIP مسجّل وجاهز لاستقبال المكالمة.")
            cellular.hasCalls || h.session != null -> notify("خط SIM مشغول بمكالمة أخرى.")
            cellular.isEmergencyNumber(number) -> notify("مرفوض: لا يمكن بدء مكالمة طوارئ عبر هذا الأمر.")
            else -> {
                val prefixes = settings.allowedPrefixes.split(',').map(String::trim).filter(String::isNotEmpty)
                val digitsOnly = number.filter(Char::isDigit)
                if (prefixes.isNotEmpty() && prefixes.none { prefix ->
                        val normalized = prefix.filter { it.isDigit() || it == '+' }
                        normalized.isNotBlank() && (number.startsWith(normalized) || digitsOnly.startsWith(normalized.filter(Char::isDigit)))
                    }) {
                    notify("الرقم مرفوض وفق قائمة بادئات الاتصال المسموح بها.")
                    return@execute
                }
                val sipTarget = settings.inboundTarget.ifBlank { settings.username.ifBlank { "phone" } }
                var callRef: TelegramSimCall? = null
                val call = TelegramSimCall(
                    cellular = cellular,
                    sip = sipEndpoint,
                    number = number,
                    sipTarget = sipTarget,
                    notify = notify,
                    batteryStatus = ::batteryStatus,
                    onFinished = { record -> worker.execute {
                        TelegramCallHistory(app).add(record)
                        if (telegramSimCall === callRef) telegramSimCall = null
                    } },
                )
                callRef = call
                telegramSimCall = call
                call.start()
            }
        }
    }

    /** Ends the one active SIM call, including either leg of its SIP bridge. */
    fun cancelTelegramSimCall(): Boolean {
        val active = telegramSimCall ?: return false
        active.cancel()
        return true
    }

    fun deleteTelegramCallRecord(id: String): Boolean = TelegramCallHistory(app).delete(id)

    @Suppress("DEPRECATION")
    private fun batteryStatus(): String {
        val intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0
        val levelText = if (percent >= 0) "$percent%" else "المستوى غير متاح"
        return "البطارية $levelText؛ ${if (charging) "قيد الشحن/موصول بالطاقة" else "غير موصولة بالشاحن"}"
    }

    /** Reports local call history, measured audio-path status, and battery state; carrier charges are not inferred. */
    fun telegramAccountReport(): String {
        val records = TelegramCallHistory(app).list(100)
        if (records.isEmpty()) return "لا توجد مكالمات SIM مسجلة حتى الآن."
        val answered = records.filter { it.answeredAtMs != null }
        val totalSeconds = answered.sumOf { it.durationSeconds }
        val lines = records.take(8).joinToString("\n") { record ->
            "#${record.id} ${TelegramSimCall.maskNumber(record.number)} · ${record.result} · ${TelegramSimCall.formatDuration(record.durationSeconds)}\n  الصوت: ${record.audioStatus.take(120)}\n  🔋 ${record.batteryStatus.take(60)}"
        }
        return "سجل مكالمات SIM: ${records.size} (آخر 8 أدناه)\nتم الرد: ${answered.size} · مجموع مدة SIM بعد الرد: ${TelegramSimCall.formatDuration(totalSeconds)}\n$lines\nلحذف سجل: /simcall_delete <id>\nلا تُستنتج رسوم المشغّل من هذا السجل."
    }

    fun applySettings(new: GatewaySettings) = worker.execute {
        require(new.audioMethod in 0..2 && new.callAccess in 0..2) { "unknown platform setting" }
        if (hasActiveWork()) {
            pendingSettings = new
            _health.update { it.copy(settingsPending = true) }
            AppLog.i("settings will apply after current calls end")
            return@execute
        }
        val old = settings
        settingsStore.save(new)
        _settings.value = new
        AppLog.i("settings saved ($new)")
        val platformOnly = old.copy(audioMethod = new.audioMethod, callAccess = new.callAccess,
            muteEarpiece = new.muteEarpiece, sipDebugLog = new.sipDebugLog,
            keepDefaultDialer = new.keepDefaultDialer) == new
        if (!platformOnly) { startSip(); rebuildBridge() }
        configureCallAccess()
        runSetup()
        updateReadiness()
    }

    /** pjsip info-level logging; takes effect immediately, persisted for the next start. */
    fun setSipDebugLog(on: Boolean) = worker.execute {
        settingsStore.save(settings.copy(sipDebugLog = on).also { _settings.value = it })
        AppLog.i("SIP debug log ${if (on) "on" else "off"}")
    }

    /** Read at each call's audio setup, so no restart is needed. */
    fun setMuteEarpiece(on: Boolean) = worker.execute {
        settingsStore.save(settings.copy(muteEarpiece = on).also { _settings.value = it })
        AppLog.i("earpiece mute ${if (on) "on" else "off"} (from next call)")
    }

    /** UI-only preference; never touches SIP or the bridge. */
    fun setUiLanguage(lang: String) = worker.execute {
        if (lang == settings.uiLanguage) return@execute
        settingsStore.save(settings.copy(uiLanguage = lang).also { _settings.value = it })
    }

    /** Changes the next switch-off, without touching the current call or any queued handoff. */
    fun setKeepDefaultDialer(on: Boolean) = worker.execute {
        settingsStore.save(settings.copy(keepDefaultDialer = on).also { _settings.value = it })
        pendingSettings = pendingSettings?.copy(keepDefaultDialer = on)
    }

    /** The master switch. Switching off mid-call waits for that call to end. */
    fun setTakeover(on: Boolean) = worker.execute {
        refreshRoleState()
        takeoverControl.request(on)
        attemptDialerChange()
        updateReadiness()
    }

    private fun applyTakeover() {
        val on = settings.takeover
        _health.update { it.copy(takeover = on, takeoverOffPending = false, takeoverOnPending = false) }
        configureCallAccess()
        if (on) startGateway() else stopGateway()
        // Withdraws or restores the Telecom companion override.
        runSetup()
        updateReadiness()
        AppLog.i(if (on) "call takeover ON" else "call takeover OFF")
    }

    fun setLoopbackTest(on: Boolean) = worker.execute {
        if (hasActiveWork()) { loopbackPending = on; _health.update { it.copy(settingsPending = true) }; return@execute }
        if (_health.value.loopbackTest == on) return@execute
        _health.update { it.copy(loopbackTest = on) }
        AppLog.i("loopback test ${if (on) "ON: inbound cellular calls are answered and echoed" else "OFF"}")
        rebuildBridge()
        updateReadiness()
    }

    fun restartSip() = worker.execute {
        if (hasActiveWork()) { restartPending = true; _health.update { it.copy(settingsPending = true) }; return@execute }
        startSip()
        rebuildBridge()
        updateReadiness()
    }

    private fun applyDeferredChanges() {
        if (hasActiveWork()) return
        takeoverControl.applyIfIdle()
        if (pendingDialerChange != null) attemptDialerChange()
        val queued = pendingSettings
        pendingSettings = null
        val restart = restartPending
        restartPending = false
        val loopback = loopbackPending
        loopbackPending = null
        val aiAutoAnswer = aiAutoAnswerPending
        aiAutoAnswerPending = null
        val voicemailChange = voicemailPending
        voicemailPending = null
        _health.update { it.copy(settingsPending = false) }
        if (queued != null) applySettings(queued.copy(takeover = settings.takeover))
        if (loopback != null) setLoopbackTest(loopback)
        if (aiAutoAnswer != null) applyAiAutoAnswer(aiAutoAnswer)
        if (voicemailChange != null) applyVoicemail(voicemailChange)
        if (restart) restartSip()
        configureCallAccess()
        updateReadiness()
        if (setupPending || queued != null || _health.value.privileged == null ||
            (_health.value.effectiveCallAccess == CallAccess.COMPANION && !_health.value.callAccessReady)) runSetup()
    }

    fun statusReport(): String {
        val h = _health.value
        return buildString {
            appendLine("takeover=${h.takeover} pendingOff=${h.takeoverOffPending} pendingOn=${h.takeoverOnPending} " +
                "keepDefaultDialer=${settings.keepDefaultDialer} muteEarpiece=${settings.muteEarpiece}")
            appendLine("shizuku=${h.shizuku} (${h.shizukuDetail})")
            appendLine("privileged=${h.privileged} ${h.privilegedDetail}")
            val directUriConfigured = runCatching { DirectSipTarget.parse(settings.directOutboundSipUri) }.isSuccess
            appendLine("sip=${h.sip.detail} ready=${h.sip.ready} selectedStack=${settings.sipStack.id} activeStack=${if (sip is SipUserAgent) "builtin" else "none"} " +
                "directOutbound=${settings.directOutboundSipEnabled} directUriConfigured=$directUriConfigured " +
                "legacyServerConfigured=${settings.server.isNotBlank()} sipConfigured=${settings.sipConfigured} " +
                "transport=${settings.sipTransport} srtp=${settings.srtp} debugLog=${settings.sipDebugLog}")
            appendLine("cellular=${cellular.status.detail} inCallServiceBound=${CellularEndpoint.isInCallServiceBound} " +
                "service=${CellularEndpoint.boundServiceDescription ?: "none"}")
            appendLine("sdk=${Build.VERSION.SDK_INT} callAccess=${settings.callAccess} effective=${h.effectiveCallAccess} " +
                "defaultDialer=${h.holdsDialer} audioMethod=${settings.audioMethod} audioReady=${h.audioReady}")
            appendLine("dialerChangePending=${h.dialerChangePending} running=${h.dialerChangeRunning} ${_dialerMessage.value}")
            appendLine("calls=${h.calls.summary} settingsPending=${h.settingsPending}")
            appendLine("loopback=${h.loopbackTest} session=${h.session}")
            shizuku.service?.let { appendLine("tap=${runCatching { it.audioStats() }.getOrDefault("?")}") }
        }
    }

    /** Save a matching customer's incoming SIM SMS before forwarding it to the SIP handset. */
    fun receiveSms(from: String?, text: String, receivedAt: Long) = smsInboundWorker.execute {
        runCatching { customers.recordIncomingSms(from, text, receivedAt) }
            .onFailure { AppLog.w("could not persist incoming customer SMS", it) }
        worker.execute {
            val s = sip
            if (s is SipUserAgent && s.sendMessage(from, text)) {
                AppLog.i("SMS forwarded to the registered phone")
            } else {
                AppLog.w("SMS not forwarded: no phone registered")
            }
        }
    }

    /** Forward an incoming cellular SMS to the registered phone (server mode) as a SIP MESSAGE. */
    fun forwardSms(from: String?, text: String) = worker.execute {
        val s = sip
        if (s is SipUserAgent && s.sendMessage(from, text)) {
            AppLog.i("SMS forwarded to the registered phone")
        } else {
            AppLog.w("SMS not forwarded: no phone registered")
        }
    }

    companion object {
        @Volatile private var instance: GatewayRuntime? = null

        internal fun newWorker() = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "gateway-runtime").apply { isDaemon = true }
        }.apply {
            removeOnCancelPolicy = true
            setKeepAliveTime(1, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

        fun get(context: Context): GatewayRuntime =
            instance ?: synchronized(this) { instance ?: GatewayRuntime(context).also { instance = it } }
    }
}
