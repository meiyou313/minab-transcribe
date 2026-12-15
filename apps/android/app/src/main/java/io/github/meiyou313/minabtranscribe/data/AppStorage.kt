package io.github.meiyou313.minabtranscribe.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FaqItem(val q: String, val a: String)
data class FaqCategory(val category: String, val items: List<FaqItem>)
data class UiLanguage(
    val code: String,
    val countryCode: String,
    val flag: String,
    val name: String,
    val isRtl: Boolean,
    val strings: Map<String, String>,
    val faq: List<FaqCategory>
)

data class CustomWordRule(
    val from: String,
    val to: String
)

data class AppSettings(
    val uiLang: String = "en",
    val themeMode: String = "system",
    val accent: String = "indigo",
    val fontSize: Int = 15,
    val persianNormalizer: Boolean = true,
    val fillerWordRemoval: Boolean = false,
    val customWords: List<CustomWordRule> = emptyList(),
    val audioFeedback: Boolean = true,
    val appendTrailingSpace: Boolean = true,
    val defaultModel: String = "fa",
    val defaultQuality: Int = 4,
    val llmEnabled: Boolean = false,
    val llmUrl: String = "http://localhost:11434/v1/chat/completions",
    val llmModel: String = "llama3.2",
    val llmApiKey: String = "",
    val llmPrompt: String = "Clean up punctuation and grammar without changing meaning. Return only the cleaned text."
)

data class HistoryItem(
    val id: String,
    val createdAt: Long,
    val title: String,
    val modelId: String,
    val lang: String,
    val text: String,
    val srt: String,
    val vtt: String
)

data class UpdateResult(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val releaseUrl: String
)

class AppStorage(private val context: Context) {
    private val dataDir = File(context.filesDir, "data").apply { mkdirs() }
    private val settingsFile = File(dataDir, "settings.json")
    private val historyFile = File(dataDir, "history.json")
    private val logFile = File(dataDir, "minab.log")

    val languages: List<UiLanguage> by lazy { loadI18n() }

