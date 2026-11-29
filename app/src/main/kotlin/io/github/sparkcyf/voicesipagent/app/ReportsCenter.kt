package io.github.sparkcyf.voicesipagent.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

private enum class ExportFormat(val label: String, val mime: String, val ext: String) {
    CSV("CSV", "text/csv", "csv"),
    XLSX("Excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"),
    PDF("PDF", "application/pdf", "pdf"),
}

@Composable
internal fun ReportsCenterSection(rt: GatewayRuntime) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var period by remember { mutableStateOf(ReportPeriod.WEEK) }
    var datasetId by remember { mutableStateOf("calls") }
    var query by remember { mutableStateOf("") }
    var campaignId by remember { mutableStateOf("") }
    var detailFlag by remember { mutableStateOf<ReportMetricDef?>(null) }
    var status by remember { mutableStateOf("") }
    var autoEnabled by remember(refresh) { mutableStateOf(rt.reportScheduleState.enabled()) }
    var pendingFormat by remember { mutableStateOf(ExportFormat.CSV) }

    val data = remember(rt, refresh) { runCatching { rt.reportDatasets() to rt.reportCampaigns() }.getOrNull() }
    val datasets = data?.first.orEmpty()
    val campaigns = data?.second.orEmpty()
    val dataset = datasets.firstOrNull { it.id == datasetId } ?: datasets.firstOrNull()
    val zone = remember { ZoneId.systemDefault() }
    val now = remember(refresh, period) { System.currentTimeMillis() }
    val range = remember(period, now) { ReportPeriods.current(period, now, zone) }
    val previous = remember(period, now) { ReportPeriods.before(period, range, zone) }
    val filter = ReportFilter(query, campaignId)

    fun currentTable(flag: String? = null): ReportTable? = dataset?.let {
        ReportTables.of(it, ReportsEngine.rowsIn(it, range, filter, flag))
    }

    fun export(uri: Uri?, format: ExportFormat) {
        val table = currentTable()
        if (uri == null || table == null) { status = "تم إلغاء التصدير."; return }
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) {
                    val bytes = when (format) {
                        ExportFormat.CSV -> ReportCsv.encode(table)
                        ExportFormat.XLSX -> ReportXlsx.encode(table)
                        ExportFormat.PDF -> ReportPdf.encode(table, "${period.label} — ${table.rows.size} سجل")
                    }
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                        ?: error("تعذر فتح الملف للكتابة")
                }
                "تم التصدير (${format.label})."
            } catch (e: Exception) { "فشل التصدير: ${e.message ?: e.javaClass.simpleName}" }
        }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.CSV.mime)) { export(it, ExportFormat.CSV) }
    val xlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.XLSX.mime)) { export(it, ExportFormat.XLSX) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.PDF.mime)) { export(it, ExportFormat.PDF) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("تقارير وإحصائيات", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ReportPeriod.values().forEach { p ->
                FilterChip(selected = period == p, onClick = { period = p }, label = { Text(p.label) })
            }
        }
        if (datasets.isEmpty()) { Text("لا توجد بيانات"); return@Column }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            datasets.forEach { d ->
                FilterChip(selected = dataset?.id == d.id, onClick = { datasetId = d.id }, label = { Text(d.title) })
            }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("بحث بالعميل (الاسم أو الهاتف أو الشركة)") },
        )
        if (campaigns.isNotEmpty() && dataset != null && (dataset.id == "calls" || dataset.id == "campaigns")) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = campaignId.isBlank(), onClick = { campaignId = "" }, label = { Text("كل الحملات") })
                campaigns.forEach { (id, name) ->
                    FilterChip(selected = campaignId == id, onClick = { campaignId = id }, label = { Text(name) })
                }
            }
        }
        Text(
            "التصفية حسب الموظف غير متاحة: التطبيق لا يسجّل موظفاً لكل عملية (حساب local-device-user واحد).",
            style = MaterialTheme.typography.bodySmall,
        )
        if (dataset == null || ReportsEngine.hasNoData(dataset)) {
            Card(Modifier.fillMaxWidth()) { Text("لا توجد بيانات", Modifier.padding(16.dp)) }
        } else {
            ReportsEngine.evaluate(dataset, range, previous, filter).forEach { m ->
                Card(Modifier.fillMaxWidth().clickable { detailFlag = m.def }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(m.def.label, style = MaterialTheme.typography.titleSmall)
                        Text(m.current.toString(), style = MaterialTheme.typography.headlineSmall)
                        Text("مقارنة بالفترة السابقة: ${m.comparisonText()}", style = MaterialTheme.typography.bodySmall)
                        Text("اضغط لعرض التفاصيل", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pendingFormat = ExportFormat.PDF; pdf.launch("voicx_${dataset.id}.pdf") }) { Text("PDF") }
                Button(onClick = { pendingFormat = ExportFormat.XLSX; xlsx.launch("voicx_${dataset.id}.xlsx") }) { Text("Excel") }
                Button(onClick = { pendingFormat = ExportFormat.CSV; csv.launch("voicx_${dataset.id}.csv") }) { Text("CSV") }
            }
        }
        OutlinedButton(onClick = {
            status = if (rt.sendReportNow(period)) "أُرسل التقرير إلى Telegram." else "Telegram غير متصل؛ لم يُرسل التقرير."
        }) { Text("إرسال تقرير ${period.label} إلى Telegram الآن") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = autoEnabled, onCheckedChange = { rt.reportScheduleState.setEnabled(it); autoEnabled = it })
            Text("إرسال تلقائي: يومي وأسبوعي وشهري عبر Telegram (بعد الساعة ${ReportSchedulePolicy.SEND_HOUR} صباحاً)")
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { refresh++ }) { Text("تحديث الأرقام") }
    }

    val open = detailFlag
    if (open != null && dataset != null) {
        val rows = ReportsEngine.rowsIn(dataset, range, filter, open.flag)
        AlertDialog(
            onDismissRequest = { detailFlag = null },
            title = { Text("${open.label} (${rows.size})") },
            text = {
                Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (rows.isEmpty()) Text("لا توجد بيانات")
                    rows.take(100).forEach { r -> Text(r.cells.filter { it.isNotBlank() }.joinToString(" | "), style = MaterialTheme.typography.bodySmall) }
                    if (rows.size > 100) Text("يعرض أول 100 سجل؛ استخدم التصدير للقائمة الكاملة.", style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = { TextButton(onClick = { detailFlag = null }) { Text("إغلاق") } },
        )
    }
}
