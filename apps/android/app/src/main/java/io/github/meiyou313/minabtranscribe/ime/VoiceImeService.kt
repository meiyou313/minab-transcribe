package io.github.meiyou313.minabtranscribe.ime

import android.Manifest
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.meiyou313.minabtranscribe.R
import io.github.meiyou313.minabtranscribe.asr.MicRecorder
import io.github.meiyou313.minabtranscribe.asr.ModelManager
import io.github.meiyou313.minabtranscribe.asr.TinyAsrNative
import io.github.meiyou313.minabtranscribe.data.AppStorage
import io.github.meiyou313.minabtranscribe.data.TextFormatter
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

class VoiceImeService : InputMethodService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var modelHandle = 0L
    private var sessionHandle = 0L
    private var micJob: Job? = null
    private var isListening = false
    private var statusTv: TextView? = null
    private var micBtn: Button? = null

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.voice_ime_view, null)
        statusTv = view.findViewById(R.id.imeStatusText)
        micBtn = view.findViewById(R.id.imeMicBtn)
        val switchBtn = view.findViewById<Button>(R.id.imeSwitchBtn)
        val bsBtn = view.findViewById<Button>(R.id.imeBackspaceBtn)

        switchBtn.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        bsBtn.setOnClickListener {
            currentInputConnection?.deleteSurroundingText(1, 0)
        }
        micBtn?.setOnClickListener {
            if (!isListening) startDictation() else stopDictation()
        }
        return view
    }

    private fun ensureModelLoaded(): String? {
        if (modelHandle != 0L) return "fa"
        val modelsDir = File(filesDir, "models")
        val vad = File(modelsDir, ModelManager.VAD_FILE)
        val fa = File(modelsDir, "fa.tzf")
        val enFa = File(modelsDir, "en-fa.tzf")
        val chosen = when {
            fa.isFile -> fa to "fa"
            enFa.isFile -> enFa to "en,fa"
            else -> modelsDir.listFiles()?.firstOrNull { it.extension == "tzf" }?.let { it to "" }
        } ?: return null

        if (!vad.isFile) return null
        val para = File(modelsDir, ModelManager.PARA_FILE)
        modelHandle = TinyAsrNative.nativeLoadModel(
            chosen.first.readBytes(),
            vad.readBytes(),
            if (para.isFile) para.readBytes() else null,
            0
        )
        return chosen.second
    }

    private fun startDictation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            statusTv?.text = "اجازه میکروفون را در برنامه Minab فعال کنید"
            return
        }
        scope.launch {
            val langs = withContext(Dispatchers.IO) { ensureModelLoaded() }
            if (langs == null || modelHandle == 0L) {
                statusTv?.text = "ابتدا در برنامه Minab یک مدل دانلود کنید"
                return@launch
            }
            sessionHandle = withContext(Dispatchers.IO) {
                TinyAsrNative.nativeStartSession(modelHandle, langs, 1)
            }
            isListening = true
            micBtn?.text = "⏹ توقف گفتار"
            statusTv?.text = "در حال گوش دادن (آفلاین)..."
            micJob = launch {
                MicRecorder.stream16k().collect { chunk ->
                    val sh = sessionHandle
                    if (sh != 0L) {
                        val bytes = withContext(Dispatchers.Default) {
                            TinyAsrNative.nativePushAudio(sh, chunk)
                        }
                        handleImeEvents(String(bytes, Charsets.UTF_8))
                    }
                }
            }
        }
    }

    private fun stopDictation() {
        scope.launch {
            isListening = false
            micJob?.cancelAndJoin()
            micJob = null
            val sh = sessionHandle
            sessionHandle = 0L
            if (sh != 0L) {
                val bytes = withContext(Dispatchers.IO) { TinyAsrNative.nativeFinishSession(sh) }
                handleImeEvents(String(bytes, Charsets.UTF_8), finalFlush = true)
            }
            currentInputConnection?.finishComposingText()
            micBtn?.text = "🎙️ شروع گفتار (آفلاین)"
            statusTv?.text = "Minab Voice Keyboard (Offline)"
        }
    }

    private fun handleImeEvents(json: String, finalFlush: Boolean = false) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        val ic = currentInputConnection ?: return
        for (i in 0 until arr.length()) {
            val ev = arr.getJSONObject(i)
            when (ev.optString("type")) {
                "commit" -> {
                    val settings = AppStorage(this).loadSettings()
                    val filtered = TextFormatter.postProcess(applySpokenCommands(joinWords(ev.optJSONArray("words"))), settings)
                    if (filtered.isNotEmpty()) {
                        val suffix = if (settings.appendTrailingSpace && !filtered.endsWith(" ")) " " else ""
                        ic.commitText("$filtered$suffix", 1)
                    }
                }
                "partial" -> if (!finalFlush) {
                    val open = joinWords(ev.optJSONArray("open"))
                    val tail = joinWords(ev.optJSONArray("tail"))
                    val draft = "$open $tail".trim()
                    if (draft.isNotEmpty()) ic.setComposingText(draft, 1)
                }
            }
        }
    }

    private fun joinWords(arr: JSONArray?): String {
        if (arr == null) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val w = arr.getJSONObject(i)
            val txt = w.optString("text", "")
            val join = w.optBoolean("join", false)
            if (!join && sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
            sb.append(txt)
        }
        return sb.toString().trim()
    }

    private fun applySpokenCommands(txt: String): String {
        return txt
            .replace("خط جدید", "\n")
            .replace("ویرگول", "،")
            .replace("علامت سوال", "؟")
            .replace("new line", "\n")
            .trim()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (isListening) stopDictation()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        scope.cancel()
        if (modelHandle != 0L) TinyAsrNative.nativeFreeModel(modelHandle)
        super.onDestroy()
    }
}
