package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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
    var result by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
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
                t("يعمل عندما تكون البوابة مفعلة. تشغيله يوقف رد Gemini الآلي، ولا يُحوَّل الوارد إلى SIP أثناء تشغيله.",
                    "Needs the gateway enabled. Turning it on turns Gemini auto-answer off; incoming calls are not sent to SIP meanwhile."),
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
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("الرسائل المسجلة: ${messages.size}", "Messages: ${messages.size}"), Modifier.weight(1f))
                TextButton(onClick = { refresh++ }) { Text(t("تحديث", "Refresh")) }
            }
            messages.take(20).forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(file.nameWithoutExtension, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { VoicemailPlayer.play(file) }) { Text(t("تشغيل", "Play")) }
                    TextButton(onClick = { VoicemailPlayer.stop(); file.delete(); refresh++ }) { Text(t("حذف", "Delete")) }
                }
            }
        }
    }
}

/** Key-press menu: callers press a number and are transferred to an employee's SIP account or extension. */
@Composable
internal fun VoicemailMenuSection(rt: GatewayRuntime) {
    val cur by rt.settingsFlow.collectAsState()
    var enabled by remember(cur.voicemailMenuEnabled) { mutableStateOf(cur.voicemailMenuEnabled) }
    var employees by remember(cur.voicemailEmployees) { mutableStateOf(cur.voicemailEmployees) }
    var name by remember { mutableStateOf("") }
    var digit by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("قائمة التحويل بالأرقام", "Key-press transfer menu"), style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("عرض القائمة على المتصل", "Offer the menu to callers"), Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Text(
                t("يسمع المتصل: «للتواصل مع فلان اضغط رقم كذا». عند الضغط يُحوَّل إلى حساب SIP أو الرقم الداخلي للموظف، وإن لم يرد يبقى في البريد الصوتي. يحتاج SIP جاهزاً.",
                    "The caller hears \"to reach NAME press N\". Pressing a key transfers to that employee's SIP account or extension; if nobody answers the caller stays in voicemail. Needs SIP ready."),
                style = MaterialTheme.typography.bodySmall,
            )
            employees.forEach { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${e.digit}  —  ${e.name}  —  ${e.sipTarget}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { employees = employees.filterNot { it.digit == e.digit } }) { Text(t("حذف", "Remove")) }
                }
            }
            if (employees.isEmpty()) Text(t("لا يوجد موظفون بعد.", "No employees yet."), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(name, { name = it }, label = { Text(t("اسم الموظف", "Employee name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(digit, { digit = it.take(1) }, label = { Text(t("الرقم", "Key")) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(target, { target = it }, label = { Text(t("حساب SIP / الرقم الداخلي", "SIP account / extension")) },
                    singleLine = true, modifier = Modifier.weight(3f))
            }
            OutlinedButton(
                enabled = employees.size < VoicemailMenu.MAX_EMPLOYEES && name.isNotBlank() && digit.isNotBlank() && target.isNotBlank(),
                onClick = {
                    val next = VoicemailMenu.normalize(employees.filterNot { it.digit == digit.first() } + VoicemailEmployee(digit.first(), name, target))
                    if (next.none { it.digit == digit.first() }) result = t("الرقم يجب أن يكون من 0 إلى 9 أو * أو #.", "The key must be 0-9, * or #.")
                    else { employees = next; name = ""; digit = ""; target = ""; result = "" }
                },
            ) { Text(t("إضافة موظف", "Add employee")) }
            Button(onClick = { rt.saveVoicemailMenu(enabled, employees) { result = it } }) { Text(t("حفظ القائمة وتجهيز الصوت", "Save menu and generate audio")) }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
    }
}
