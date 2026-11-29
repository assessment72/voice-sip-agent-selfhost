package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A suppression row prepared for display. [channel] is null for the global do-not-contact block. */
internal data class ConsentBlockRow(val maskedPhone: String, val channel: String?, val updatedAt: Long)

internal data class ConsentEventRow(
    val maskedPhone: String,
    val channel: String,
    val granted: Boolean,
    val actor: String,
    val source: String,
    val createdAt: Long,
)

internal data class ConsentCenterSnapshot(
    val globalBlocks: List<ConsentBlockRow>,
    val channelBlocks: List<ConsentBlockRow>,
    val events: List<ConsentEventRow>,
) {
    val isEmpty: Boolean get() = globalBlocks.isEmpty() && channelBlocks.isEmpty() && events.isEmpty()
}

/**
 * Read-only view model for the consent / do-not-contact center. It never grants or revokes consent:
 * those changes must keep going through the evidenced, audited customer-save and STOP paths.
 * Evidence text is deliberately not surfaced here so the screen does not expose customer data.
 */
internal object ConsentCenterModel {
    fun maskPhone(phone: String): String {
        val trimmed = phone.trim()
        if (trimmed.length <= 6) return if (trimmed.isEmpty()) "—" else "•".repeat(trimmed.length)
        return trimmed.take(4) + "•".repeat(trimmed.length - 7) + trimmed.takeLast(3)
    }

    fun channelLabel(channel: String): String = when (channel) {
        "sms" -> "SMS"
        "email" -> "البريد الإلكتروني"
        "whatsapp" -> "واتساب"
        else -> channel
    }

    fun build(
        globalSuppressions: List<LocalDocument>,
        channelSuppressions: List<LocalDocument>,
        auditEvents: List<LocalDocument>,
        eventLimit: Int = 100,
    ): ConsentCenterSnapshot {
        val global = globalSuppressions
            .filter { ContactChannelSuppressionPolicy.isSuppressed(it.text("reason")) }
            .map { ConsentBlockRow(maskPhone(it.text("phone").ifBlank { it.id }), null, it.long("updatedAt")) }
            .sortedByDescending { it.updatedAt }
        val channel = channelSuppressions
            .filter { ContactChannelSuppressionPolicy.isSuppressed(it.text("reason")) }
            .map { ConsentBlockRow(maskPhone(it.text("phone")), it.text("channel"), it.long("updatedAt")) }
            .sortedByDescending { it.updatedAt }
        val events = auditEvents
            .sortedWith(compareByDescending<LocalDocument> { it.long("createdAt") }.thenByDescending { it.id })
            .take(eventLimit.coerceIn(1, 500))
            .map {
                ConsentEventRow(
                    maskPhone(it.text("phone")), it.text("channel"), it.boolean("granted"),
                    it.text("actor"), it.text("source"), it.long("createdAt"),
                )
            }
        return ConsentCenterSnapshot(global, channel, events)
    }
}

@Composable
internal fun ConsentCenterPage(rt: GatewayRuntime) {
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var snapshot by remember { mutableStateOf<ConsentCenterSnapshot?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(rt, refresh) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { rt.consentCenterSnapshot() } }
        snapshot = result.getOrNull()
        error = result.exceptionOrNull()?.let { "تعذر تحميل بيانات الموافقات: ${it.javaClass.simpleName}" }.orEmpty()
        loading = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("موافقات التواصل وعدم الاتصال", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        Text(
            "عرض للقراءة فقط. تُمنح الموافقة بمصدر ودليل من نموذج العميل، وتُلغى برسالة STOP أو من سجل العميل، وتُسجَّل كل التغييرات في سجل التدقيق. أرقام الهواتف مخفية جزئيًا.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (loading) CircularProgressIndicator()
        else if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        else snapshot?.let { s ->
            if (s.isEmpty) Text("لا توجد موافقات موثقة أو أرقام محظورة بعد.")
            ConsentSection("حظر عدم الاتصال العام (مكالمات ورسائل)", s.globalBlocks.map { "${it.maskedPhone} | ${formatTime(it.updatedAt)}" })
            ConsentSection("حظر حسب القناة", s.channelBlocks.map { "${it.maskedPhone} | ${ConsentCenterModel.channelLabel(it.channel.orEmpty())} | ${formatTime(it.updatedAt)}" })
            ConsentSection("آخر تغييرات الموافقة", s.events.map {
                "${formatTime(it.createdAt)} | ${it.maskedPhone} | ${ConsentCenterModel.channelLabel(it.channel)} | ${if (it.granted) "موافقة" else "إلغاء"} | ${it.actor} | ${it.source}"
            })
        }
    }
}

private fun formatTime(millis: Long): String =
    if (millis <= 0L) "—" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(millis))

@Composable
private fun ConsentSection(title: String, lines: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$title (${lines.size})", style = MaterialTheme.typography.titleMedium)
            if (lines.isEmpty()) Text("لا توجد عناصر.", style = MaterialTheme.typography.bodySmall)
            else lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
