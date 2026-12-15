package io.github.meiyou313.minabtranscribe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.meiyou313.minabtranscribe.asr.*
import io.github.meiyou313.minabtranscribe.data.*
import io.github.meiyou313.minabtranscribe.service.TranscriptionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val APP_VERSION = "0.1.1"

data class WordToken(val text: String, val start: Float, val end: Float, val join: Boolean)

private fun parseWords(arr: JSONArray?): List<WordToken> {
    if (arr == null) return emptyList()
    return (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        WordToken(
            text = o.optString("text", ""),
            start = o.optDouble("start", 0.0).toFloat(),
            end = o.optDouble("end", 0.0).toFloat(),
            join = o.optBoolean("join", false)
        )
    }
}

private fun formatWords(words: List<WordToken>): String {
    val sb = StringBuilder()
    for (w in words) {
        if (w.text.isEmpty()) continue
        if (w.text == "\n" || w.text == "\n\n") {
            sb.append(w.text); continue
        }
        if (!w.join && sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
        sb.append(w.text)
    }
    return sb.toString().trim()
}

private fun fmtTime(sec: Float, sep: String): String {
    val msTotal = (sec.coerceAtLeast(0f) * 1000f).roundToInt()
    val h = msTotal / 3_600_000
    val m = (msTotal % 3_600_000) / 60_000
    val s = (msTotal % 60_000) / 1000
    val ms = msTotal % 1000
    return "%02d:%02d:%02d%s%03d".format(h, m, s, sep, ms)
}

private fun buildCaptions(words: List<WordToken>, vtt: Boolean): String {
    val cues = ArrayList<Triple<Float, Float, String>>()
    val cur = ArrayList<WordToken>()
    var len = 0
    fun flush() {
        if (cur.isEmpty()) return
        val start = cur.first().start
        val end = cur.last().end.coerceAtLeast(start + 0.25f)
        cues.add(Triple(start, end, formatWords(cur)))
        cur.clear(); len = 0
    }
    for (w in words) {
        if (w.text == "\n" || w.text == "\n\n") { flush(); continue }
        if (cur.isNotEmpty() && (w.start - cur.last().end > 1.2f || len >= 54 || cur.size >= 10)) flush()
        len += w.text.length + 1
        cur.add(w)
        if (w.text.endsWith(".") || w.text.endsWith("؟") || w.text.endsWith("?") || w.text.endsWith("!")) flush()
    }
    flush()
    val sep = if (vtt) "." else ","
    val sb = StringBuilder(if (vtt) "WEBVTT\n\n" else "")
    cues.forEachIndexed { idx, (st, en, txt) ->
        if (!vtt) sb.append("${idx + 1}\n")
        sb.append("${fmtTime(st, sep)} --> ${fmtTime(en, sep)}\n$txt\n\n")
    }
    return sb.toString()
}

private fun accentColor(name: String): Color = when (name) {
    "indigo" -> Color(0xFF6366F1)
    "emerald" -> Color(0xFF10B981)
    "rose" -> Color(0xFFF43F5E)
    "amber" -> Color(0xFFF59E0B)
    else -> Color(0xFF14B8A6)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MinabApp(sharedAudioUri: Uri?, onSharedConsumed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = remember { AppStorage(context) }
    val modelManager = remember { ModelManager(context) }
    val models by modelManager.models.collectAsState()
    val lidInstalled by modelManager.lidInstalled.collectAsState()
    val dlProgress by modelManager.progress.collectAsState()

    var settings by remember { mutableStateOf(storage.loadSettings()) }
    var history by remember { mutableStateOf(storage.loadHistory()) }
    var currentSection by remember { mutableStateOf("live") }
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var loadedModelId by remember { mutableStateOf<String?>(null) }
    var modelHandle by remember { mutableLongStateOf(0L) }
    var lidHandle by remember { mutableLongStateOf(0L) }
    var langsInput by remember { mutableStateOf("fa") }
    var qualityBeam by remember { mutableIntStateOf(settings.defaultQuality) }
    var statusMessage by remember { mutableStateOf("آماده (آفلاین)") }

    // Live state
    var isRecording by remember { mutableStateOf(false) }
    var micLevel by remember { mutableFloatStateOf(0f) }
    var micJob by remember { mutableStateOf<Job?>(null) }
    var sessionHandle by remember { mutableLongStateOf(0L) }
    var sessionPrefix by remember { mutableStateOf("") }
    val sessionWords = remember { mutableStateListOf<WordToken>() }
    val allLiveWords = remember { mutableStateListOf<WordToken>() }
    var liveEditorText by remember { mutableStateOf("") }
    var livePartialText by remember { mutableStateOf("") }

    // File state
    var fileEditorText by remember { mutableStateOf("") }
    var fileMetaText by remember { mutableStateOf("") }
    val fileWords = remember { mutableStateListOf<WordToken>() }
    var isTranscribingFile by remember { mutableStateOf(false) }

    // Search & logs & updates
    var modelSearch by remember { mutableStateOf("") }
    var historySearch by remember { mutableStateOf("") }
    var faqSearch by remember { mutableStateOf("") }
    var logsText by remember { mutableStateOf(storage.readLogs()) }
    var updateInfo by remember { mutableStateOf<UpdateResult?>(null) }
    var updateMsg by remember { mutableStateOf("") }

    val tr = { key: String -> storage.tr(settings.uiLang, key) }
    val activeUiLang = storage.languages.firstOrNull { it.code == settings.uiLang } ?: storage.languages.first()
    val fontId = remember { context.resources.getIdentifier("vazirmatn", "font", context.packageName) }
    val appTypography = remember(fontId) {
        if (fontId != 0) Typography().let { base ->
            val fam = FontFamily(Font(fontId))
            base.copy(
                bodyLarge = base.bodyLarge.copy(fontFamily = fam),
                bodyMedium = base.bodyMedium.copy(fontFamily = fam),
                titleLarge = base.titleLarge.copy(fontFamily = fam),
                labelLarge = base.labelLarge.copy(fontFamily = fam)
            )
        } else Typography()
    }

    fun updateSettings(newS: AppSettings) {
        settings = newS
        storage.saveSettings(newS)
    }

    fun applyEventsJson(jsonStr: String) {
        val arr = runCatching { JSONArray(jsonStr) }.getOrNull() ?: return
        var partialOpen = emptyList<WordToken>()
        var partialTail = emptyList<WordToken>()
        var hasPartial = false
        for (i in 0 until arr.length()) {
            val ev = arr.getJSONObject(i)
            when (ev.optString("type")) {
                "commit" -> sessionWords.addAll(parseWords(ev.optJSONArray("words")))
                "replace" -> {
                    sessionWords.clear()
                    sessionWords.addAll(parseWords(ev.optJSONArray("words")))
                }
                "partial" -> {
                    hasPartial = true
                    partialOpen = parseWords(ev.optJSONArray("open"))
                    partialTail = parseWords(ev.optJSONArray("tail"))
                }
            }
        }
        val cur = TextFormatter.normalizePersian(formatWords(sessionWords), settings.persianNormalizer)
        liveEditorText = listOf(sessionPrefix, cur).filter { it.isNotBlank() }.joinToString("\n")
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
            TinyAsrNative.nativeLoadModel(asr, vad, para, 0)
        }
        if (modelHandle != 0L) TinyAsrNative.nativeFreeModel(modelHandle)
        modelHandle = newHandle
        loadedModelId = entry.id
        langsInput = entry.languages.joinToString(",")
        statusMessage = "${entry.flags} ${entry.id}"
        storage.log("INFO", "model", "Loaded ${entry.id}")
        return true
    }

    suspend fun ensureReadyModel(): Boolean {
        if (modelHandle != 0L) return true
        val preferred = models.firstOrNull { it.id == settings.defaultModel && it.installed }
            ?: models.firstOrNull { it.installed } ?: return false
        return loadModelEntry(preferred)
    }

    suspend fun transcribeUri(uri: Uri) {
        if (!ensureReadyModel()) {
            currentSection = "models"
            statusMessage = "ابتدا از بخش مدل‌ها، یک مدل دانلود کنید"
            return
        }
        currentSection = "file"
        isTranscribingFile = true
        statusMessage = "در حال تبدیل آفلاین..."
        val title = queryFileName(context, uri) ?: "Audio"
        TranscriptionService.start(context, title)
        try {
            val pcm = AudioDecoder.decodeTo16kMono(context, uri)
            val bytes = withContext(Dispatchers.Default) {
                TinyAsrNative.nativeTranscribeFile(modelHandle, pcm, langsInput, qualityBeam)
            }
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            val words = parseWords(obj.optJSONArray("words"))
            fileWords.clear(); fileWords.addAll(words)
            val text = TextFormatter.normalizePersian(obj.optString("text", ""), settings.persianNormalizer)
            fileEditorText = text
            val lang = obj.optString("lang", "")
            val dur = obj.optDouble("duration_sec", 0.0)
            fileMetaText = String.format("%s • %.1fs", lang, dur)
            statusMessage = "تبدیل کامل شد"
            history = storage.addHistory(
                HistoryItem(
                    id = "${System.currentTimeMillis()}",
                    createdAt = System.currentTimeMillis(),
                    title = title,
                    modelId = loadedModelId ?: "",
                    lang = lang,
                    text = text,
                    srt = buildCaptions(words, false),
                    vtt = buildCaptions(words, true)
                )
            )
            storage.log("INFO", "file", "Transcribed $title (${dur}s, beam=$qualityBeam)")
        } catch (t: Throwable) {
            storage.log("ERROR", "file", t.message ?: "error")
            statusMessage = "خطا: ${t.message}"
        } finally {
            TranscriptionService.stop(context)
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
            if (lidHandle != 0L) TinyAsrNative.nativeFreeLid(lidHandle)
        }
    }

    fun startMicRecording() {
        scope.launch {
            if (!ensureReadyModel()) {
                currentSection = "models"
                statusMessage = "ابتدا یک مدل را دانلود کنید"
                return@launch
            }
            sessionPrefix = liveEditorText.trim()
            sessionWords.clear()
            sessionHandle = withContext(Dispatchers.IO) {
                TinyAsrNative.nativeStartSession(modelHandle, langsInput, 1)
            }
            isRecording = true
            statusMessage = tr("status_rec")
            micJob = launch {
                MicRecorder.stream16k().collect { chunk ->
                    var sum = 0f
                    for (s in chunk) sum += s * s
                    micLevel = (sqrt(sum / chunk.size.coerceAtLeast(1)) * 5f).coerceIn(0f, 1f)
                    val sh = sessionHandle
                    if (sh != 0L) {
                        val bytes = withContext(Dispatchers.Default) {
                            TinyAsrNative.nativePushAudio(sh, chunk)
                        }
                        applyEventsJson(String(bytes, Charsets.UTF_8))
                    }
                }
            }
        }
    }

    suspend fun stopMicRecording() {
        isRecording = false
        micLevel = 0f
        micJob?.cancelAndJoin()
        micJob = null
        val sh = sessionHandle
        sessionHandle = 0L
        if (sh != 0L) {
            val bytes = withContext(Dispatchers.IO) { TinyAsrNative.nativeFinishSession(sh) }
            applyEventsJson(String(bytes, Charsets.UTF_8))
        }
        allLiveWords.addAll(sessionWords)
        livePartialText = ""
        statusMessage = "آماده"
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMicRecording() else statusMessage = "دسترسی میکروفون داده نشد"
    }
    val audioPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { transcribeUri(uri) }
    }
    val lidAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                if (!lidInstalled) { statusMessage = "ابتدا TinyLID را از بخش مدل‌ها دانلود کنید"; return@launch }
                val pcm = AudioDecoder.decodeTo16kMono(context, uri)
                val jsonBytes = withContext(Dispatchers.Default) {
                    if (lidHandle == 0L) {
                        val lb = modelManager.modelFile(ModelManager.LID_FILE).readBytes()
                        val vb = modelManager.modelFile(ModelManager.VAD_FILE).takeIf { it.isFile }?.readBytes()
                        lidHandle = TinyAsrNative.nativeLoadLid(lb, vb)
                    }
                    TinyAsrNative.nativeIdentifyLanguage(lidHandle, pcm)
                }
                val guesses = JSONArray(String(jsonBytes, Charsets.UTF_8))
                if (guesses.length() > 0) {
                    val top = guesses.getJSONObject(0).getString("lang")
                    langsInput = top
                    statusMessage = "زبان تشخیص‌داده‌شده: $top"
                }
            }
        }
    }
    val localModelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val name = queryFileName(context, uri) ?: "imported.tzf"
                modelManager.importLocalFile(uri, name)
                statusMessage = "وارد شد: $name"
            }
        }
    }

    val sysDark = isSystemInDarkTheme()
    val useDark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> sysDark
    }
    val primary = accentColor(settings.accent)
    val colors = if (useDark) {
        darkColorScheme(primary = primary, background = Color(0xFF090D12), surface = Color(0xFF111822))
    } else {
        lightColorScheme(primary = primary, background = Color(0xFFF3F6FA), surface = Color.White)
    }

    val layoutDir = if (activeUiLang.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
        MaterialTheme(colorScheme = colors, typography = appTypography) {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(modifier = Modifier.width(270.dp)) {
                        Text(
                            "Minab Transcribe",
                            fontWeight = FontWeight.ExtraBold,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(16.dp)
                        )
                        val sections = listOf(
                            "live" to tr("nav_live"),
                            "file" to tr("nav_file"),
                            "history" to tr("nav_history"),
                            "models" to tr("nav_models"),
                            "theme" to tr("nav_theme"),
                            "bugs" to tr("nav_bugs"),
                            "faq" to tr("nav_faq"),
                            "about" to tr("nav_about")
                        )
                        sections.forEach { (id, label) ->
                            NavigationDrawerItem(
                                label = { Text(label) },
                                selected = currentSection == id,
                                onClick = {
                                    currentSection = id
                                    if (id == "bugs") logsText = storage.readLogs()
                                    scope.launch { drawerState.close() }
                                },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            ) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(painterResource(R.drawable.ic_menu), contentDescription = "Menu")
                                }
                            },
                            title = {
                                Column {
                                    Text("Minab Transcribe", fontWeight = FontWeight.Bold)
                                    Text(statusMessage, style = MaterialTheme.typography.labelSmall)
                                }
                            },
                            actions = {
                                TextButton(onClick = {
                                    val next = if (settings.themeMode == "dark") "light" else "dark"
                                    updateSettings(settings.copy(themeMode = next))
                                }) {
                                    Text(if (useDark) "☀️" else "🌙")
                                }
                                TextButton(onClick = {
                                    val next = if (settings.uiLang == "fa") "en" else "fa"
                                    updateSettings(settings.copy(uiLang = next))
                                }) {
                                    Text(activeUiLang.flag)
                                }
                            }
                        )
                    }
                ) { padding ->
                    Box(modifier = Modifier.fillMaxSize().padding(padding).padding(14.dp)) {
                        when (currentSection) {
                            "live" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = langsInput,
                                        onValueChange = { langsInput = it },
                                        label = { Text("Lang") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = {
                                        liveEditorText = ""; livePartialText = ""
                                        sessionPrefix = ""; sessionWords.clear(); allLiveWords.clear()
                                    }) { Text(tr("btn_clear")) }
                                }
                                LinearProgressIndicator(progress = { micLevel }, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(
                                    value = liveEditorText + (if (livePartialText.isNotBlank()) "\n$livePartialText" else ""),
                                    onValueChange = { liveEditorText = it },
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = settings.fontSize.sp),
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            if (!isRecording) {
                                                val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                                if (ok) startMicRecording() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            } else {
                                                scope.launch { stopMicRecording() }
                                            }
                                        },
                                        colors = if (isRecording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(painterResource(if (isRecording) R.drawable.ic_stop else R.drawable.ic_mic), contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (isRecording) tr("btn_stop_mic") else tr("btn_start_mic"))
                                    }
                                    FilledTonalIconButton(onClick = { copyText(context, liveEditorText) }) {
                                        Icon(painterResource(R.drawable.ic_copy), contentDescription = "Copy")
                                    }
                                    FilledTonalIconButton(onClick = { shareText(context, liveEditorText) }) {
                                        Icon(painterResource(R.drawable.ic_share), contentDescription = "Share")
                                    }
                                    FilledTonalButton(onClick = {
                                        if (liveEditorText.isNotBlank()) {
                                            history = storage.addHistory(
                                                HistoryItem(
                                                    id = "${System.currentTimeMillis()}",
                                                    createdAt = System.currentTimeMillis(),
                                                    title = "Live Mic",
                                                    modelId = loadedModelId ?: "",
                                                    lang = langsInput,
                                                    text = liveEditorText,
                                                    srt = buildCaptions(allLiveWords, false),
                                                    vtt = buildCaptions(allLiveWords, true)
                                                )
                                            )
                                            statusMessage = "در تاریخچه ذخیره شد"
                                        }
                                    }) { Text("💾") }
                                }
                            }

                            "file" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(1 to "Fast", 2 to "Bal", 4 to "Acc", 8 to "Ultra").forEach { (b, lbl) ->
                                        FilterChip(
                                            selected = qualityBeam == b,
                                            onClick = { qualityBeam = b },
                                            label = { Text(lbl) }
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { audioPickerLauncher.launch(arrayOf("audio/*", "video/*")) },
                                        enabled = !isTranscribingFile,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(painterResource(R.drawable.ic_file), contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(tr("nav_file"))
                                    }
                                    OutlinedButton(onClick = { lidAudioPicker.launch(arrayOf("audio/*", "video/*")) }) {
                                        Text("TinyLID")
                                    }
                                    if (isTranscribingFile) {
                                        Button(
                                            onClick = { TinyAsrNative.nativeCancelFile() },
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                        ) { Text(tr("btn_cancel")) }
                                    }
                                }
                                if (isTranscribingFile) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                if (fileMetaText.isNotBlank()) Text(fileMetaText, style = MaterialTheme.typography.labelMedium)
                                OutlinedTextField(
                                    value = fileEditorText,
                                    onValueChange = { fileEditorText = it },
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = settings.fontSize.sp),
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = { copyText(context, fileEditorText) }) { Text(tr("btn_copy")) }
                                    OutlinedButton(onClick = { shareText(context, fileEditorText) }) { Text("TXT") }
                                    OutlinedButton(onClick = { shareText(context, buildCaptions(fileWords, false)) }) { Text("SRT") }
                                    OutlinedButton(onClick = { shareText(context, buildCaptions(fileWords, true)) }) { Text("VTT") }
                                }
                            }

                            "history" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = historySearch,
                                        onValueChange = { historySearch = it },
                                        placeholder = { Text(tr("search_placeholder")) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedButton(onClick = { storage.clearHistory(); history = emptyList() }) {
                                        Text(tr("btn_clear_history"))
                                    }
                                }
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val filtered = history.filter {
                                        historySearch.isBlank() || it.title.contains(historySearch, true) || it.text.contains(historySearch, true)
                                    }
                                    items(filtered, key = { it.id }) { item ->
                                        Card(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("${item.title} • ${item.modelId}", fontWeight = FontWeight.Bold)
                                                Text(item.text, maxLines = 4)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    TextButton(onClick = { copyText(context, item.text) }) { Text(tr("btn_copy")) }
                                                    TextButton(onClick = { shareText(context, item.text) }) { Text("Share") }
                                                    TextButton(onClick = { history = storage.deleteHistory(item.id) }) { Text(tr("btn_delete")) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "models" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = modelSearch,
                                        onValueChange = { modelSearch = it },
                                        placeholder = { Text(tr("search_placeholder")) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedButton(onClick = { localModelPicker.launch(arrayOf("*/*")) }) {
                                        Text(".tzf/.gz")
                                    }
                                }
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text("TinyLID (78 Languages • 3.7 MB)", modifier = Modifier.weight(1f))
                                        if (lidInstalled) {
                                            TextButton(onClick = { modelManager.deleteLid() }) { Text(tr("btn_delete")) }
                                        } else {
                                            Button(onClick = { scope.launch { modelManager.downloadLid() } }, enabled = !dlProgress.active) {
                                                Text(tr("btn_download"))
                                            }
                                        }
                                    }
                                }
                                if (dlProgress.active) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f)) {
                                            Text("${dlProgress.item}: ${dlProgress.downloadedBytes / 1_048_576} MB")
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        OutlinedButton(onClick = { modelManager.cancelDownload() }) { Text(tr("btn_cancel")) }
                                    }
                                }
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val filtered = models.filter {
                                        modelSearch.isBlank() ||
                                            it.id.contains(modelSearch, true) ||
                                            it.nameFa.contains(modelSearch, true) ||
                                            it.nameEn.contains(modelSearch, true)
                                    }
                                    items(filtered, key = { it.id }) { m ->
                                        Card(Modifier.fillMaxWidth()) {
                                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("${m.flags} ${if (activeUiLang.code == "fa") m.nameFa else m.nameEn}", fontWeight = FontWeight.SemiBold)
                                                    Text("${m.id} • ${m.sizeMb} MB", style = MaterialTheme.typography.labelSmall)
                                                }
                                                if (m.installed) {
                                                    TextButton(onClick = { scope.launch { loadModelEntry(m) } }) {
                                                        Text(if (loadedModelId == m.id) tr("btn_active") else tr("btn_load"))
                                                    }
                                                    IconButton(onClick = {
                                                        modelManager.deleteModel(m)
                                                        if (loadedModelId == m.id) {
                                                            TinyAsrNative.nativeFreeModel(modelHandle)
                                                            modelHandle = 0L; loadedModelId = null
                                                        }
                                                    }) { Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete") }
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
                                                    ) { Text(tr("btn_download")) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "theme" -> Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            ) {
                                Text(tr("theme_mode"), fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("system" to tr("theme_system"), "dark" to tr("theme_dark"), "light" to tr("theme_light")).forEach { (mode, lbl) ->
                                        FilterChip(selected = settings.themeMode == mode, onClick = { updateSettings(settings.copy(themeMode = mode)) }, label = { Text(lbl) })
                                    }
                                }
                                Text(tr("accent_color"), fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    listOf("teal", "indigo", "emerald", "rose", "amber").forEach { acc ->
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(accentColor(acc))
                                                .border(2.dp, if (settings.accent == acc) MaterialTheme.colorScheme.onBackground else Color.Transparent, CircleShape)
                                                .clickable { updateSettings(settings.copy(accent = acc)) }
                                        )
                                    }
                                }
                                Text("${tr("font_size")}: ${settings.fontSize}sp", fontWeight = FontWeight.Bold)
                                Slider(
                                    value = settings.fontSize.toFloat(),
                                    onValueChange = { updateSettings(settings.copy(fontSize = it.roundToInt())) },
                                    valueRange = 13f..22f
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.persianNormalizer,
                                        onCheckedChange = { updateSettings(settings.copy(persianNormalizer = it)) }
                                    )
                                    Text(tr("persian_norm"))
                                }
                                Text(tr("ui_language"), fontWeight = FontWeight.Bold)
                                storage.languages.chunked(2).forEach { rowLangs ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        rowLangs.forEach { l ->
                                            FilterChip(
                                                selected = settings.uiLang == l.code,
                                                onClick = { updateSettings(settings.copy(uiLang = l.code)) },
                                                label = { Text("${l.flag} ${l.name}") },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }

                            "bugs" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { shareText(context, logsText) }) { Text(tr("btn_download_log")) }
                                    OutlinedButton(onClick = { copyText(context, logsText) }) { Text(tr("btn_copy")) }
                                    OutlinedButton(onClick = { storage.clearLogs(); logsText = "" }) { Text(tr("btn_clear_log")) }
                                }
                                Card(Modifier.weight(1f).fillMaxWidth()) {
                                    Text(
                                        text = logsText.ifBlank { "No logs yet." },
                                        modifier = Modifier.padding(12.dp).verticalScroll(rememberScrollState()),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }

                            "faq" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = faqSearch,
                                    onValueChange = { faqSearch = it },
                                    placeholder = { Text(tr("search_placeholder")) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                val cats = activeUiLang.faq.ifEmpty { storage.languages.first { it.code == "en" }.faq }
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(cats) { cat ->
                                        val items = cat.items.filter { faqSearch.isBlank() || it.q.contains(faqSearch, true) || it.a.contains(faqSearch, true) }
                                        if (items.isNotEmpty()) {
                                            Card(Modifier.fillMaxWidth()) {
                                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(cat.category, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                                    items.forEach { it ->
                                                        Text(it.q, fontWeight = FontWeight.SemiBold)
                                                        Text(it.a, style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "about" -> Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth().padding(16.dp)
                            ) {
                                Text("Minab Transcribe v$APP_VERSION", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                Text(tr("subtitle"))
                                Button(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                                }) { Text("تنظیم کیبورد صوتی آفلاین (Voice Keyboard)") }
                                Button(onClick = {
                                    scope.launch {
                                        updateMsg = tr("update_checking")
                                        runCatching { storage.checkForUpdates(APP_VERSION) }
                                            .onSuccess {
                                                updateInfo = it
                                                updateMsg = if (it.hasUpdate) "${tr("update_available")} v${it.latestVersion}" else "✅ ${tr("update_latest")} (v${it.currentVersion})"
                                            }
                                            .onFailure { updateMsg = "Error: ${it.message}" }
                                    }
                                }) { Text(tr("btn_check_update")) }
                                if (updateMsg.isNotBlank()) Text(updateMsg)
                                updateInfo?.takeIf { it.hasUpdate }?.let { info ->
                                    OutlinedButton(onClick = {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl)))
                                    }) { Text("Download v${info.latestVersion}") }
                                }
                                Text("Engine: dkaraush/tinyasr • GPL-3.0-or-later", style = MaterialTheme.typography.labelSmall)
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
