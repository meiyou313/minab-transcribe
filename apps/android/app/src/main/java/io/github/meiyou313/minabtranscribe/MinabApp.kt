package io.github.meiyou313.minabtranscribe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.meiyou313.minabtranscribe.asr.*
import io.github.meiyou313.minabtranscribe.data.*
import io.github.meiyou313.minabtranscribe.service.TranscriptionService
import io.github.meiyou313.minabtranscribe.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val APP_VERSION = "0.1.2"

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

private fun playBeep(enabled: Boolean, start: Boolean) {
    if (!enabled) return
    runCatching {
        val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
        tg.startTone(if (start) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 90)
    }
}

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
    var currentTab by remember { mutableStateOf("home") }
    var settingsSubPage by remember { mutableStateOf(SettingsSubPage.MENU) }

    var loadedModelId by remember { mutableStateOf<String?>(null) }
    var modelHandle by remember { mutableLongStateOf(0L) }
    var lidHandle by remember { mutableLongStateOf(0L) }
    var langsInput by remember { mutableStateOf("fa") }
    var qualityBeam by remember { mutableIntStateOf(settings.defaultQuality) }
    var statusMessage by remember { mutableStateOf("") }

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

    // Logs & updates
    var logsText by remember { mutableStateOf(storage.readLogs()) }
    var updateInfo by remember { mutableStateOf<UpdateResult?>(null) }
    var updateMsg by remember { mutableStateOf("") }

    val tr = { key: String -> storage.tr(settings.uiLang, key) }
    val activeUiLang = storage.languages.firstOrNull { it.code == settings.uiLang } ?: storage.languages.first()
    val fontId = remember { context.resources.getIdentifier("vazirmatn", "font", context.packageName) }
    val appTypography = remember(fontId) {
        buildTypography(if (fontId != 0) FontFamily(Font(fontId)) else null)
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
        val cur = TextFormatter.postProcess(formatWords(sessionWords), settings)
        liveEditorText = listOf(sessionPrefix, cur).filter { it.isNotBlank() }.joinToString("\n")
        if (hasPartial) livePartialText = formatWords(partialOpen + partialTail)
    }

    suspend fun loadModelEntry(entry: ModelEntry): Boolean {
        if (!entry.installed || !modelManager.isInstalled(ModelManager.VAD_FILE)) {
            statusMessage = tr("model_load_hint")
            return false
        }
        statusMessage = "Loading ${entry.id}..."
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
        updateSettings(settings.copy(defaultModel = entry.id))
        statusMessage = entry.id
        storage.log("INFO", "model", "Loaded ${entry.id}")
        return true
    }

    suspend fun ensureReadyModel(): Boolean {
        if (modelHandle != 0L) return true
        val preferred = models.firstOrNull { it.id == settings.defaultModel && it.installed }
            ?: models.firstOrNull { it.installed } ?: return false
        return loadModelEntry(preferred)
    }

    LaunchedEffect(models) {
        if (modelHandle == 0L) {
            val ready = models.firstOrNull { it.id == settings.defaultModel && it.installed }
                ?: models.firstOrNull { it.installed }
            if (ready != null) {
                runCatching { loadModelEntry(ready) }
            }
        }
    }

    suspend fun transcribeUri(uri: Uri) {
        if (!ensureReadyModel()) {
            currentTab = "models"
            statusMessage = tr("model_load_hint")
            return
        }
        currentTab = "files"
        isTranscribingFile = true
        statusMessage = "Transcribing..."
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
            val locallyFiltered = TextFormatter.postProcess(obj.optString("text", ""), settings)
            val text = storage.runLlmPostProcess(settings, locallyFiltered)
            fileEditorText = text
            val lang = obj.optString("lang", "")
            val dur = obj.optDouble("duration_sec", 0.0)
            fileMetaText = String.format("%s · %.1fs", lang, dur)
            statusMessage = tr("status_ready")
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
            statusMessage = "Error: ${t.message}"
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
                currentTab = "models"
                statusMessage = tr("model_load_hint")
                return@launch
            }
            sessionPrefix = liveEditorText.trim()
            sessionWords.clear()
            sessionHandle = withContext(Dispatchers.IO) {
                TinyAsrNative.nativeStartSession(modelHandle, langsInput, qualityBeam.coerceIn(1, 2))
            }
            isRecording = true
            playBeep(settings.audioFeedback, true)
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
        if (settings.llmEnabled) {
            val sessionPhrase = TextFormatter.postProcess(formatWords(sessionWords), settings)
            if (sessionPhrase.isNotBlank()) {
                val aiCleaned = storage.runLlmPostProcess(settings, sessionPhrase)
                liveEditorText = listOf(sessionPrefix, aiCleaned).filter { it.isNotBlank() }.joinToString("\n")
            }
        }
        allLiveWords.addAll(sessionWords)
        livePartialText = ""
        playBeep(settings.audioFeedback, false)
        statusMessage = tr("status_ready")
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMicRecording() else statusMessage = "Microphone permission required"
    }
    val audioPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { transcribeUri(uri) }
    }
    val lidAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                if (!lidInstalled) {
                    currentTab = "models"
                    statusMessage = "Download TinyLID first"
                    return@launch
                }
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
                    statusMessage = "Detected: $top"
                }
            }
        }
    }
    val localModelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val name = queryFileName(context, uri) ?: "imported.tzf"
                modelManager.importLocalFile(uri, name)
                statusMessage = "Imported $name"
            }
        }
    }

    val sysDark = isSystemInDarkTheme()
    val useDark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> sysDark
    }
    val palette = remember(useDark, settings.accent) { buildMinabPalette(useDark, settings.accent) }
    val colorScheme = remember(palette) { buildColorScheme(palette) }

    val activeModelEntry = models.firstOrNull { it.id == loadedModelId }
    val installedModels = models.filter { it.installed }
    val installedMb = installedModels.sumOf { it.sizeMb }

    // Always fixed LTR layout regardless of selected language
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        MaterialTheme(colorScheme = colorScheme, typography = appTypography) {
            Scaffold(
                containerColor = palette.bg,
                bottomBar = {
                    NavigationBar(
                        containerColor = palette.navBg,
                        tonalElevation = 0.dp
                    ) {
                        val navItems = listOf(
                            Triple("home", tr("nav_live"), R.drawable.ic_home),
                            Triple("files", tr("nav_file"), R.drawable.ic_file),
                            Triple("models", tr("nav_models"), R.drawable.ic_models),
                            Triple("settings", tr("nav_settings"), R.drawable.ic_settings),
                        )
                        navItems.forEach { (id, label, iconRes) ->
                            val selected = currentTab == id
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    currentTab = id
                                    if (id == "settings" && settingsSubPage == SettingsSubPage.BUGS) {
                                        logsText = storage.readLogs()
                                    }
                                },
                                icon = {
                                    Icon(
                                        painter = painterResource(iconRes),
                                        contentDescription = label,
                                        modifier = Modifier.size(21.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        maxLines = 1
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.accent,
                                    selectedTextColor = palette.textPrimary,
                                    indicatorColor = palette.navIndicator,
                                    unselectedIconColor = palette.textMuted,
                                    unselectedTextColor = palette.textMuted
                                )
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.bg)
                        .padding(innerPadding)
                ) {
                    when (currentTab) {
                        "home" -> HomeScreen(
                            palette = palette,
                            activeUiLang = activeUiLang,
                            activeModel = activeModelEntry,
                            installedCount = installedModels.size,
                            totalModelsCount = models.size,
                            installedMb = installedMb,
                            isRecording = isRecording,
                            micLevel = micLevel,
                            qualityBeam = qualityBeam,
                            liveText = liveEditorText,
                            partialText = livePartialText,
                            statusMessage = statusMessage,
                            fontSize = settings.fontSize,
                            tr = tr,
                            onToggleRecord = {
                                if (!isRecording) {
                                    val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (ok) startMicRecording() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                } else {
                                    scope.launch { stopMicRecording() }
                                }
                            },
                            onCycleQuality = {
                                qualityBeam = when (qualityBeam) {
                                    1 -> 2
                                    2 -> 4
                                    4 -> 8
                                    else -> 1
                                }
                                updateSettings(settings.copy(defaultQuality = qualityBeam))
                            },
                            onOpenModels = { currentTab = "models" },
                            onOpenLanguagePicker = {
                                currentTab = "settings"
                                settingsSubPage = SettingsSubPage.LANGUAGE
                            },
                            onOpenFiles = { currentTab = "files" },
                            onEditLiveText = { liveEditorText = it },
                            onClearLive = {
                                liveEditorText = ""; livePartialText = ""
                                sessionPrefix = ""; sessionWords.clear(); allLiveWords.clear()
                            },
                            onCopyLive = { copyText(context, liveEditorText) },
                            onShareLive = { shareText(context, liveEditorText) },
                            onSaveHistory = {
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
                                    statusMessage = "Saved to history"
                                }
                            }
                        )

                        "files" -> FilesScreen(
                            palette = palette,
                            qualityBeam = qualityBeam,
                            langsInput = langsInput,
                            isTranscribing = isTranscribingFile,
                            fileMetaText = fileMetaText,
                            fileEditorText = fileEditorText,
                            fontSize = settings.fontSize,
                            tr = tr,
                            onSelectQuality = {
                                qualityBeam = it
                                updateSettings(settings.copy(defaultQuality = it))
                            },
                            onChangeLangs = { langsInput = it },
                            onPickFile = { audioPickerLauncher.launch(arrayOf("audio/*", "video/*")) },
                            onAutoLid = { lidAudioPicker.launch(arrayOf("audio/*", "video/*")) },
                            onCancelTranscribe = { TinyAsrNative.nativeCancelFile() },
                            onEditText = { fileEditorText = it },
                            onCopy = { copyText(context, fileEditorText) },
                            onShareTxt = { shareText(context, fileEditorText) },
                            onShareSrt = { shareText(context, buildCaptions(fileWords, false)) },
                            onShareVtt = { shareText(context, buildCaptions(fileWords, true)) }
                        )

                        "models" -> ModelsScreen(
                            palette = palette,
                            uiLangCode = activeUiLang.code,
                            models = models,
                            loadedModelId = loadedModelId,
                            lidInstalled = lidInstalled,
                            dlProgress = dlProgress,
                            tr = tr,
                            onImportLocal = { localModelPicker.launch(arrayOf("*/*")) },
                            onDownloadLid = { scope.launch { modelManager.downloadLid() } },
                            onDeleteLid = { modelManager.deleteLid() },
                            onDownloadModel = { m ->
                                scope.launch {
                                    runCatching { modelManager.downloadModel(m) }
                                        .onSuccess { loadModelEntry(m) }
                                        .onFailure { statusMessage = "Download error: ${it.message}" }
                                }
                            },
                            onLoadModel = { m -> scope.launch { loadModelEntry(m) } },
                            onDeleteModel = { m ->
                                modelManager.deleteModel(m)
                                if (loadedModelId == m.id) {
                                    TinyAsrNative.nativeFreeModel(modelHandle)
                                    modelHandle = 0L; loadedModelId = null
                                }
                            },
                            onCancelDownload = { modelManager.cancelDownload() }
                        )

                        "settings" -> SettingsScreen(
                            subPage = settingsSubPage,
                            onNavigateSub = {
                                settingsSubPage = it
                                if (it == SettingsSubPage.BUGS) logsText = storage.readLogs()
                            },
                            onOpenModels = { currentTab = "models" },
                            palette = palette,
                            settings = settings,
                            languages = storage.languages,
                            activeUiLang = activeUiLang,
                            history = history,
                            logsText = logsText,
                            appVersion = APP_VERSION,
                            updateMsg = updateMsg,
                            updateInfo = updateInfo,
                            tr = tr,
                            onUpdateSettings = ::updateSettings,
                            onCopyText = { copyText(context, it) },
                            onShareText = { shareText(context, it) },
                            onDeleteHistory = { history = storage.deleteHistory(it) },
                            onClearHistory = { storage.clearHistory(); history = emptyList() },
                            onClearLogs = { storage.clearLogs(); logsText = "" },
                            onOpenImeSettings = {
                                context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                            },
                            onCheckUpdates = {
                                scope.launch {
                                    updateMsg = tr("update_checking")
                                    runCatching { storage.checkForUpdates(APP_VERSION) }
                                        .onSuccess {
                                            updateInfo = it
                                            updateMsg = if (it.hasUpdate) "${tr("update_available")} v${it.latestVersion}" else "${tr("update_latest")} (v${it.currentVersion})"
                                        }
                                        .onFailure { updateMsg = "Error: ${it.message}" }
                                }
                            },
                            onOpenReleaseUrl = { url ->
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        )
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
