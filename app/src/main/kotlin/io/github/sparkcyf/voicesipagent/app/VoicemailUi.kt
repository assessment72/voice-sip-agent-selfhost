package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun VoicemailSettingsSection(rt: GatewayRuntime) {
    val cur by rt.settingsFlow.collectAsState()
    val context = LocalContext.current
    var greeting by remember(cur.voicemailGreeting) { mutableStateOf(cur.voicemailGreeting) }
    var delay by remember(cur.voicemailAnswerDelaySeconds) { mutableStateOf(cur.voicemailAnswerDelaySeconds.toFloat()) }
    var menuEnabled by remember(cur.voicemailMenuEnabled) { mutableStateOf(cur.voicemailMenuEnabled) }
    var menuDigit by remember(cur.voicemailMenuDigit) { mutableStateOf(cur.voicemailMenuDigit) }
    var menuPrompt by remember(cur.voicemailMenuPrompt) { mutableStateOf(cur.voicemailMenuPrompt) }
    var result by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    var pendingDelete by remember { mutableStateOf<java.io.File?>(null) }
    val messages = remember(refresh) { VoicemailStore.list(context) }
    DisposableEffect(Unit) { onDispose { VoicemailPlayer.stop() } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("البريد الصوتي للمكالمات", "Call voicemail"), style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("الرد على المكالمات الواردة بالبريد الصوتي", "Answer incoming calls with voicemail"), Modifier.weight(1f))
                Switch(checked = cur.voicemailEnabled, onCheckedChange = { on -> rt.setVoicemail(on) { result = it } })
            }
            Text(
                t("يعمل عندما تكون البوابة مفعّلة. تشغيله يوقف رد Gemini الآلي. القائمة الصوتية أدناه تعمل عند تفعيل البريد الصوتي ويمكنها تحويل المتصل إلى موظف SIP المحدد.",
                    "Needs the gateway enabled. It turns Gemini auto-answer off. The voice menu below is active with voicemail and can transfer to the configured SIP employee."),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(t("الرد بعد ${delay.roundToInt()} ثانية", "Answer after ${delay.roundToInt()} s"))
            Slider(value = delay, onValueChange = { delay = it }, valueRange = 1f..30f)
            OutlinedTextField(greeting, { greeting = it }, label = { Text(t("نص رسالة الترحيب", "Greeting text")) },
                minLines = 3, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { rt.saveVoicemailSettings(greeting, delay.roundToInt()) { result = it } }) {
                    Text(t("حفظ وتجهيز الصوت", "Save and generate"))
                }
                OutlinedButton(
                    enabled = VoicemailStore.greetingFile(context).isFile,
                    onClick = { VoicemailPlayer.play(VoicemailStore.greetingFile(context)) },
                ) { Text(t("استماع", "Preview")) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("قائمة موحّدة: الضغط على رقم لتحويل المكالمة إلى موظف SIP", "Unified number: press a key to reach the SIP employee"), Modifier.weight(1f))
                Switch(checked = menuEnabled, onCheckedChange = { menuEnabled = it })
            }
            val employeeTarget = cur.humanHandoffTarget.trim().ifBlank { if (cur.serverMode) "employee" else "" }
            Text(
                if (employeeTarget.isBlank()) t("لم تُحدد وجهة موظف SIP. أضفها من إعدادات SIP قبل تفعيل القائمة.", "No SIP employee is configured. Add the target in SIP settings before enabling the menu.")
                else t("وجهة تحويل SIP الحالية: $employeeTarget", "Current SIP handoff target: $employeeTarget"),
                style = MaterialTheme.typography.bodySmall,
            )
            if (cur.serverMode) Text(
                t("وضع SIP المضمن يحوّل إلى الهاتف/السوفتفون الوحيد المسجل؛ استخدم وضع PBX خارجيًا لاختيار موظفين مختلفين.",
                    "Built-in SIP server mode reaches its single registered softphone; use external PBX mode for distinct employee extensions."),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = menuDigit,
                onValueChange = { value -> menuDigit = value.filter { it in '0'..'9' }.take(1) },
                label = { Text(t("رقم التحويل (0–9)", "Handoff key (0–9)")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = menuPrompt,
                onValueChange = { menuPrompt = it },
                label = { Text(t("تعليمات القائمة الصوتية", "Voice-menu instructions")) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                t("استخدم {digit} داخل النص ليُستبدل بمفتاح التحويل. بعد سماع الرسالة، اضغط المفتاح المحدد؛ ولترك رسالة انتظر الصافرة.",
                    "Use {digit} in the text as a placeholder for the key. Press the configured key to transfer, or wait for the beep to leave a message."),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    rt.saveVoicemailMenuSettings(menuEnabled, menuDigit, menuPrompt) { result = it }
                }) { Text(t("حفظ القائمة وتجهيز صوتها", "Save menu and generate audio")) }
                OutlinedButton(
                    enabled = VoicemailStore.menuGreetingFile(context).isFile,
                    onClick = { VoicemailPlayer.play(VoicemailStore.menuGreetingFile(context)) },
                ) { Text(t("معاينة القائمة", "Preview menu")) }
            }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("الرسائل المسجلة: ${messages.size}", "Messages: ${messages.size}"), Modifier.weight(1f))
                TextButton(onClick = { refresh++ }) { Text(t("تحديث", "Refresh")) }
            }
            messages.take(20).forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(file.nameWithoutExtension, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { VoicemailPlayer.play(file) }) { Text(t("تشغيل", "Play")) }
                    TextButton(onClick = { pendingDelete = file }) { Text(t("حذف", "Delete")) }
                }
            }
        }
    }
    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(t("حذف الرسالة الصوتية؟", "Delete voicemail?")) },
            text = { Text(t("سيُحذف التسجيل نهائيًا من مساحة التطبيق الخاصة.", "This recording will be permanently deleted from the app's private storage.")) },
            confirmButton = {
                TextButton(onClick = {
                    VoicemailPlayer.stop()
                    val deleted = runCatching { file.delete() }.getOrDefault(false)
                    result = if (deleted) t("تم حذف الرسالة الصوتية.", "Voicemail deleted.") else t("تعذر حذف الملف الصوتي.", "Could not delete the audio file.")
                    pendingDelete = null
                    refresh++
                }) { Text(t("حذف نهائيًا", "Delete permanently")) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(t("إلغاء", "Cancel")) } },
        )
    }
}
