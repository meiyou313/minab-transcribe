package io.github.meiyou313.minabtranscribe.asr

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

data class ModelEntry(
    val id: String,
    val file: String,
    val gzFile: String,
    val sizeMb: Double,
    val languages: List<String>,
    val countryCodes: List<String>,
    val flags: String,
    val nameFa: String,
    val nameEn: String,
    val installed: Boolean = false
)

data class DownloadProgress(
    val active: Boolean = false,
    val item: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L
)

class ModelManager(private val context: Context) {
    companion object {
        const val VAD_FILE = "silero_vad.onnx"
        const val VAD_GZ = "silero_vad.onnx.gz"
        const val PARA_FILE = "tinypar.tpar"
        const val PARA_GZ = "tinypar.tpar.gz"
        const val LID_ID = "tinylid"
        const val LID_FILE = "tinylid.bin"
        const val LID_GZ = "tinylid.bin.gz"
    }

    private val baseUrl: String
    private val catalog: List<ModelEntry>
    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val cancelFlag = AtomicBoolean(false)

    private val _models = MutableStateFlow<List<ModelEntry>>(emptyList())
    val models: StateFlow<List<ModelEntry>> = _models

    private val _lidInstalled = MutableStateFlow(false)
    val lidInstalled: StateFlow<Boolean> = _lidInstalled

    private val _progress = MutableStateFlow(DownloadProgress())
    val progress: StateFlow<DownloadProgress> = _progress

    init {
        val raw = context.assets.open("models-catalog.json").bufferedReader().use { it.readText() }
        val root = JSONObject(raw)
        baseUrl = root.getString("base_url")
        val arr = root.getJSONArray("models")
        val list = ArrayList<ModelEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val langsArr = o.getJSONArray("languages")
            val langs = (0 until langsArr.length()).map { langsArr.getString(it) }
            val ccArr = o.optJSONArray("country_codes")
            val countryCodes = if (ccArr != null) {
                (0 until ccArr.length()).map { ccArr.getString(it) }
            } else {
                listOf("US")
            }
            list.add(
                ModelEntry(
                    id = o.getString("id"),
                    file = o.getString("file"),
                    gzFile = o.getString("gz_file"),
                    sizeMb = o.getDouble("size_mb"),
                    languages = langs,
                    countryCodes = countryCodes,
                    flags = o.optString("flags", ""),
                    nameFa = o.getString("name_fa"),
                    nameEn = o.getString("name_en")
                )
            )
        }
        catalog = list
        refresh()
    }

    fun refresh() {
        _models.value = catalog.map { entry ->
            entry.copy(installed = isInstalled(entry.file))
        }
        _lidInstalled.value = isInstalled(LID_FILE)
    }

    fun isInstalled(fileName: String): Boolean {
        val f = File(modelsDir, fileName)
        return f.isFile && f.length() > 0L
    }

    fun modelFile(fileName: String): File = File(modelsDir, fileName)

    fun cancelDownload() {
        cancelFlag.set(true)
    }

    suspend fun downloadLid() = withContext(Dispatchers.IO) {
        cancelFlag.set(false)
        try {
            if (!isInstalled(VAD_FILE)) {
                downloadAndGunzip(VAD_GZ, VAD_FILE, "Silero VAD")
            }
            if (!isInstalled(LID_FILE)) {
                downloadAndGunzip(LID_GZ, LID_FILE, "TinyLID")
            }
            refresh()
        } finally {
            _progress.value = DownloadProgress(active = false)
        }
    }

    fun deleteLid() {
        val f = modelFile(LID_FILE)
        if (f.exists()) f.delete()
        refresh()
    }

    suspend fun downloadModel(entry: ModelEntry) = withContext(Dispatchers.IO) {
        cancelFlag.set(false)
        try {
            if (!isInstalled(VAD_FILE)) {
                downloadAndGunzip(VAD_GZ, VAD_FILE, "Silero VAD")
            }
            if (!isInstalled(PARA_FILE)) {
                runCatching { downloadAndGunzip(PARA_GZ, PARA_FILE, "TinyPar") }
            }
            if (!isInstalled(entry.file)) {
                downloadAndGunzip(entry.gzFile, entry.file, entry.id)
            }
            refresh()
        } finally {
            _progress.value = DownloadProgress(active = false)
        }
    }

    fun deleteModel(entry: ModelEntry) {
        val f = modelFile(entry.file)
        if (f.exists()) f.delete()
        refresh()
    }

    suspend fun importLocalFile(uri: Uri, displayName: String) = withContext(Dispatchers.IO) {
        val isGz = displayName.lowercase().endsWith(".gz")
        val targetName = if (isGz) displayName.dropLast(3) else displayName
        val safeName = File(targetName).name
        val tmp = File(modelsDir, "$safeName.tmp")
        val dst = File(modelsDir, safeName)

        context.contentResolver.openInputStream(uri)?.use { input ->
            val stream = if (isGz) GZIPInputStream(input) else input
            FileOutputStream(tmp).use { out ->
                stream.copyTo(out)
            }
        } ?: error("Cannot open selected file")

        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) error("Failed to save $safeName")
        refresh()
    }

    private fun downloadAndGunzip(gzName: String, outName: String, label: String) {
        if (cancelFlag.get()) error("Download cancelled")
        val url = URL(baseUrl + gzName)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
        }
        val total = conn.contentLengthLong.coerceAtLeast(0L)
        val gzTmp = File(modelsDir, "$gzName.part")
        val outTmp = File(modelsDir, "$outName.tmp")
        val dst = File(modelsDir, outName)

        conn.inputStream.use { input ->
            FileOutputStream(gzTmp).use { out ->
                val buf = ByteArray(64 * 1024)
                var readTotal = 0L
                while (true) {
                    if (cancelFlag.get()) {
                        gzTmp.delete()
                        error("Download cancelled")
                    }
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    readTotal += n
                    _progress.value = DownloadProgress(true, label, readTotal, total)
                }
            }
        }

        GZIPInputStream(gzTmp.inputStream().buffered()).use { gzIn ->
            FileOutputStream(outTmp).use { out ->
                gzIn.copyTo(out)
            }
        }
        gzTmp.delete()
        if (dst.exists()) dst.delete()
        if (!outTmp.renameTo(dst)) error("Failed to finalize $outName")
    }
}
