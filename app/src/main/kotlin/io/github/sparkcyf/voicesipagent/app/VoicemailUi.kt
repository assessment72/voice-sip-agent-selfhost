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
