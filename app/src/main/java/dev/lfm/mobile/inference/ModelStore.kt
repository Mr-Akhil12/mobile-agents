package dev.lfm.mobile.inference

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Text model a user imported themselves (e.g. a fine-tuned student). Hash is recorded, not pinned. */
data class CustomModelInfo(val name: String, val bytes: Long, val sha256: String, val importedAtMs: Long) {
    fun toJson(): String = JSONObject().put("name", name).put("bytes", bytes).put("sha256", sha256)
        .put("importedAtMs", importedAtMs).toString()
    companion object {
        fun fromJson(text: String): CustomModelInfo = JSONObject(text).let {
            CustomModelInfo(it.getString("name"), it.getLong("bytes"), it.getString("sha256"), it.getLong("importedAtMs"))
        }
    }
}

enum class TextSlot { OFFICIAL, CUSTOM }

class ModelStore(private val context: Context) {
    companion object {
        const val SHA256 = "41e51fb0be5f472d323055f2734d986d5a2429570973508fa6322f3f07f6d7f3"
        const val FILENAME = "LFM3-1.7B-Q5_K_M.gguf"
        const val SIZE = 1258663200L
        const val REVISION = "4b423c332fd97961416f2e8b69467758fd27370d"
        const val SOURCE = "https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/blob/$REVISION/LFM3-1.7B-Q5_K_M.gguf"
        const val CUSTOM_MIN_BYTES = 50L * 1024 * 1024
        const val CUSTOM_MAX_BYTES = 4L * 1024 * 1024 * 1024
        private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

        /** Early check of a custom file from its first bytes and size; null when acceptable. */
        fun customProblem(header: ByteArray, bytes: Long): String? = when {
            header.size < 4 || !header.copyOf(4).contentEquals(GGUF_MAGIC) -> "Not a GGUF file (missing GGUF header)"
            bytes < CUSTOM_MIN_BYTES -> "File is only $bytes bytes; a text model GGUF is at least 50 MB"
            bytes > CUSTOM_MAX_BYTES -> "File is $bytes bytes; models over 4 GB are not supported on phones"
            else -> null
        }
    }
    private val directory = File(context.filesDir, "models").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("models", 0)
    val model = File(directory, "text.gguf")
    val customModel = File(directory, "custom.gguf")
    private val customMeta = File(directory, "custom.json")

    val officialAvailable: Boolean get() = model.isFile && model.length() == SIZE
    val customInfo: CustomModelInfo?
        get() = if (customModel.isFile && customMeta.isFile) runCatching { CustomModelInfo.fromJson(customMeta.readText()) }
            .getOrNull()?.takeIf { it.bytes == customModel.length() } else null

    var activeSlot: TextSlot
        get() = if (prefs.getString("active", "OFFICIAL") == "CUSTOM" && customInfo != null) TextSlot.CUSTOM else TextSlot.OFFICIAL
        set(value) { prefs.edit().putString("active", value.name).apply() }

    /** File to load for text chat, or null when the active slot has nothing imported. */
    fun activeFile(): File? = when (activeSlot) {
        TextSlot.CUSTOM -> customModel.takeIf { customInfo != null }
        TextSlot.OFFICIAL -> model.takeIf { it.isFile }
    }
    fun activeLabel(): String = when (activeSlot) {
        TextSlot.CUSTOM -> "Custom · ${customInfo?.name ?: "model"}"
        TextSlot.OFFICIAL -> "LFM3-1.7B official"
    }

    suspend fun importModel(uri: Uri, progress: (Long) -> Unit): String = withContext(Dispatchers.IO) {
        ImportSelection.check(context, uri, FILENAME, SIZE)
        check(StatFs(directory.path).availableBytes > SIZE + 256L * 1024 * 1024) { "Need at least 1.5 GB free app storage" }
        val temp = File(directory, "text.gguf.partial")
        try {
            val (count, hash) = copyHashing(uri, temp, SIZE, "Incorrect model size: use official LFM3-1.7B Q5_K_M", progress)
            check(count == SIZE && hash == SHA256) { "Checksum mismatch · text import rejected: $count bytes, SHA-256 $hash. Expected $FILENAME ($SIZE bytes), SHA-256 $SHA256. Existing imported file was kept." }
            check(temp.renameTo(model)) { "Cannot commit verified model file" }
            hash
        } finally { temp.delete() }
    }

    /** Import any GGUF the user chooses into the custom slot. Records its SHA-256 for display and evidence. */
    suspend fun importCustom(uri: Uri, progress: (bytes: Long, total: Long) -> Unit): CustomModelInfo = withContext(Dispatchers.IO) {
        var name = "custom.gguf"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = c.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
            }
        }
        val header = context.contentResolver.openInputStream(uri).use { input ->
            checkNotNull(input) { "Cannot open selected file" }
            ByteArray(4).also { var read = 0; while (read < 4) { val n = input.read(it, read, 4 - read); if (n < 0) break; read += n } }
        }
        val expected = if (size >= 0) size else CUSTOM_MAX_BYTES
        customProblem(header, if (size >= 0) size else CUSTOM_MIN_BYTES)?.let { error(it) }
        check(StatFs(directory.path).availableBytes > expected.coerceAtMost(CUSTOM_MAX_BYTES) + 256L * 1024 * 1024) {
            "Not enough free app storage for this model"
        }
        val temp = File(directory, "custom.gguf.partial")
        try {
            val (count, hash) = copyHashing(uri, temp, CUSTOM_MAX_BYTES, "Model larger than 4 GB") { progress(it, expected) }
            customProblem(header, count)?.let { error(it) }
            if (size >= 0) check(count == size) { "Copied $count bytes but Android reported $size; import rejected" }
            val info = CustomModelInfo(name.take(120), count, hash, System.currentTimeMillis())
            check(temp.renameTo(customModel)) { "Cannot commit custom model file" }
            customMeta.writeText(info.toJson())
            info
        } finally { temp.delete() }
    }

    fun removeCustom() {
        if (activeSlot == TextSlot.CUSTOM) activeSlot = TextSlot.OFFICIAL
        customMeta.delete()
        check(!customModel.exists() || customModel.delete()) { "Cannot delete custom model" }
    }

    private suspend fun copyHashing(uri: Uri, target: File, limit: Long, tooLarge: String, progress: (Long) -> Unit): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        context.contentResolver.openInputStream(uri).use { input ->
            checkNotNull(input) { "Cannot open selected file" }
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    check(count <= limit) { tooLarge }
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                    progress(count)
                }
                output.fd.sync()
            }
        }
        return count to digest.digest().joinToString("") { "%02x".format(it) }
    }
}
