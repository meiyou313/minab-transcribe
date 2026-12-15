package io.github.meiyou313.minabtranscribe.asr

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

data class ModelEntry(
    val id: String,
    val file: String,
    val gzFile: String,
    val sizeMb: Double,
    val languages: List<String>,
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
        private const val BASE_URL =
            "https://raw.githubusercontent.com/dkaraush/tinyasr/fe093cb214523821999dc66caca0a5ba0d87c07e/models/"
        const val VAD_FILE = "silero_vad.onnx"
        const val VAD_GZ = "silero_vad.onnx.gz"
        const val PARA_FILE = "tinypar.tpar"
        const val PARA_GZ = "tinypar.tpar.gz"

        val CATALOG = listOf(
            ModelEntry("fa", "fa.tzf", "fa.tzf.gz", 34.16, listOf("fa"), "فارسی (دقت بالا)", "Persian (Dedicated)"),
            ModelEntry("en-fa", "en-fa.tzf", "en-fa.tzf.gz", 28.72, listOf("en", "fa"), "فارسی + انگلیسی (دوزبانه)", "English + Persian"),
            ModelEntry("en-es-it-pt", "en-es-it-pt.tzf", "en-es-it-pt.tzf.gz", 30.71, listOf("en", "es", "it", "pt"), "انگلیسی، اسپانیایی، ایتالیایی، پرتغالی", "English, Spanish, Italian, Portuguese"),
            ModelEntry("ar", "ar.tzf", "ar.tzf.gz", 29.84, listOf("ar"), "عربی", "Arabic"),
            ModelEntry("tr-az", "tr-az.tzf", "tr-az.tzf.gz", 29.86, listOf("tr", "az"), "ترکی و آذربایجانی", "Turkish + Azerbaijani"),
            ModelEntry("ku", "ku.tzf", "ku.tzf.gz", 35.08, listOf("ku", "ckb", "kmr"), "کردی (سورانی و کرمانجی)", "Kurdish"),
            ModelEntry("fr-de", "fr-de.tzf", "fr-de.tzf.gz", 30.78, listOf("fr", "de"), "فرانسوی و آلمانی", "French + German"),
            ModelEntry("en-ru-uk", "en-ru-uk.tzf", "en-ru-uk.tzf.gz", 31.85, listOf("en", "ru", "uk"), "انگلیسی، روسی، اوکراینی", "English, Russian, Ukrainian"),
            ModelEntry("hi-mr-ur", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", 30.37, listOf("hi", "mr", "ur"), "هندی، مراتی، اردو", "Hindi, Marathi, Urdu"),
            ModelEntry("zh", "zh.tzf", "zh.tzf.gz", 35.52, listOf("zh"), "چینی", "Chinese"),
            ModelEntry("ja", "ja.tzf", "ja.tzf.gz", 36.97, listOf("ja"), "ژاپنی", "Japanese"),
            ModelEntry("ko", "ko.tzf", "ko.tzf.gz", 36.02, listOf("ko"), "کره‌ای", "Korean")
        )
    }

    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }

    private val _models = MutableStateFlow<List<ModelEntry>>(emptyList())
    val models: StateFlow<List<ModelEntry>> = _models

    private val _progress = MutableStateFlow(DownloadProgress())
    val progress: StateFlow<DownloadProgress> = _progress

    init {
        refresh()
    }

    fun refresh() {
        _models.value = CATALOG.map { entry ->
            entry.copy(installed = isInstalled(entry.file))
        }
    }

    fun isInstalled(fileName: String): Boolean {
        val f = File(modelsDir, fileName)
        return f.isFile && f.length() > 0L
    }

    fun modelFile(fileName: String): File = File(modelsDir, fileName)

    suspend fun downloadModel(entry: ModelEntry) = withContext(Dispatchers.IO) {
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
        val url = URL(BASE_URL + gzName)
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
