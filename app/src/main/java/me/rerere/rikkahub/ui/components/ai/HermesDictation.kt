package me.rerere.rikkahub.ui.components.ai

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
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Mic01

private const val FINALIZING_TIMEOUT_MS = 12_000L

@Composable
fun HermesDictation(
    enabled: Boolean,
    onStatus: (String?) -> Unit,
    onTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnStatus by rememberUpdatedState(onStatus)
    val currentOnTranscript by rememberUpdatedState(onTranscript)
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var finalizing by remember { mutableStateOf(false) }
    var finalizingTimeout by remember { mutableStateOf<Job?>(null) }

    fun cancelFinalizingTimeout() {
        finalizingTimeout?.cancel()
        finalizingTimeout = null
    }

    fun finish() {
        cancelFinalizingTimeout()
        val active = recognizer
        recognizer = null
        finalizing = false
        active?.destroy()
    }

    fun beginFinalizing(active: SpeechRecognizer) {
        if (recognizer !== active || finalizing) return
        finalizing = true
        currentOnStatus("正在识别…")
        cancelFinalizingTimeout()
        finalizingTimeout = scope.launch {
            delay(FINALIZING_TIMEOUT_MS)
            if (recognizer === active && finalizing) {
                finalizingTimeout = null
                finish()
                currentOnStatus("未识别到语音，请重试。")
            }
        }
    }

    fun listen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            currentOnStatus("此设备没有可用的本地语音识别引擎。")
            return
        }
        try {
            val active = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = active
            active.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = currentOnStatus("正在聆听…")
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    beginFinalizing(active)
                }
                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    finish()
                    currentOnStatus(when (error) {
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
                        currentOnStatus("未识别到语音，请重试。")
                    } else {
                        currentOnStatus(null)
                        currentOnTranscript(text)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            currentOnStatus("正在启动麦克风…")
            active.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: SecurityException) {
            finish()
            currentOnStatus("麦克风权限未授予。")
        } catch (_: RuntimeException) {
            finish()
            currentOnStatus("无法启动本地语音识别。")
        }
    }

    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else currentOnStatus("麦克风权限未授予。")
    }
    DisposableEffect(Unit) { onDispose { finish() } }

    IconButton(
        enabled = enabled && !finalizing,
        modifier = modifier.size(30.dp),
        onClick = {
            val active = recognizer
            if (active != null) {
                try {
                    beginFinalizing(active)
                    active.stopListening()
                } catch (_: RuntimeException) {
                    finish()
                    currentOnStatus("未识别到语音，请重试。")
                }
            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                listen()
            } else {
                requestPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
    ) {
        Icon(
            imageVector = HugeIcons.Mic01,
            contentDescription = if (recognizer == null) "语音输入" else "结束录音",
            modifier = Modifier.size(20.dp),
        )
    }
}
