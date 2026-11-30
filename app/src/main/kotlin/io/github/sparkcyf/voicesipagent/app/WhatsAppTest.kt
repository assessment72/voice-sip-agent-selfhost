package io.github.sparkcyf.voicesipagent.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal sealed class WhatsAppTestDecision {
    data class Allowed(val recipientDigits: String) : WhatsAppTestDecision()
    data class Blocked(val reason: String) : WhatsAppTestDecision()
}

/**
 * Guards the owner-only WhatsApp test. It exists to verify credentials and template delivery on the
 * owner's own phone, so it must never become a way around the customer consent checks:
 * numbers that belong to a saved customer are refused, and sends are rate limited.
 */
internal object WhatsAppTestPolicy {
    const val MIN_INTERVAL_MS = 60_000L
    const val MAX_PER_DAY = 5
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun decide(rawRecipient: String, customerPhones: List<String>, recentSendTimes: List<Long>, nowMs: Long): WhatsAppTestDecision {
        val digits = try { normalizeInternationalRecipient(rawRecipient) }
        catch (_: IllegalArgumentException) { return WhatsAppTestDecision.Blocked("رقم غير صالح. اكتب الرقم بالصيغة الدولية مثل +9677XXXXXXXX.") }
        val isCustomer = customerPhones.any { phone -> phone.filter { it in '0'..'9' }.let { it.isNotEmpty() && it == digits } }
        if (isCustomer) return WhatsAppTestDecision.Blocked("هذا الرقم لعميل محفوظ. الاختبار مخصص لرقمك الشخصي فقط ولا يتجاوز الموافقات.")
        val within = recentSendTimes.filter { nowMs - it in 0 until DAY_MS }
        if (within.size >= MAX_PER_DAY) return WhatsAppTestDecision.Blocked("بلغت الحد اليومي لرسائل الاختبار ($MAX_PER_DAY).")
        val last = within.maxOrNull()
        if (last != null && nowMs - last < MIN_INTERVAL_MS) return WhatsAppTestDecision.Blocked("انتظر دقيقة بين رسائل الاختبار.")
        return WhatsAppTestDecision.Allowed(digits)
    }
}

internal class WhatsAppTestLog(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("voicx_whatsapp_test", Context.MODE_PRIVATE)
    fun times(): List<Long> = prefs.getString("times", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
    fun record(nowMs: Long) {
        val kept = (times() + nowMs).filter { nowMs - it in 0 until 24L * 60 * 60 * 1000 }.takeLast(20)
        prefs.edit().putString("times", kept.joinToString(",")).apply()
    }
}

@Composable
internal fun WhatsAppTestCard(rt: GatewayRuntime) {
    var recipient by remember { mutableStateOf("") }
    var template by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("اختبار واتساب على رقمك الشخصي", style = MaterialTheme.typography.titleMedium)
            Text(
                "يرسل رسالة قالب واحدة عبر واجهة Meta الرسمية إلى رقمك أنت للتحقق من الإعدادات والقالب. يُرفض أي رقم لعميل محفوظ، وبحد أقصى ${WhatsAppTestPolicy.MAX_PER_DAY} يومياً وبفاصل دقيقة. القالب يجب أن يكون معتمداً في Meta ويقبل متغيرين نصيين.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(recipient, { recipient = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("رقمك بالصيغة الدولية") })
            OutlinedTextField(template, { template = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("اسم القالب المعتمد (حروف صغيرة وأرقام و _)") })
            Button(onClick = { confirm = true }, enabled = recipient.isNotBlank() && template.isNotBlank()) { Text("إرسال رسالة اختبار") }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("تأكيد إرسال رسالة حقيقية") },
            text = { Text("ستُرسل رسالة واتساب حقيقية إلى الرقم الذي أدخلته. تأكد أنه رقمك الشخصي.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    result = "جارٍ الإرسال…"
                    rt.sendWhatsAppTest(recipient, template) { result = it }
                }) { Text("نعم، أرسل") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("إلغاء") } },
        )
    }
}