    private fun loadI18n(): List<UiLanguage> {
        val raw = context.assets.open("i18n-catalog.json").bufferedReader().use { it.readText() }
        val arr = JSONObject(raw).getJSONArray("languages")
        val list = ArrayList<UiLanguage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val sObj = o.getJSONObject("strings")
            val sMap = HashMap<String, String>()
            for (k in sObj.keys()) sMap[k] = sObj.getString(k)

            val faqArr = o.optJSONArray("faq") ?: JSONArray()
            val faqList = ArrayList<FaqCategory>()
            for (c in 0 until faqArr.length()) {
                val co = faqArr.getJSONObject(c)
                val itemsArr = co.getJSONArray("items")
                val items = (0 until itemsArr.length()).map { idx ->
                    val io = itemsArr.getJSONObject(idx)
                    FaqItem(io.getString("q"), io.getString("a"))
                }
                faqList.add(FaqCategory(co.getString("category"), items))
            }
            list.add(
                UiLanguage(
                    code = o.getString("code"),
                    countryCode = o.optString("country_code", "US"),
                    flag = o.optString("flag", ""),
                    name = o.getString("name"),
                    isRtl = o.getString("dir") == "rtl",
                    strings = sMap,
                    faq = faqList
                )
            )
        }
        return list
    }

    fun tr(langCode: String, key: String): String {
        val cur = languages.firstOrNull { it.code == langCode }
        val en = languages.firstOrNull { it.code == "en" }
        return cur?.strings?.get(key) ?: en?.strings?.get(key) ?: key
    }

    fun loadSettings(): AppSettings {
        if (!settingsFile.isFile) return AppSettings()
        return runCatching {
            val o = JSONObject(settingsFile.readText())
            val cwArr = o.optJSONArray("customWords") ?: JSONArray()
            val cwList = (0 until cwArr.length()).mapNotNull { idx ->
                val co = cwArr.optJSONObject(idx) ?: return@mapNotNull null
                CustomWordRule(co.optString("from", ""), co.optString("to", ""))
            }
            AppSettings(
                uiLang = o.optString("uiLang", "en"),
                themeMode = o.optString("themeMode", "system"),
                accent = o.optString("accent", "indigo"),
                fontSize = o.optInt("fontSize", 15),
                persianNormalizer = o.optBoolean("persianNormalizer", true),
                fillerWordRemoval = o.optBoolean("fillerWordRemoval", false),
                customWords = cwList,
                audioFeedback = o.optBoolean("audioFeedback", true),
                appendTrailingSpace = o.optBoolean("appendTrailingSpace", true),
                defaultModel = o.optString("defaultModel", "fa"),
                defaultQuality = o.optInt("defaultQuality", 4),
                llmEnabled = o.optBoolean("llmEnabled", false),
                llmUrl = o.optString("llmUrl", "http://localhost:11434/v1/chat/completions"),
                llmModel = o.optString("llmModel", "llama3.2"),
                llmApiKey = o.optString("llmApiKey", ""),
                llmPrompt = o.optString(
                    "llmPrompt",
                    "Clean up punctuation and grammar without changing meaning. Return only the cleaned text."
                )
            )
        }.getOrDefault(AppSettings())
    }

    fun saveSettings(s: AppSettings) {
        val cwArr = JSONArray()
        for (rule in s.customWords) {
            cwArr.put(JSONObject().put("from", rule.from).put("to", rule.to))
        }
        val o = JSONObject()
            .put("uiLang", s.uiLang)
            .put("themeMode", s.themeMode)
            .put("accent", s.accent)
            .put("fontSize", s.fontSize)
            .put("persianNormalizer", s.persianNormalizer)
            .put("fillerWordRemoval", s.fillerWordRemoval)
            .put("customWords", cwArr)
            .put("audioFeedback", s.audioFeedback)
            .put("appendTrailingSpace", s.appendTrailingSpace)
            .put("defaultModel", s.defaultModel)
            .put("defaultQuality", s.defaultQuality)
            .put("llmEnabled", s.llmEnabled)
            .put("llmUrl", s.llmUrl)
            .put("llmModel", s.llmModel)
            .put("llmApiKey", s.llmApiKey)
            .put("llmPrompt", s.llmPrompt)
        settingsFile.writeText(o.toString())
    }

    fun loadHistory(): List<HistoryItem> {
        if (!historyFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(historyFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HistoryItem(
                    id = o.getString("id"),
                    createdAt = o.getLong("createdAt"),
                    title = o.getString("title"),
                    modelId = o.optString("modelId", ""),
                    lang = o.optString("lang", ""),
                    text = o.getString("text"),
                    srt = o.optString("srt", ""),
                    vtt = o.optString("vtt", "")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun addHistory(item: HistoryItem): List<HistoryItem> {
        val list = ArrayList(loadHistory())
        list.add(0, item)
        if (list.size > 200) list.subList(200, list.size).clear()
        saveHistory(list)
        return list
    }

    fun deleteHistory(id: String): List<HistoryItem> {
        val list = loadHistory().filterNot { it.id == id }
        saveHistory(list)
        return list
    }

    fun clearHistory() {
        saveHistory(emptyList())
    }

    private fun saveHistory(list: List<HistoryItem>) {
        val arr = JSONArray()
        for (h in list) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("createdAt", h.createdAt)
                    .put("title", h.title)
                    .put("modelId", h.modelId)
                    .put("lang", h.lang)
                    .put("text", h.text)
                    .put("srt", h.srt)
                    .put("vtt", h.vtt)
            )
        }
        historyFile.writeText(arr.toString())
    }

    fun log(level: String, comp: String, msg: String) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts] [$level] [$comp] $msg\n"
        runCatching { logFile.appendText(line) }
    }

    fun readLogs(): String = if (logFile.isFile) logFile.readText() else ""

    fun clearLogs() {
        if (logFile.isFile) logFile.writeText("")
    }

    suspend fun runLlmPostProcess(settings: AppSettings, text: String): String = withContext(Dispatchers.IO) {
        if (!settings.llmEnabled || text.isBlank() || settings.llmUrl.isBlank()) return@withContext text
        runCatching {
            val payload = JSONObject()
                .put("model", settings.llmModel.trim())
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", settings.llmPrompt))
                        .put(JSONObject().put("role", "user").put("content", text))
                )
                .put("temperature", 0.2)
                .put("stream", false)
            val conn = (URL(settings.llmUrl.trim()).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (settings.llmApiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${settings.llmApiKey.trim()}")
                }
                connectTimeout = 15_000
                readTimeout = 20_000
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            val choices = o.optJSONArray("choices")
            val fromChoice = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")
            val fromMsg = o.optJSONObject("message")?.optString("content", "")
            val fromResp = o.optString("response", "")
            val cleaned = listOfNotNull(fromChoice, fromMsg, fromResp).firstOrNull { it.isNotBlank() }?.trim()
            cleaned ?: text
        }.onFailure {
            log("WARN", "llm", "LLM fallback to local text: ${it.message}")
        }.getOrDefault(text)
    }

    suspend fun checkForUpdates(currentVersion: String): UpdateResult = withContext(Dispatchers.IO) {
        val conn = (URL("https://api.github.com/repos/meiyou313/minab-transcribe/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "MinabTranscribe-Android")
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 12_000
            readTimeout = 12_000
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val o = JSONObject(body)
        val latest = o.optString("tag_name", currentVersion).removePrefix("v")
        val url = o.optString("html_url", "https://github.com/meiyou313/minab-transcribe/releases")
        UpdateResult(
            currentVersion = currentVersion,
            latestVersion = latest,
            hasUpdate = compareSemver(latest, currentVersion) > 0,
            releaseUrl = url
        )
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}

object TextFormatter {
    private val FILLERS = setOf(
        "um", "uh", "umm", "uhh", "erm", "er",
        "اممم", "امم", "آآآ", "آآ", "اِممم", "چیزه"
    )

    fun normalizePersian(input: String, enabled: Boolean): String {
        if (!enabled || input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (c in input) {
            sb.append(
                when (c) {
                    'ي', 'ى' -> 'ی'
                    'ك' -> 'ک'
                    'ة' -> 'ه'
                    '٠' -> '۰'; '١' -> '۱'; '٢' -> '۲'; '٣' -> '۳'; '٤' -> '۴'
                    '٥' -> '۵'; '٦' -> '۶'; '٧' -> '۷'; '٨' -> '۸'; '٩' -> '۹'
                    else -> c
                }
            )
        }
        val tokens = sb.toString().split(" ")
        val out = ArrayList<String>(tokens.size)
        val zwnj = '\u200C'
        val suffixes = setOf("ها", "های", "هایی", "تر", "ترین")
        for (tok in tokens) {
            if (out.isNotEmpty()) {
                val prev = out.last()
                if ((prev == "می" || prev == "نمی") && tok.isNotEmpty()) {
                    out[out.lastIndex] = "$prev$zwnj$tok"
                    continue
                }
                if (tok in suffixes && prev.lastOrNull()?.let { it in '\u0621'..'\u06CC' } == true) {
                    out[out.lastIndex] = "$prev$zwnj$tok"
                    continue
                }
            }
            out.add(tok)
        }
        return out.joinToString(" ")
    }

    fun removeFillers(input: String): String {
        if (input.isBlank()) return input
        return input.split("\n").joinToString("\n") { line ->
            line.split(Regex("\\s+")).filter { tok ->
                val clean = tok.trim(',', '.', '?', '!', '؟', '،', ';', ':', '(', ')', '[', ']', '"', '\'').lowercase()
                clean.isNotEmpty() && clean !in FILLERS
            }.joinToString(" ")
        }
    }

    fun applyCustomWords(input: String, rules: List<CustomWordRule>): String {
        if (input.isEmpty() || rules.isEmpty()) return input
        var out = input
        for (r in rules) {
            val f = r.from.trim()
            if (f.isNotEmpty()) out = out.replace(f, r.to)
        }
        return out
    }

    fun postProcess(input: String, settings: AppSettings): String {
        var txt = normalizePersian(input, settings.persianNormalizer)
        if (settings.fillerWordRemoval) txt = removeFillers(txt)
        if (settings.customWords.isNotEmpty()) txt = applyCustomWords(txt, settings.customWords)
        return txt
    }
}
