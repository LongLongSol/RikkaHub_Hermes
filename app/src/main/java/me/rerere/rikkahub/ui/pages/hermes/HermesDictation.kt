package me.rerere.rikkahub.ui.pages.hermes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Mic01

@Composable
internal fun HermesDictation(
    enabled: Boolean,
    onStatus: (String?) -> Unit,
    onTranscript: (String) -> Unit,
) {
    val context = LocalContext.current
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var finalizing by remember { mutableStateOf(false) }

    fun finish() {
        val active = recognizer
        recognizer = null
        finalizing = false
        active?.destroy()
    }

    fun listen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            onStatus("此设备没有可用的本地语音识别引擎。")
            return
        }
        try {
            val active = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = active
            active.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = onStatus("正在聆听…")
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    finalizing = true
                    onStatus("正在识别…")
                }
                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    finish()
                    onStatus(when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "麦克风权限未授予。"
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未识别到语音，请重试。"
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "本地语音引擎不支持当前语言，或尚未下载语言包。"
                        else -> "本地语音识别失败，请重试（$error）。"
                    })
                }
                override fun onResults(results: Bundle?) {
                    if (recognizer !== active) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    finish()
                    if (text.isNullOrBlank()) {
                        onStatus("未识别到语音，请重试。")
                    } else {
                        onStatus(null)
                        onTranscript(text)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            onStatus("正在启动麦克风…")
            active.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: SecurityException) {
            finish()
            onStatus("麦克风权限未授予。")
        } catch (_: RuntimeException) {
            finish()
            onStatus("无法启动本地语音识别。")
        }
    }

    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else onStatus("麦克风权限未授予。")
    }
    DisposableEffect(Unit) { onDispose { finish() } }

    IconButton(
        enabled = enabled && !finalizing,
        onClick = {
            val active = recognizer
            if (active != null) {
                finalizing = true
                onStatus("正在识别…")
                active.stopListening()
            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                listen()
            } else {
                requestPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
    ) {
        Icon(HugeIcons.Mic01, contentDescription = if (recognizer == null) "语音输入" else "结束录音")
    }
}
