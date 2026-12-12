package io.github.sparkcyf.voicesipagent.app.crm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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

@Composable
fun GeminiDraftDialog(
    contact: ContactEntity,
    dao: CrmDao,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("مسودة أولى — ${contact.name}") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("سيُرسل إلى Google الاسم والوظيفة والشركة وتعليمات الكتابة المحفوظة؛ لا يُرسل البريد أو الملاحظات. راجع المسودة وعدّلها قبل استخدامها.")
                OutlinedTextField(subject, { subject = it; saved = false }, Modifier.fillMaxWidth(), label = { Text("الموضوع") }, singleLine = true)
                OutlinedTextField(body, { body = it; saved = false }, Modifier.fillMaxWidth(), label = { Text("نص الرسالة") }, minLines = 6)
                if (message.isNotBlank()) Text(message)
                if (saved) Text("حُفظت المسودة محليًا ولم تُرسل.")
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    enabled = !busy && !saved,
                    onClick = {
                        val settings = SecureEmailSettings(context).load()
                        if (settings.geminiApiKey.isBlank()) {
                            message = "أضف Gemini API Key من إعداد مزود البريد أولًا."
                        } else {
                            busy = true
                            message = "جارٍ توليد المسودة…"
                            scope.launch {
                                val result = runCatching {
                                    GeminiDraftGenerator(settings.geminiApiKey, settings.geminiModel, settings.geminiInstructions)
                                        .generate(contact)
                                }
                                result.onSuccess { draft -> subject = draft.subject; body = draft.bodyText; message = "راجع النص وعدّله قبل الحفظ." }
                                    .onFailure { message = it.message ?: "تعذّر توليد المسودة." }
                                busy = false
                            }
                        }
                    },
                ) { Text(if (busy) "انتظر…" else "توليد باستخدام Gemini") }
                Button(
                    enabled = !busy && !saved && subject.isNotBlank() && body.isNotBlank(),
                    onClick = {
                        busy = true
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) { saveDraft(dao, contact, subject, body) }
                            }
                            result.onSuccess { ok ->
                                if (ok) { saved = true; message = "حُفظت المسودة محليًا ولم تُرسل." }
                                else message = "توجد رسالة أولى غير مسودة لهذه الجهة؛ لم يتم استبدالها."
                            }.onFailure { message = "تعذر حفظ المسودة: ${it.message ?: "خطأ غير معروف"}" }
                            busy = false
                        }
                    },
                ) { Text("حفظ كمسودة") }
                TextButton(onClick = { onDismiss(); onOpenSettings() }, enabled = !busy) { Text("إعداد Gemini API") }
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss, enabled = !busy) { Text("إغلاق") } },
    )
}

private suspend fun saveDraft(dao: CrmDao, contact: ContactEntity, subject: String, body: String): Boolean {
    val campaignName = "مسودات Gemini الفردية"
    val campaign = dao.findCampaignByName(campaignName) ?: run {
        val id = dao.saveCampaign(
            CampaignEntity(
                name = campaignName,
                subjectTemplate = "",
                htmlTemplate = "",
                status = CampaignStatus.DRAFT.name,
            ),
        )
        dao.getCampaign(id) ?: return false
    }
    val existing = dao.findMessage(campaign.id, contact.id, "FIRST")
    val html = plainTextToSafeHtml(body)
    if (existing != null) {
        if (existing.status != MessageStatus.DRAFT.name) return false
        return dao.updateDraftMessage(existing.id, subject.trim(), html, contact.email, System.currentTimeMillis()) == 1
    }
    val inserted = dao.insertMessageIfAbsent(
        EmailMessageEntity(
            campaignId = campaign.id,
            contactId = contact.id,
            stage = "FIRST",
            provider = "GEMINI_DRAFT",
            recipientEmail = contact.email,
            subject = subject.trim(),
            bodyHtml = html,
            status = MessageStatus.DRAFT.name,
        ),
    )
    if (inserted != -1L) return true
    val raced = dao.findMessage(campaign.id, contact.id, "FIRST") ?: return false
    return raced.status == MessageStatus.DRAFT.name &&
        dao.updateDraftMessage(raced.id, subject.trim(), html, contact.email, System.currentTimeMillis()) == 1
}
