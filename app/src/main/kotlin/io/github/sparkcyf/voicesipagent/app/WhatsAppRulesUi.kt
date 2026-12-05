package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
private fun RuleSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Reply rules. Everything is applied together by the save button. */
@Composable
internal fun WhatsAppRulesSection(rt: GatewayRuntime) {
    val cur by rt.settingsFlow.collectAsState()
    val context = LocalContext.current
    var groups by remember(cur.whatsappReplyInGroups) { mutableStateOf(cur.whatsappReplyInGroups) }
    var handoff by remember(cur.whatsappHandoffEnabled) { mutableStateOf(cur.whatsappHandoffEnabled) }
    var hours by remember(cur.whatsappHoursEnabled) { mutableStateOf(cur.whatsappHoursEnabled) }
    var open by remember(cur.whatsappOpenTime) { mutableStateOf(cur.whatsappOpenTime) }
    var close by remember(cur.whatsappCloseTime) { mutableStateOf(cur.whatsappCloseTime) }
    var closed by remember(cur.whatsappClosedDays) { mutableStateOf(cur.whatsappClosedDays) }
    var outside by remember(cur.whatsappOutsideHoursText) { mutableStateOf(cur.whatsappOutsideHoursText) }
    var excluded by remember(cur.whatsappExcluded) { mutableStateOf(cur.whatsappExcluded) }
    var result by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    val paused = remember(refresh) { WhatsAppBridgeStore(context).pausedChats() }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t("قواعد الرد", "Reply rules"), style = MaterialTheme.typography.titleSmall)
        RuleSwitch(t("الرد في المجموعات", "Reply in groups"), groups) { groups = it }
        RuleSwitch(t("التحويل لموظف (طوارئ، شكوى، طلب موظف)", "Hand off to staff"), handoff) { handoff = it }
        RuleSwitch(t("تحديد ساعات الدوام", "Use opening hours"), hours) { hours = it }
        if (hours) {
            OutlinedTextField(open, { open = it }, label = { Text(t("بداية الدوام (09:00)", "Opens (HH:mm)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(close, { close = it }, label = { Text(t("نهاية الدوام (21:00)", "Closes (HH:mm)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(t("أيام العطلة", "Closed days"))
            listOf(
                7 to t("السبت", "Saturday"), 1 to t("الأحد", "Sunday"), 2 to t("الاثنين", "Monday"),
                3 to t("الثلاثاء", "Tuesday"), 4 to t("الأربعاء", "Wednesday"), 5 to t("الخميس", "Thursday"),
                6 to t("الجمعة", "Friday"),
            ).forEach { (day, name) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = day in closed, onCheckedChange = { on -> closed = if (on) closed + day else closed - day })
                    Text(name)
                }
            }
            OutlinedTextField(outside, { outside = it }, label = { Text(t("رد خارج الدوام", "Outside-hours reply")) }, minLines = 2, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(excluded, { excluded = it }, label = { Text(t("أسماء أو أرقام مستثناة (سطر لكل واحد)", "Excluded names or numbers")) }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            rt.updateWhatsAppRules(groups, handoff, hours, open, close, closed, outside, excluded) { result = it }
        }) { Text(t("حفظ قواعد الرد", "Save reply rules")) }
        if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("محادثات محولة لموظف: ${paused.size}", "Chats waiting for staff: ${paused.size}"), Modifier.weight(1f))
            TextButton(onClick = { refresh++ }) { Text(t("تحديث", "Refresh")) }
        }
        paused.forEach { (key, name) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                TextButton(onClick = { WhatsAppBridgeStore(context).resume(key); refresh++ }) { Text(t("استئناف الرد", "Resume")) }
            }
        }
    }
}
