package io.github.meiyou313.minabtranscribe.recognizer

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.meiyou313.minabtranscribe.asr.MicRecorder
import io.github.meiyou313.minabtranscribe.asr.ModelManager
import io.github.meiyou313.minabtranscribe.asr.TinyAsrNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

class MinabRecognitionService : RecognitionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var modelHandle = 0L
    private var sessionHandle = 0L
    private var micJob: Job? = null
    private val committed = StringBuilder()

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        committed.clear()
        val langHint = recognizerIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)?.take(2) ?: "fa"
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { loadBestModel() }
            if (!loaded) {
                listener?.error(SpeechRecognizer.ERROR_NO_MATCH)
                return@launch
            }
            sessionHandle = withContext(Dispatchers.IO) {
                TinyAsrNative.nativeStartSession(modelHandle, langHint, 1)
            }
            listener?.readyForSpeech(Bundle())
            micJob = launch {
                MicRecorder.stream16k().collect { chunk ->
                    val sh = sessionHandle
                    if (sh != 0L) {
                        val bytes = withContext(Dispatchers.Default) {
                            TinyAsrNative.nativePushAudio(sh, chunk)
                        }
                        processEvents(String(bytes, Charsets.UTF_8), listener, partialOnly = true)
                    }
                }
            }
        }
    }

    override fun onStopListening(listener: Callback?) {
        scope.launch {
            micJob?.cancelAndJoin()
            micJob = null
            val sh = sessionHandle
            sessionHandle = 0L
            if (sh != 0L) {
                val bytes = withContext(Dispatchers.IO) { TinyAsrNative.nativeFinishSession(sh) }
                processEvents(String(bytes, Charsets.UTF_8), listener, partialOnly = false)
            }
            val b = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(committed.toString().trim()))
            }
            listener?.results(b)
        }
    }

    override fun onCancel(listener: Callback?) {
        micJob?.cancel()
        if (sessionHandle != 0L) {
            TinyAsrNative.nativeFinishSession(sessionHandle)
            sessionHandle = 0L
        }
    }

    private fun loadBestModel(): Boolean {
        if (modelHandle != 0L) return true
        val dir = File(filesDir, "models")
        val vad = File(dir, ModelManager.VAD_FILE)
        val tzf = File(dir, "fa.tzf").takeIf { it.isFile }
            ?: dir.listFiles()?.firstOrNull { it.extension == "tzf" }
            ?: return false
        if (!vad.isFile) return false
        modelHandle = TinyAsrNative.nativeLoadModel(tzf.readBytes(), vad.readBytes(), null, 0)
        return modelHandle != 0L
    }

    private fun processEvents(json: String, listener: Callback?, partialOnly: Boolean) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val ev = arr.getJSONObject(i)
            if (ev.optString("type") == "commit") {
                val w = ev.optJSONArray("words") ?: continue
                for (j in 0 until w.length()) {
                    val word = w.getJSONObject(j)
                    if (!word.optBoolean("join") && committed.isNotEmpty()) committed.append(' ')
                    committed.append(word.optString("text"))
                }
                if (partialOnly) {
                    val b = Bundle().apply {
                        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(committed.toString()))
                    }
                    listener?.partialResults(b)
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (modelHandle != 0L) TinyAsrNative.nativeFreeModel(modelHandle)
        super.onDestroy()
    }
}
