package io.github.sparkcyf.voicesipagent.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val PHASE_FOUR_PAGES = setOf(
    PhaseOnePage.TELEGRAM,
    PhaseOnePage.REPORTS,
    PhaseOnePage.BACKUP,
    PhaseOnePage.DIAGNOSTICS,
)

@Composable
internal fun PhaseFourContent(rt: GatewayRuntime, page: PhaseOnePage) {
    when (page) {
        PhaseOnePage.TELEGRAM -> TelegramControlPage(rt)
        PhaseOnePage.REPORTS -> ReportsPage(rt)
        PhaseOnePage.BACKUP -> BackupPage(rt)
        PhaseOnePage.DIAGNOSTICS -> DiagnosticsPage(rt)
        else -> Unit
    }
}

@Composable
private fun TelegramControlPage(rt: GatewayRuntime) {
    val settings by rt.settingsFlow.collectAsState()
    var token by remember { mutableStateOf("") }
    var allowedUserId by remember(settings.telegramAllowedUserId) {
        mutableStateOf(settings.telegramAllowedUserId.takeIf { it > 0L }?.toString().orEmpty())
    }
    var status by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("التحكم عبر Telegram", style = MaterialTheme.typography.headlineSmall)
        Text(
            if (settings.telegramBotToken.isNotBlank()) "يوجد رمز بوت محفوظ. لا يُعرض الرمز لأسباب أمنية."
            else "لم يتم إعداد رمز بوت Telegram بعد.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("رمز البوت (مطلوب للحفظ والاختبار)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = allowedUserId,
            onValueChange = { value -> allowedUserId = value.filter(Char::isDigit) },
            label = { Text("معرّف حساب Telegram الرقمي المسموح") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                rt.updateTelegramBotSettings(token, allowedUserId)
                status = "تم إرسال إعدادات Telegram للحفظ. تحقق من الحالة بعد اكتمال العملية."
                token = ""
            },
            enabled = token.length >= 30 && Regex("^[0-9]+:[A-Za-z0-9_-]+$").matches(token) &&
                allowedUserId.toLongOrNull()?.let { it > 0L } == true,
        ) { Text("حفظ إعدادات Telegram") }
        OutlinedButton(
            onClick = {
                testing = true
                status = ""
                scope.launch {
                    status = try {
                        val result = withContext(Dispatchers.IO) {
                            TelegramBotClient(token.trim()).testConnection()
                        }
                        "نجح اختبار الاتصال: $result"
                    } catch (_: Exception) {
                        "فشل اختبار الاتصال. تحقق من الرمز والإنترنت."
                    } finally {
                        testing = false
                    }
                }
            },
            enabled = !testing && token.isNotBlank(),
        ) { Text(if (testing) "جارٍ اختبار الاتصال…" else "اختبار الرمز المدخل") }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        Text(
            "الأوامر تقبل فقط من معرّف الحساب المحدد وفي المحادثة الخاصة. لا تشارك رمز البوت مع أي شخص.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ReportsPage(rt: GatewayRuntime) {
    var refresh by remember { mutableStateOf(0) }
    val reports = remember(rt, refresh) {
        listOf(
            "حالة البوابة" to rt.statusReport(),
            "ملخص قاعدة البيانات" to rt.localDatabaseSummary(),
            "التشغيل التلقائي والمواعيد" to rt.automaticSchedulingReport(),
            "المهام التي تحتاج مراجعة" to rt.scheduleReconciliationReport(),
            "طلبات الإدارة" to rt.salesAdminLeadsReport(),
            "سجل موافقات التواصل وتغييراتها" to rt.contactConsentAuditReport(),
            "سجل مكالمات SIM" to rt.telegramAccountReport(),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReportsCenterSection(rt)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("تقارير النظام", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        reports.forEach { (title, body) ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(body.ifBlank { "لا توجد بيانات." }, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun BackupPage(rt: GatewayRuntime) {
    var status by remember { mutableStateOf("") }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var importing by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.sqlite3"),
    ) { uri: Uri? ->
        if (uri == null) status = "تم إلغاء التصدير."
        else rt.exportLocalDatabase(uri) { status = it }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) status = "تم إلغاء اختيار ملف النسخة الاحتياطية."
        else pendingImport = uri
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("النسخ الاحتياطي والاستعادة", style = MaterialTheme.typography.headlineSmall)
        Text(rt.localDatabaseStatus(), style = MaterialTheme.typography.bodySmall)
        Text(rt.localDatabaseSummary(), fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall)
        Button(onClick = { exportLauncher.launch("voicx_local_backup.db") }) {
            Text("تصدير نسخة SQLite")
        }
        OutlinedButton(onClick = {
            importLauncher.launch(arrayOf("application/vnd.sqlite3", "application/octet-stream", "*/*"))
        }, enabled = !importing) { Text("استيراد نسخة SQLite") }
        Text(
            "الاستيراد ينشئ نسخة محلية احتياطية قبل استبدال البيانات. ملف SQLite لا يتضمن أسرار Telegram أو Gemini أو SMS. أوقف العمليات الحساسة أثناء الاستيراد.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
    }
    pendingImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (!importing) pendingImport = null },
            title = { Text("تأكيد استعادة النسخة الاحتياطية") },
            text = { Text("سيتم إنشاء نسخة احتياطية محلية من قاعدة البيانات الحالية ثم استبدال بيانات التطبيق بمحتوى الملف المختار. أوقف الحملات والمهام الحساسة قبل المتابعة. لا يمكن التراجع عن الاستبدال من هذه الشاشة.") },
            confirmButton = {
                TextButton(
                    enabled = !importing,
                    onClick = {
                        importing = true
                        status = "جارٍ التحقق من النسخة واستعادة قاعدة البيانات…"
                        rt.importLocalDatabase(uri) { result ->
                            status = result
                            importing = false
                            pendingImport = null
                        }
                    },
                ) { Text(if (importing) "جارٍ الاستيراد…" else "تأكيد الاستعادة") }
            },
            dismissButton = {
                TextButton(enabled = !importing, onClick = { pendingImport = null }) { Text("إلغاء") }
            },
        )
    }
}

@Composable
private fun DiagnosticsPage(rt: GatewayRuntime) {
    val health by rt.health.collectAsState()
    var databaseTest by remember { mutableStateOf("") }
    var refreshedAt by remember { mutableStateOf(0) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("التشخيص", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refreshedAt++ }) { Text("تحديث") }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("حالة النظام", style = MaterialTheme.typography.titleMedium)
                Text("SIP: ${if (health.sip.ready) "جاهز" else "غير جاهز"}")
                Text("Shizuku: ${health.shizuku}")
                Text("الوصول إلى المكالمات: ${health.effectiveCallAccess}")
                Text("الصوت: ${if (health.audioReady) "جاهز" else "غير جاهز"}")
                Text(health.readinessDetail, style = MaterialTheme.typography.bodySmall)
                Text(health.privilegedDetail, style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(onClick = { rt.testLocalDatabase { databaseTest = it } }) {
            Text("اختبار قاعدة البيانات المحلية")
        }
        if (databaseTest.isNotBlank()) Text(databaseTest, style = MaterialTheme.typography.bodySmall)
        Text(rt.statusReport(), fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall)
        Text("تحديث العرض: $refreshedAt", style = MaterialTheme.typography.labelSmall)
    }
}
