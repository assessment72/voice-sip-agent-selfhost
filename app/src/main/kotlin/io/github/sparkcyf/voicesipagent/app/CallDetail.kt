package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.media.MediaPlayer
import java.io.File
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class CallDetailLine(val label: String, val value: String)

internal data class CallDetail(
    val title: String,
    val lines: List<CallDetailLine>,
    val findings: List<String>,
    val transcript: String,
    val dialogue: List<CallDetailLine> = emptyList(),
    val scoreBreakdown: List<String> = emptyList(),
    val callId: String = "",
    val reanalysis: String = "",
    val reanalysisAt: Long = 0L,
    val customerAudioPath: String = "",
    val geminiAudioPath: String = "",
    val audioSyncStartElapsedNanos: Long = 0L,
    val audioAnalysis: String = "",
    val audioAnalysisAt: Long = 0L,
    val audioSampleRate: Int = 0,
    val audioDroppedFrames: Long = 0L,
)

/** Builds the call-detail view from a stored call summary. Absent measurements are shown as «غير متاح», never as zero. */
internal object CallDetailModel {
    const val NA = "غير متاح"
    private const val SLOW_RESPONSE_MS = 5_000L
    private const val SLOW_SETUP_MS = 3_000L
    private const val SILENT_SHARE = 0.9

    private fun ms(value: Long) = if (value > 0) "${value} ms" else NA
    private fun time(value: Long) = if (value > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(value)) else NA

