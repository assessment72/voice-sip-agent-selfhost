package io.github.sparkcyf.voicesipagent.privileged.shell

import android.content.Context
import android.app.AppOpsManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Build
import android.os.Process

internal data class AudioCapabilities(val direct: Boolean, val redirect: Boolean, val suppression: Boolean, val detail: String) {
    companion object {
        /** Live policy snapshot. A granted permission is necessary, but never proof that the HAL supplies call audio. */
        fun runtimeCaptureDetails(ctx: Context, record: AudioRecord, audioManager: AudioManager): String {
            val permission = ShellEnv.hasPermission("android.permission.CAPTURE_AUDIO_OUTPUT", ctx)
            val recordPermission = ShellEnv.hasPermission("android.permission.RECORD_AUDIO", ctx)
            val phonePermission = ShellEnv.hasPermission("android.permission.MODIFY_PHONE_STATE", ctx)
            val interceptionPermission = ShellEnv.hasPermission("android.permission.CALL_AUDIO_INTERCEPTION", ctx)
            val appOp = runCatching {
                val op = AppOpsManager::class.java.getField("OP_CAPTURE_AUDIO_OUTPUT").getInt(null)
                val service = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val method = runCatching {
                    AppOpsManager::class.java.getMethod(
                        "unsafeCheckOpNoThrow", Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType, String::class.java,
                    )
                }.getOrElse {
                    AppOpsManager::class.java.getMethod(
                        "checkOpNoThrow", Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType, String::class.java,
                    )
                }
                val mode = method.invoke(service, op, Process.myUid(), ShellEnv.SHELL_PACKAGE) as Int
                when (mode) {
                    AppOpsManager.MODE_ALLOWED -> "allowed"
                    AppOpsManager.MODE_IGNORED -> "ignored"
                    AppOpsManager.MODE_ERRORED -> "errored"
                    else -> "mode_$mode"
                }
            }.getOrElse {
                if (it is NoSuchFieldException) "not_defined" else "unavailable:${it.javaClass.simpleName}"
            }
            val source = runCatching { record.audioSource }.getOrDefault(-1)
            val sourceName = when (source) {
                android.media.MediaRecorder.AudioSource.VOICE_CALL -> "VOICE_CALL"
                android.media.MediaRecorder.AudioSource.VOICE_DOWNLINK -> "VOICE_DOWNLINK"
                android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
                else -> "source_$source"
            }
            val routedType = runCatching { record.routedDevice?.type }.getOrNull()
            return "source=$sourceName sourceId=$source recordState=${record.state} recordingState=${record.recordingState} " +
                "recordRoutedType=$routedType captureAudioOutput=$permission recordAudio=$recordPermission " +
                "modifyPhoneState=$phonePermission callAudioInterception=$interceptionPermission " +
                "captureAudioOutputAppOp=$appOp mode=${audioManager.mode} voiceCallMuted=${audioManager.isStreamMute(AudioManager.STREAM_VOICE_CALL)} " +
                "playbackCapture=not_applicable_audio_record"
        }

        fun inspect(ctx: Context): AudioCapabilities {
            val failures = mutableListOf<String>()
            val attribution = runCatching { ShellEnv.prepareAudioAttribution(ctx) }.onFailure {
                failures += "audio attribution: ${it.message}"
            }.isSuccess
            fun permission(name: String): Boolean = ShellEnv.hasPermission("android.permission.$name", ctx)
            val directMissing = listOf("RECORD_AUDIO", "CAPTURE_AUDIO_OUTPUT", "MODIFY_PHONE_STATE").filterNot(::permission)
            if (directMissing.isNotEmpty()) failures += "direct audio missing: ${directMissing.joinToString()}"
            val redirectionApi = Build.VERSION.SDK_INT >= 33 && runCatching {
                AudioManager::class.java.getMethod("getCallUplinkInjectionAudioTrack", AudioFormat::class.java)
                AudioManager::class.java.getMethod("getCallDownlinkExtractionAudioRecord", AudioFormat::class.java)
                AudioRecord.Builder::class.java.getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType)
                AudioTrack.Builder::class.java.getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType)
            }.isSuccess
            val redirect = attribution && redirectionApi && permission("CALL_AUDIO_INTERCEPTION")
            if (!redirectionApi) failures += "call redirection API unavailable"
            else if (!redirect) failures += "CALL_AUDIO_INTERCEPTION unavailable"
            val direct = attribution && directMissing.isEmpty()
            // A preflight permission check, not proof of handset silence: vendor policy/HAL may
            // reject stream mute. Direct taps use it even before the redirection APIs exist.
            val suppression = (direct || redirect) && permission("MODIFY_PHONE_STATE")
            return AudioCapabilities(direct, redirect, suppression, failures.joinToString("; "))
        }
    }
}
