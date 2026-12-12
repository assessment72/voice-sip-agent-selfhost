package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Point-in-time view of the running AI call. [transcript] is raw conversation text; show it only on this screen. */
internal data class LiveCallSnapshot(
    val callId: String,
    val state: String,
    val startedAtMs: Long,
    val direction: String,
    val transcript: String,
)

internal object LiveCallModel {
    const val POLL_MS = 2_000L
    const val TRANSCRIPT_TAIL_CHARS = 4_000

    fun transcriptTail(transcript: String, maxChars: Int = TRANSCRIPT_TAIL_CHARS): String =
        if (transcript.length <= maxChars) transcript else "…" + transcript.takeLast(maxChars)

    fun elapsedLabel(startedAtMs: Long, nowMs: Long): String {
        val seconds = ((nowMs - startedAtMs) / 1000L).coerceAtLeast(0L)
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    fun directionLabel(direction: String): String = when (direction) {
        "OUTGOING" -> "صادرة"
        "INCOMING" -> "واردة"
        else -> direction
    }

    fun stateLabel(state: String): String = when (state) {
        "NEW" -> "جارٍ التهيئة"
        "RINGING" -> "يرن"
        "CONNECTED" -> "متصلة"
        "ENDED" -> "انتهت"
        else -> state
    }
}

/**
 * Read-only live view of the running AI call with two operator controls that reuse the gateway's
 * existing paths: hang up, and hand the call to the configured employee phone. The page polls every
 * [LiveCallModel.POLL_MS] ms while it is on screen. The transcript shows what Gemini has recognised so far.
 */
@Composable
internal fun LiveCallPage(rt: GatewayRuntime) {
    var snapshot by remember { mutableStateOf<LiveCallSnapshot?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var message by remember { mutableStateOf("") }
    var confirmHangup by remember { mutableStateOf(false) }
    var confirmHandoff by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(rt) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { rt.liveCallSnapshot() }
            now = System.currentTimeMillis()
            delay(LiveCallModel.POLL_MS)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("المكالمة الجارية", style = MaterialTheme.typography.headlineSmall)
        Text(
            "عرض لحظي لمكالمة الذكاء الاصطناعي الجارية، ويتجدد كل ثانيتين. " +
                "لا يعرض مكالمات SIM المبدوءة من Telegram. الحوار المعروض هو ما تعرّف عليه Gemini حتى الآن وقد يتأخر أو ينقص.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        val s = snapshot
        if (s == null) {
            Text("لا توجد مكالمة جارية.")
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${LiveCallModel.directionLabel(s.direction)} | ${LiveCallModel.stateLabel(s.state)} | ${LiveCallModel.elapsedLabel(s.startedAtMs, now)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text("المعرّف: ${s.callId.take(12)}", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = { confirmHangup = true }) { Text("إنهاء المكالمة") }
                        OutlinedButton(enabled = !busy, onClick = { confirmHandoff = true }) { Text("تحويل إلى موظف") }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("الحوار", style = MaterialTheme.typography.titleSmall)
                    Text(
                        LiveCallModel.transcriptTail(s.transcript).ifBlank { "لا يوجد حوار بعد." },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    if (confirmHangup) {
        AlertDialog(
            onDismissRequest = { confirmHangup = false },
            title = { Text("إنهاء المكالمة؟") },
            text = { Text("ستُقطع المكالمة الجارية فورًا مع العميل.") },
            confirmButton = {
                Button(onClick = {
                    confirmHangup = false
                    rt.requestLiveCallHangup()
                    message = "أُرسل طلب إنهاء المكالمة."
                }) { Text("إنهاء") }
            },
            dismissButton = { TextButton(onClick = { confirmHangup = false }) { Text("تراجع") } },
        )
    }
    if (confirmHandoff) {
        AlertDialog(
            onDismissRequest = { confirmHandoff = false },
            title = { Text("تحويل المكالمة إلى موظف؟") },
            text = { Text("ستُحوَّل المكالمة إلى هاتف الموظف المضبوط في الإعدادات. يفشل التحويل إذا لم يكن هناك هدف مضبوط أو لم يكن هاتف الموظف جاهزًا.") },
            confirmButton = {
                Button(onClick = {
                    confirmHandoff = false
                    busy = true
                    scope.launch {
                        val ok = suspendCoroutine<Boolean> { cont -> rt.requestLiveCallHandoff { cont.resume(it) } }
                        message = if (ok) "بدأ تحويل المكالمة إلى الموظف." else "تعذر التحويل: تحقق من هدف التحويل وجاهزية هاتف الموظف."
                        busy = false
                    }
                }) { Text("تحويل") }
            },
            dismissButton = { TextButton(onClick = { confirmHandoff = false }) { Text("تراجع") } },
        )
    }
}