    fun build(d: LocalDocument): CallDetail {
        val started = d.long("startedAt")
        val ended = d.long("endedAt")
        val durationSec = if (started > 0 && ended > started) (ended - started) / 1000 else 0L
        val firstOut = d.long("firstOutputAt")
        val lastSpeechEnd = d.long("lastSpeechEndAt")
        val measured = d.long("inputMeasuredFrames")
        val silent = d.long("inputSilentFrames")
        val peak = if (d.data.has("inputPeakDbfs")) d.data.optDouble("inputPeakDbfs", Double.NaN) else Double.NaN
        val rms = if (d.data.has("inputRmsDbfs")) d.data.optDouble("inputRmsDbfs", Double.NaN) else Double.NaN
        fun db(v: Double) = if (v.isNaN()) NA else String.format(java.util.Locale.US, "%.1f dBFS", v)
        val lines = listOf(
            CallDetailLine("الاسم", d.text("name").ifBlank { NA }),
            CallDetailLine("الهاتف", d.text("phone").ifBlank { NA }),
            CallDetailLine("الاتجاه", d.text("direction").ifBlank { NA }),
            CallDetailLine("النتيجة", d.text("cause").ifBlank { NA }),
            CallDetailLine("بدأت", time(started)),
            CallDetailLine("المدة", if (durationSec > 0) "$durationSec ثانية" else NA),
            CallDetailLine("جولات الحوار", if (d.int("turnCount") > 0) d.int("turnCount").toString() else NA),
            CallDetailLine("متوسط زمن الرد", ms(d.long("averageTurnResponseMs"))),
            CallDetailLine("آخر زمن رد", ms(d.long("lastTurnResponseMs"))),
            CallDetailLine("زمن جاهزية Gemini", ms(d.long("geminiSetupMs"))),
            CallDetailLine("أول صوت من Gemini بعد انتهاء كلام العميل", if (firstOut > 0 && lastSpeechEnd > 0 && firstOut >= lastSpeechEnd) "${firstOut - lastSpeechEnd} ms" else NA),
            CallDetailLine("إطارات الصوت المرسلة", if (d.long("inputFrames") > 0) d.long("inputFrames").toString() else NA),
            CallDetailLine("إخفاقات الإرسال", if (d.long("inputAttempts") > 0) d.long("inputSendFailures").toString() else NA),
            CallDetailLine("ذروة مستوى الصوت الوارد", db(peak)),
            CallDetailLine("متوسط مستوى الصوت الوارد (RMS)", db(rms)),
            CallDetailLine("إطارات شبه صامتة", if (measured > 0) "$silent من $measured" else NA),
            CallDetailLine("ذروة طابور الرفع", if (d.long("uplinkQueuePeakBytes") > 0) "${d.long("uplinkQueuePeakBytes")} بايت" else NA),
            CallDetailLine("إطارات أُسقطت لتراكم الرفع", if (measured > 0 || d.long("uplinkQueuePeakBytes") > 0) d.long("uplinkBacklogDrops").toString() else NA),
            CallDetailLine("Gemini: مستلمة / مفكوكة / مشغلة", listOf(
                d.long("gemini_audio_received_frames"), d.long("gemini_audio_decoded_frames"), d.long("gemini_audio_played_frames")
            ).joinToString(" / ").takeIf { it != "0 / 0 / 0" } ?: NA),
            CallDetailLine("SIM uplink: إطارات وصلت للمنفذ", d.long("sim_uplink_frames").takeIf { it > 0 }?.toString() ?: NA),
            CallDetailLine("SIM uplink: الذروة / RMS", if (d.long("sim_uplink_frames") > 0) "${d.long("sim_uplink_peak")} / ${d.data.optDouble("sim_uplink_rms", Double.NaN).let { if (it.isNaN()) NA else String.format(java.util.Locale.US, "%.1f", it) }}" else NA),
            CallDetailLine("مسار الصوت", d.text("audio_route_device").ifBlank { NA }),
            CallDetailLine("إطارات التسجيل التي لم تُحفظ بسبب ضغط التسجيل", d.long("audioDroppedFrames").toString()),
        )
        val findings = buildList {
            if (measured > 0 && silent.toDouble() / measured >= SILENT_SHARE)
                add("الصوت الوارد من العميل شبه صامت تقريباً طوال المكالمة؛ المشكلة غالباً في التقاط الصوت من الخط وليس في Gemini.")
            if (d.long("uplinkBacklogDrops") > 0)
                add("تراكم في رفع الصوت إلى Gemini وأُسقطت إطارات؛ الشبكة أبطأ من تدفق الصوت.")
            if (d.long("inputSendFailures") > 0)
                add("فشل إرسال بعض إطارات الصوت إلى Gemini (${d.long("inputSendFailures")}).")
            if (d.long("geminiSetupMs") >= SLOW_SETUP_MS)
                add("تأخر اتصال Gemini عند البدء (${d.long("geminiSetupMs")} ms).")
            if (d.long("averageTurnResponseMs") >= SLOW_RESPONSE_MS)
                add("متوسط زمن الرد مرتفع (${d.long("averageTurnResponseMs")} ms) رغم وصول الصوت؛ التأخر في الشبكة أو النموذج.")
            if (d.text("failureDetail").isNotBlank()) add("تفاصيل الفشل: ${d.text("failureDetail")}")
        }
        val transcript = d.text("conversationTranscript").ifBlank {
            listOf(d.text("inputText").takeIf { it.isNotBlank() }?.let { "العميل: $it" }, d.text("outputText").takeIf { it.isNotBlank() }?.let { "Gemini: $it" })
                .filterNotNull().joinToString("\n")
        }
        val analysis = CallQualityAnalyzer.analyze(d.text("conversationTranscript"))
        val hasDialogue = analysis.customerTurns + analysis.assistantTurns > 0
        val dialogue = if (!hasDialogue) emptyList() else listOf(
            CallDetailLine("دورات العميل / المساعد", "${analysis.customerTurns} / ${analysis.assistantTurns}"),
            CallDetailLine("حصة كلام المساعد", analysis.assistantWordShare?.let { "$it٪" } ?: NA),
            CallDetailLine("أسئلة المساعد", analysis.questionsAsked.toString()),
            CallDetailLine("محاور الاحتياج المكتشفة", analysis.discoveredTopics.joinToString("، ").ifBlank { "لم تُكتشف" }),
            CallDetailLine("تأهيل العميل", if (analysis.qualified) "مؤهل مبدئياً (3 محاور فأكثر)" else "غير مكتمل"),
            CallDetailLine("اعتراضات العميل", analysis.objections.joinToString("، ").ifBlank { "لا يوجد" }),
            CallDetailLine("الانتقال للخطوة التالية", analysis.nextStep.label),
            CallDetailLine("تقييم أداء المساعد", analysis.score?.let { "$it / 100" } ?: NA),
        )
        return CallDetail(d.text("name").ifBlank { d.text("phone").ifBlank { "مكالمة" } }, lines, findings + analysis.issues, transcript, dialogue, analysis.scoreBreakdown, d.text("callId"), d.text("reanalysis"), d.long("reanalysisAt"), d.text("customerAudioPath"), d.text("geminiAudioPath"), d.long("audioSyncStartElapsedNanos"), d.text("audioAnalysis"), d.long("audioAnalysisAt"), d.int("audioSampleRate"), d.long("audioDroppedFrames"))
    }
}

