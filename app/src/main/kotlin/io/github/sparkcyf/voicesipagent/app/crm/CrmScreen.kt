package io.github.sparkcyf.voicesipagent.app.crm

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CrmScreen(
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onOpenProviderSettings: () -> Unit,
    onOpenCampaigns: () -> Unit,
) {
    val context = LocalContext.current
    val dao = remember { CrmDatabase.get(context).crmDao() }
    val scope = rememberCoroutineScope()
    val contacts by remember(dao) { dao.observeContacts().flowOn(Dispatchers.IO) }.collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var onlyWithEmail by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var draftingContact by remember { mutableStateOf<ContactEntity?>(null) }
    var historyContact by remember { mutableStateOf<ContactEntity?>(null) }
    var reportText by remember { mutableStateOf("") }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "contacts.csv" } ?: "contacts.csv"
                    val report = context.contentResolver.openInputStream(uri)?.use { ContactImport.parse(it, name) }
                        ?: error("Could not open file")
                    var added = 0
                    report.contacts.forEach { row ->
                        val inserted = dao.addImportedContact(ContactEntity(
                            name = row.name, email = row.email, emailNormalized = normalizeEmail(row.email),
                            jobTitle = row.jobTitle, company = row.company,
                        ))
                        if (inserted) added++
                    }
                    "Imported $added of ${report.contacts.size} valid contacts. ${report.skippedRows.size} invalid-email rows skipped. ${report.errors.joinToString()}"
                }
            }.getOrElse { "Import failed: ${it.message ?: "unknown error"}" }
            reportText = result
        }
    }
    val visible = contacts.filter { c ->
        (!onlyWithEmail || (c.email.isNotBlank() && !c.optedOut)) &&
            (query.isBlank() || listOf(c.name, c.email, c.company, c.jobTitle).any { it.contains(query, true) })
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("العملاء / Contacts", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("العودة / Back") }
        }
        Text("قاعدة بيانات محلية على هذا الجهاز (Room)", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("بحث بالاسم أو البريد أو الشركة") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onlyWithEmail = !onlyWithEmail }) { Text(if (onlyWithEmail) "عرض الجميع" else "لديهم بريد فقط") }
            Button(onClick = { showAdd = true }) { Text("إضافة عميل") }
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("text/*", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) }) { Text("استيراد CSV / Excel") }
        }
        Text("${visible.size} عميل ظاهر من ${contacts.size}", style = MaterialTheme.typography.bodyMedium)
        if (reportText.isNotBlank()) Text(reportText, style = MaterialTheme.typography.bodySmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("الإرسال والحملات", style = MaterialTheme.typography.titleMedium)
                Text("تُرسل الحملات المجدولة عبر المزود المختار. يتوقف الإرسال عند فشل المصادقة أو الشبكة، وتُسجّل كل محاولة محليًا.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onOpenProviderSettings) { Text("إعداد مزود البريد: SMTP / Gmail API") }
                OutlinedButton(onClick = onOpenCampaigns) { Text("إنشاء الحملات وإدارتها") }
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(visible, key = { it.id }) { c ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleMedium)
                        Text(c.email.ifBlank { "لا يوجد بريد إلكتروني" })
                        if (c.jobTitle.isNotBlank() || c.company.isNotBlank()) Text(listOf(c.jobTitle, c.company).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        if (c.optedOut) Text("موقوف عن التواصل", color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { draftingContact = c }, enabled = c.email.isNotBlank() && !c.optedOut) {
                            Text("إنشاء مسودة مخصصة عبر Gemini")
                        }
                        OutlinedButton(onClick = { historyContact = c }) { Text("سجل الرسائل") }
                    }
                }
            }
        }
    }

    if (showAdd) AddContactDialog(
        onDismiss = { showAdd = false },
        onSave = { name, email, job, company ->
            scope.launch(Dispatchers.IO) {
                if (isValidEmail(email)) dao.addImportedContact(ContactEntity(
                    name = name.ifBlank { email.substringBefore('@') }, email = email.trim(), emailNormalized = normalizeEmail(email),
                    jobTitle = job.trim(), company = company.trim(),
                ))
            }
            showAdd = false
        },
    )
    draftingContact?.let { contact ->
        GeminiDraftDialog(
            contact = contact,
            dao = dao,
            onDismiss = { draftingContact = null },
            onOpenSettings = onOpenProviderSettings,
        )
    }
    historyContact?.let { contact ->
        ContactEmailHistoryDialog(contact = contact, dao = dao, onDismiss = { historyContact = null })
    }
}

@Composable
private fun ContactEmailHistoryDialog(contact: ContactEntity, dao: CrmDao, onDismiss: () -> Unit) {
    val messages by remember(dao, contact.id) { dao.observeContactMessages(contact.id).flowOn(Dispatchers.IO) }
        .collectAsState(initial = emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سجل رسائل ${contact.name}") },
        text = {
            if (messages.isEmpty()) {
                Text("لا توجد رسائل مسجلة لهذا العميل.")
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(messages, key = { it.id }) { message ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("${if (message.stage == "FIRST") "الرسالة الأولى" else "التذكير"} · ${messageStatusLabel(message.status)}", style = MaterialTheme.typography.titleSmall)
                                Text(message.subject, style = MaterialTheme.typography.bodyMedium)
                                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(message.createdAt)), style = MaterialTheme.typography.bodySmall)
                                message.error?.takeIf(String::isNotBlank)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

private fun messageStatusLabel(status: String): String = when (status) {
    MessageStatus.DRAFT.name -> "مسودة"
    MessageStatus.QUEUED.name -> "في قائمة الانتظار"
    MessageStatus.SENDING.name -> "جارٍ الإرسال"
    MessageStatus.SENT.name -> "أُرسلت إلى المزود"
    MessageStatus.DELIVERED.name -> "تم التسليم"
    MessageStatus.FAILED.name -> "فشل"
    MessageStatus.SKIPPED.name -> "تُخطّيت"
    MessageStatus.CANCELLED.name -> "أُلغيت"
    MessageStatus.OPENED.name -> "فُتحت (إذا سجّلها المزود)"
    MessageStatus.CLICKED.name -> "نُقر رابط (إذا سجّله المزود)"
    MessageStatus.BOUNCED.name -> "ارتداد"
    MessageStatus.REPLIED.name -> "رُد عليها"
    else -> status
}

@Composable
private fun AddContactDialog(onDismiss: () -> Unit, onSave: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var job by remember { mutableStateOf("") }
    var company by remember { mutableStateOf("") }
    val valid = isValidEmail(email)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة عميل") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("الاسم") }, singleLine = true)
                OutlinedTextField(email, { email = it }, label = { Text("البريد الإلكتروني") }, singleLine = true)
                OutlinedTextField(job, { job = it }, label = { Text("الوظيفة") }, singleLine = true)
                OutlinedTextField(company, { company = it }, label = { Text("الشركة") }, singleLine = true)
            }
        },
        confirmButton = { Button(onClick = { onSave(name, email, job, company) }, enabled = valid) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}
