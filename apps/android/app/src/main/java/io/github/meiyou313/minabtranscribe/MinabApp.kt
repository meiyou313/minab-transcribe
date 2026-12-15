package io.github.meiyou313.minabtranscribe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.meiyou313.minabtranscribe.asr.AudioDecoder
import io.github.meiyou313.minabtranscribe.asr.MicRecorder
import io.github.meiyou313.minabtranscribe.asr.ModelEntry
import io.github.meiyou313.minabtranscribe.asr.ModelManager
import io.github.meiyou313.minabtranscribe.asr.TinyAsrNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class WordToken(val text: String, val start: Float, val end: Float, val join: Boolean)

private fun parseWords(arr: JSONArray?): List<WordToken> {
    if (arr == null) return emptyList()
    val list = ArrayList<WordToken>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.getJSONObject(i)
        list.add(
            WordToken(
                text = o.optString("text", ""),
                start = o.optDouble("start", 0.0).toFloat(),
                end = o.optDouble("end", 0.0).toFloat(),
                join = o.optBoolean("join", false)
            )
        )
    }
    return list
}

private fun formatWords(words: List<WordToken>): String {
    val sb = StringBuilder()
    for (w in words) {
        if (w.text.isEmpty()) continue
        if (w.text == "\n" || w.text == "\n\n") {
            sb.append(w.text)
            continue
        }
        if (!w.join && sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
        sb.append(w.text)
    }
    return sb.toString().trim()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MinabApp(sharedAudioUri: Uri?, onSharedConsumed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelManager = remember { ModelManager(context) }
    val models by modelManager.models.collectAsState()
    val dlProgress by modelManager.progress.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var isRtl by remember { mutableStateOf(true) }
    var loadedModelId by remember { mutableStateOf<String?>(null) }
    var modelHandle by remember { mutableLongStateOf(0L) }
    var langsInput by remember { mutableStateOf("fa") }
    var statusMessage by remember { mutableStateOf("آماده (آفلاین)") }

    // Live state
    var isRecording by remember { mutableStateOf(false) }
    var micJob by remember { mutableStateOf<Job?>(null) }
    var sessionHandle by remember { mutableLongStateOf(0L) }
    val committedWords = remember { mutableStateListOf<WordToken>() }
    var liveCommittedText by remember { mutableStateOf("") }
    var livePartialText by remember { mutableStateOf("") }

    // File state
    var fileOutputText by remember { mutableStateOf("") }
    var fileMetaText by remember { mutableStateOf("") }
    var isTranscribingFile by remember { mutableStateOf(false) }

    fun applyEventsJson(jsonStr: String) {
        val arr = JSONArray(jsonStr)
        var partialOpen = emptyList<WordToken>()
        var partialTail = emptyList<WordToken>()
        var hasPartial = false
        for (i in 0 until arr.length()) {
            val ev = arr.getJSONObject(i)
            when (ev.optString("type")) {
                "commit" -> committedWords.addAll(parseWords(ev.optJSONArray("words")))
                "replace" -> {
                    committedWords.clear()
                    committedWords.addAll(parseWords(ev.optJSONArray("words")))
                }
                "partial" -> {
                    hasPartial = true
                    partialOpen = parseWords(ev.optJSONArray("open"))
                    partialTail = parseWords(ev.optJSONArray("tail"))
                }
            }
        }
        liveCommittedText = formatWords(committedWords)
        if (hasPartial) livePartialText = formatWords(partialOpen + partialTail)
    }

    suspend fun loadModelEntry(entry: ModelEntry): Boolean {
        if (!entry.installed || !modelManager.isInstalled(ModelManager.VAD_FILE)) {
            statusMessage = "ابتدا مدل و VAD را دانلود کنید"
            return false
        }
        statusMessage = "در حال بارگذاری ${entry.id}..."
        val newHandle = withContext(Dispatchers.IO) {
            val asr = modelManager.modelFile(entry.file).readBytes()
            val vad = modelManager.modelFile(ModelManager.VAD_FILE).readBytes()
            val paraFile = modelManager.modelFile(ModelManager.PARA_FILE)
            val para = if (paraFile.isFile) paraFile.readBytes() else null
            TinyAsrNative.nativeLoadModel(asr, vad, para, 4)
        }
        if (modelHandle != 0L) TinyAsrNative.nativeFreeModel(modelHandle)
        modelHandle = newHandle
        loadedModelId = entry.id
        langsInput = entry.languages.joinToString(",")
        statusMessage = "مدل فعال: ${entry.id}"
        return true
    }

    suspend fun ensureReadyModel(): Boolean {
        if (modelHandle != 0L) return true
        val installed = models.firstOrNull { it.installed } ?: return false
        return loadModelEntry(installed)
    }

    suspend fun transcribeUri(uri: Uri) {
        if (!ensureReadyModel()) {
            selectedTab = 2
            statusMessage = "ابتدا یک مدل (مثلاً فارسی) را دانلود کنید"
            return
        }
        selectedTab = 1
        isTranscribingFile = true
        statusMessage = "در حال رمزگشایی و تبدیل..."
        try {
            val pcm = AudioDecoder.decodeTo16kMono(context, uri)
            val resJson = withContext(Dispatchers.Default) {
                TinyAsrNative.nativeTranscribeFile(modelHandle, pcm, langsInput, 4)
            }
            val obj = JSONObject(resJson)
            fileOutputText = obj.optString("text", "")
            val lang = obj.optString("lang", "")
            val dur = obj.optDouble("duration_sec", 0.0)
            fileMetaText = String.format("%s • %.1fs", lang, dur)
            statusMessage = "تبدیل فایل کامل شد"
        } catch (t: Throwable) {
            statusMessage = "خطا: ${t.message}"
        } finally {
            isTranscribingFile = false
        }
    }

    LaunchedEffect(sharedAudioUri) {
        if (sharedAudioUri != null) {
            transcribeUri(sharedAudioUri)
            onSharedConsumed()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (sessionHandle != 0L) TinyAsrNative.nativeFinishSession(sessionHandle)
            if (modelHandle != 0L) TinyAsrNative.nativeFreeModel(modelHandle)
        }
    }

    fun startMicRecording() {
        scope.launch {
            if (!ensureReadyModel()) {
                selectedTab = 2
                statusMessage = "ابتدا از تب مدل‌ها، مدل فارسی را دانلود کنید"
                return@launch
            }
            sessionHandle = withContext(Dispatchers.IO) {
                TinyAsrNative.nativeStartSession(modelHandle, langsInput, 1)
            }
            isRecording = true
            statusMessage = "در حال گوش دادن (آفلاین)..."
            micJob = launch {
                MicRecorder.stream16k().collect { chunk ->
                    val sh = sessionHandle
                    if (sh != 0L) {
                        val ev = withContext(Dispatchers.Default) {
                            TinyAsrNative.nativePushAudio(sh, chunk)
                        }
                        applyEventsJson(ev)
                    }
                }
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startMicRecording() else statusMessage = "دسترسی میکروفون داده نشد"
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) scope.launch { transcribeUri(uri) }
    }

    val localModelPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val name = queryFileName(context, uri) ?: "imported.tzf"
                modelManager.importLocalFile(uri, name)
                statusMessage = "وارد شد: $name"
            }
        }
    }

    val layoutDir = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text("Minab Transcribe", fontWeight = FontWeight.Bold)
                                Text(statusMessage, style = MaterialTheme.typography.labelSmall)
                            }
                        },
                        actions = {
                            TextButton(onClick = { isRtl = !isRtl }) {
                                Text(if (isRtl) "EN" else "فا")
                            }
                        }
                    )
                },
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            icon = { Icon(Icons.Default.Mic, contentDescription = null) },
                            label = { Text(if (isRtl) "زنده" else "Live") }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = { Icon(Icons.Default.AudioFile, contentDescription = null) },
                            label = { Text(if (isRtl) "فایل/ویس" else "File") }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            icon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                            label = { Text(if (isRtl) "مدل‌ها" else "Models") }
                        )
                    }
                }
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(14.dp)
                ) {
                    when (selectedTab) {
                        0 -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = langsInput,
                                    onValueChange = { langsInput = it },
                                    label = { Text(if (isRtl) "کد زبان (مثلاً fa یا en,fa)" else "Language codes") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Card(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(14.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        Text(
                                            text = liveCommittedText.ifBlank {
                                                if (isRtl) "دکمه ضبط را بزنید و صحبت کنید..." else "Tap Start Mic and speak..."
                                            },
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                        if (livePartialText.isNotBlank()) {
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = livePartialText,
                                                color = MaterialTheme.colorScheme.primary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = {
                                            if (!isRecording) {
                                                val ok = ContextCompat.checkSelfPermission(
                                                    context,
                                                    Manifest.permission.RECORD_AUDIO
                                                ) == PackageManager.PERMISSION_GRANTED
                                                if (ok) startMicRecording()
                                                else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            } else {
                                                scope.launch {
                                                    micJob?.cancel()
                                                    micJob = null
                                                    isRecording = false
                                                    val sh = sessionHandle
                                                    sessionHandle = 0L
                                                    if (sh != 0L) {
                                                        val fin = withContext(Dispatchers.IO) {
                                                            TinyAsrNative.nativeFinishSession(sh)
                                                        }
                                                        applyEventsJson(fin)
                                                    }
                                                    livePartialText = ""
                                                    statusMessage = "توقف ضبط"
                                                }
                                            }
                                        },
                                        colors = if (isRecording) ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error
                                        ) else ButtonDefaults.buttonColors(),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                            contentDescription = null
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (isRecording) (if (isRtl) "توقف" else "Stop") else (if (isRtl) "شروع ضبط" else "Start Mic"))
                                    }
                                    FilledTonalIconButton(onClick = { copyText(context, liveCommittedText) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy")
                                    }
                                    FilledTonalIconButton(onClick = { shareText(context, liveCommittedText) }) {
                                        Icon(Icons.Default.Share, contentDescription = "Share")
                                    }
                                }
                            }
                        }

                        1 -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { audioPickerLauncher.launch(arrayOf("audio/*", "video/*")) },
                                    enabled = !isTranscribingFile,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.AudioFile, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (isRtl) "انتخاب فایل صوتی / ویس تلگرام / ویدیو" else "Pick Audio / Voice / Video")
                                }
                                if (isTranscribingFile) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                if (fileMetaText.isNotBlank()) {
                                    Text(fileMetaText, style = MaterialTheme.typography.labelMedium)
                                }
                                Card(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                ) {
                                    Text(
                                        text = fileOutputText.ifBlank {
                                            if (isRtl) "می‌توانید ویس تلگرام را با Share مستقیم به Minab Transcribe بفرستید." else "Or Share any Telegram voice note directly to Minab Transcribe."
                                        },
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(14.dp)
                                            .verticalScroll(rememberScrollState())
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { copyText(context, fileOutputText) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (isRtl) "کپی" else "Copy")
                                    }
                                    OutlinedButton(
                                        onClick = { shareText(context, fileOutputText) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.Share, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (isRtl) "اشتراک‌گذاری" else "Share")
                                    }
                                }
                            }
                        }

                        2 -> {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { localModelPicker.launch(arrayOf("*/*")) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (isRtl) "وارد کردن مدل محلی (.tzf / .gz)" else "Import Local Model (.tzf / .gz)")
                                }
                                if (dlProgress.active) {
                                    Column {
                                        Text(
                                            "${dlProgress.item}: ${dlProgress.downloadedBytes / 1_048_576} MB",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                        if (dlProgress.totalBytes > 0) {
                                            LinearProgressIndicator(
                                                progress = {
                                                    (dlProgress.downloadedBytes.toFloat() / dlProgress.totalBytes.toFloat())
                                                        .coerceIn(0f, 1f)
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                    }
                                }
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(models, key = { it.id }) { m ->
                                        Card(modifier = Modifier.fillMaxWidth()) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(12.dp)
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(if (isRtl) m.nameFa else m.nameEn, fontWeight = FontWeight.SemiBold)
                                                    Text(
                                                        "${m.id} • ${m.sizeMb} MB",
                                                        style = MaterialTheme.typography.labelSmall
                                                    )
                                                }
                                                if (m.installed) {
                                                    TextButton(onClick = {
                                                        scope.launch { loadModelEntry(m) }
                                                    }) {
                                                        Text(if (loadedModelId == m.id) (if (isRtl) "فعال" else "Active") else (if (isRtl) "بارگذاری" else "Load"))
                                                    }
                                                    IconButton(onClick = { modelManager.deleteModel(m) }) {
                                                        Icon(Icons.Default.Delete, contentDescription = "Delete")
                                                    }
                                                } else {
                                                    Button(
                                                        onClick = {
                                                            scope.launch {
                                                                runCatching { modelManager.downloadModel(m) }
                                                                    .onSuccess { loadModelEntry(m) }
                                                                    .onFailure { statusMessage = "خطای دانلود: ${it.message}" }
                                                            }
                                                        },
                                                        enabled = !dlProgress.active
                                                    ) {
                                                        Text(if (isRtl) "دانلود" else "Download")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun copyText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Minab Transcribe", text))
}

private fun shareText(context: Context, text: String) {
    if (text.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Share Transcript"))
}

private fun queryFileName(context: Context, uri: Uri): String? {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
    }
    return uri.lastPathSegment
}