@Composable
internal fun CallDetailDialog(detail: CallDetail?, onClose: () -> Unit, onReanalyze: () -> Unit = {}, analyzing: Boolean = false, reanalysisStatus: String = "") {
    if (detail == null) return
    var audioPlayers by remember(detail.callId) { mutableStateOf(emptyList<MediaPlayer>()) }
    var playingTrack by remember(detail.callId) { mutableStateOf("") }
    DisposableEffect(detail.callId) {
        onDispose { audioPlayers.forEach { runCatching { it.release() } } }
    }
    fun stopPlayback() {
        audioPlayers.forEach { runCatching { it.release() } }
        audioPlayers = emptyList()
        playingTrack = ""
    }
    fun playTracks(files: List<Pair<String, String>>, label: String) {
        stopPlayback()
        if (files.isEmpty() || files.any { !File(it.first).isFile }) return
        runCatching {
            val players = files.map { MediaPlayer().apply { setDataSource(it.first) } }
            audioPlayers = players
            var prepared = 0
            players.forEach { player ->
                player.setOnPreparedListener {
                    prepared++
                    if (prepared == players.size) {
                        players.forEach { it.start() }
                        playingTrack = label
                    }
                }
                player.setOnCompletionListener { if (players.all { !runCatching { it.isPlaying }.getOrDefault(false) }) stopPlayback() }
                player.prepareAsync()
            }
        }.onFailure { stopPlayback() }
    }
    fun playTrack(path: String, label: String) = playTracks(listOf(path to label), label)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("تفاصيل المكالمة: ${detail.title}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                detail.lines.forEach { Text("${it.label}: ${it.value}", style = MaterialTheme.typography.bodySmall) }
                if (detail.dialogue.isNotEmpty()) {
                    Text("تحليل الحوار (مؤشرات تقريبية تعتمد على كلمات النص)", style = MaterialTheme.typography.titleSmall)
                    detail.dialogue.forEach { Text("${it.label}: ${it.value}", style = MaterialTheme.typography.bodySmall) }
                    detail.scoreBreakdown.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                Text("التحليل", style = MaterialTheme.typography.titleSmall)
                if (detail.reanalysis.isNotBlank()) {
                    Text("إعادة تحليل Gemini · ${if (detail.reanalysisAt > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(detail.reanalysisAt)) else ""}", style = MaterialTheme.typography.titleSmall)
                    Text(detail.reanalysis, style = MaterialTheme.typography.bodySmall)
                }
                if (reanalysisStatus.isNotBlank()) Text(reanalysisStatus, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (detail.findings.isEmpty()) Text("لا توجد مؤشرات مشكلة في البيانات المسجلة.", style = MaterialTheme.typography.bodySmall)
                detail.findings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                if (detail.audioAnalysis.isNotBlank()) {
                    Text("تقرير فحص الصوت · ${if (detail.audioAnalysisAt > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(detail.audioAnalysisAt)) else ""}", style = MaterialTheme.typography.titleSmall)
                    Text(detail.audioAnalysis, style = MaterialTheme.typography.bodySmall)
                }
                if (detail.customerAudioPath.isNotBlank() || detail.geminiAudioPath.isNotBlank()) {
                    Text("التسجيلات الصوتية المنفصلة · متزامنة على ساعة monotonic مشتركة", style = MaterialTheme.typography.titleSmall)
                    if (detail.customerAudioPath.isNotBlank()) TextButton(onClick = { playTrack(detail.customerAudioPath, "customer") }) {
                        Text(if (playingTrack == "customer") "العميل — قيد التشغيل" else "تشغيل صوت العميل")
                    }
                    if (detail.geminiAudioPath.isNotBlank()) TextButton(onClick = { playTrack(detail.geminiAudioPath, "gemini") }) {
                        Text(if (playingTrack == "gemini") "Gemini — قيد التشغيل" else "تشغيل صوت Gemini")
                    }
                    if (detail.customerAudioPath.isNotBlank() && detail.geminiAudioPath.isNotBlank()) TextButton(
                        onClick = { playTracks(listOf(detail.customerAudioPath to "customer", detail.geminiAudioPath to "gemini"), "both") }) {
                        Text(if (playingTrack == "both") "المساران متزامنان — قيد التشغيل" else "تشغيل المسارين متزامنين")
                    }
                    if (audioPlayers.isNotEmpty()) TextButton(onClick = ::stopPlayback) { Text("إيقاف التسجيل") }
                    if (detail.audioSyncStartElapsedNanos > 0) Text("معدل العينة: ${detail.audioSampleRate} Hz · مرجع المحاذاة المشترك: ${detail.audioSyncStartElapsedNanos} ns monotonic · إطارات متروكة: ${detail.audioDroppedFrames}", style = MaterialTheme.typography.bodySmall)
                }
                Text("الحوار", style = MaterialTheme.typography.titleSmall)
                Text(detail.transcript.ifBlank { "لا توجد بيانات" }, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("إغلاق") } },
        dismissButton = { TextButton(onClick = onReanalyze, enabled = !analyzing && (detail.transcript.isNotBlank() || detail.customerAudioPath.isNotBlank() || detail.geminiAudioPath.isNotBlank())) { Text(if (analyzing) "جارٍ التحليل…" else "إعادة تحليل المكالمة") } },
    )
}
