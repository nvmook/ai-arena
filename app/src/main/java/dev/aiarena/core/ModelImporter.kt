package dev.aiarena.core

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream

class ModelImporter(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    suspend fun importModel(uri: Uri): ImportedModel = withContext(Dispatchers.IO) {
        val name = queryDisplayName(uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        when (ext) {
            "gguf", "pt", "pth", "pte" -> importSingle(uri, name, ext)
            "arena" -> importBundle(uri, name)
            else -> throw IOException("Формат .$ext не поддерживается. Разрешены GGUF, PT, PTH, PTE и ARENA.")
        }
    }

    suspend fun importTools(uri: Uri): ToolManifest = withContext(Dispatchers.IO) {
        val name = queryDisplayName(uri)
        if (!name.lowercase().endsWith(".json")) throw IOException("Нужен файл tools.json")
        val bytes = resolver.openInputStream(uri)?.use { readLimited(it, 1024L * 1024L) }
            ?: throw IOException("Не удалось открыть файл")
        ToolManifestParser.parse(String(bytes, Charsets.UTF_8))
    }

    private fun importSingle(uri: Uri, displayName: String, ext: String): ImportedModel {
        val id = UUID.randomUUID().toString()
        val safeName = displayName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(90).ifBlank { "model.$ext" }
        val destination = File(modelsDir, "${id}_$safeName")
        copyUri(uri, destination)
        try {
            val format = when (ext) {
                "gguf" -> {
                    if (!hasGgufMagic(destination)) throw IOException("Файл .gguf не содержит сигнатуру GGUF")
                    ModelFormat.GGUF
                }
                "pt", "pth" -> detectPt(destination)
                "pte" -> ModelFormat.EXECUTORCH
                else -> ModelFormat.UNKNOWN
            }
            return ImportedModel(id, displayName, destination, format, destination.length(), runtimeNote(format))
        } catch (error: Throwable) {
            destination.delete()
            throw error
        }
    }

    private fun importBundle(uri: Uri, displayName: String): ImportedModel {
        val id = UUID.randomUUID().toString()
        var modelFile: File? = null
        var modelName = ""
        var format = ModelFormat.UNKNOWN
        var manifest = ToolManifest.builtIns()
        var bundleTitle = displayName.removeSuffix(".arena")

        val stream = resolver.openInputStream(uri) ?: throw IOException("Не удалось открыть ARENA bundle")
        var entryCount = 0
        try {
        ZipInputStream(stream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) throw IOException("В ARENA bundle запрещены папки: ${entry.name}")
                if (entryCount++ >= 10) throw IOException("В ARENA bundle слишком много файлов")
                val entryName = entry.name
                if (entryName.contains('/') || entryName.contains('\\') || entryName == "." || entryName == "..") {
                    throw IOException("Недопустимый путь внутри ARENA bundle")
                }
                when (entryName) {
                    "manifest.json" -> {
                        val json = JSONObject(String(readLimited(zip, 64L * 1024L), Charsets.UTF_8))
                        bundleTitle = json.optString("name", bundleTitle).take(100)
                    }
                    "tools.json" -> manifest = ToolManifestParser.parse(String(readLimited(zip, 1024L * 1024L), Charsets.UTF_8))
                    else -> {
                        val ext = entryName.substringAfterLast('.', "").lowercase()
                        if (entryName.substringBeforeLast('.', "") != "model" || ext !in setOf("gguf", "pt", "pth", "pte")) {
                            throw IOException("Неизвестный элемент bundle: $entryName")
                        }
                        if (modelFile != null) throw IOException("В bundle должна быть ровно одна модель")
                        val target = File(modelsDir, "${id}_model.$ext")
                        modelFile = target // register before extraction so failed imports are cleaned up
                        copyStream(zip, target, StatFs(modelsDir.absolutePath).availableBytes)
                        if (target.length() == 0L) throw IOException("Файл модели в bundle пуст")
                        modelName = entryName
                        format = when (ext) {
                            "gguf" -> if (hasGgufMagic(target)) ModelFormat.GGUF else throw IOException("Неверная сигнатура GGUF в bundle")
                            "pt", "pth" -> detectPt(target)
                            "pte" -> ModelFormat.EXECUTORCH
                            else -> ModelFormat.UNKNOWN
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        } catch (error: Throwable) {
            modelFile?.delete()
            throw error
        }
        val file = modelFile ?: throw IOException("В bundle не найдена model.gguf / model.pt / model.pte")
        return ImportedModel(id, bundleTitle.ifBlank { modelName }, file, format, file.length(), runtimeNote(format), manifest.enabledTools, manifest.dictionary, toolManifestAttached = true)
    }

    private fun copyUri(uri: Uri, destination: File) {
        val available = StatFs(modelsDir.absolutePath).availableBytes
        val source = resolver.openInputStream(uri) ?: throw IOException("Не удалось открыть выбранный файл")
        try {
            source.use { copyStream(it, destination, available) }
            if (destination.length() == 0L) throw IOException("Выбранный файл пуст")
        } catch (e: Throwable) {
            destination.delete()
            throw e
        }
    }

    private fun copyStream(input: java.io.InputStream, destination: File, availableBytes: Long = Long.MAX_VALUE) {
        var copied = 0L
        FileOutputStream(destination).use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                copied += count
                if (copied > 32L * 1024L * 1024L * 1024L) throw IOException("Модель больше лимита 32 ГБ")
                if (copied > availableBytes - 16L * 1024L * 1024L) throw IOException("Недостаточно свободного места для импорта")
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var cursor: Cursor? = null
        return try {
            cursor = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) cursor.getString(0) ?: "model.bin"
            else uri.lastPathSegment?.substringAfterLast('/') ?: "model.bin"
        } finally { cursor?.close() }
    }

    private fun hasGgufMagic(file: File): Boolean = file.inputStream().use { input ->
        val magic = ByteArray(4)
        input.read(magic) == 4 && magic.contentEquals(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
    }

    private fun detectPt(file: File): ModelFormat {
        // Inspect ZIP entry names only. Never invoke pickle / torch.load or execute archive content.
        if (file.length() < 4L) throw IOException("PT/PTH файл слишком маленький")
        val isZip = file.inputStream().use { input ->
            val header = ByteArray(2)
            input.read(header) == 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        }
        if (!isZip) return ModelFormat.PYTORCH_CHECKPOINT
        var hasCode = false
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            var inspected = 0
            while (entry != null && inspected < 2000) {
                val normalized = entry.name.replace('\\', '/')
                if (normalized.contains("/code/") || normalized.startsWith("code/")) hasCode = true
                inspected++
                entry = zip.nextEntry
            }
        }
        return if (hasCode) ModelFormat.PYTORCH_TORCHSCRIPT else ModelFormat.PYTORCH_CHECKPOINT
    }

    private fun runtimeNote(format: ModelFormat): String = when (format) {
        ModelFormat.GGUF -> "Готово к запуску через llama.cpp"
        ModelFormat.PYTORCH_TORCHSCRIPT -> "TorchScript .pt импортирован; для мобильного запуска нужен совместимый экспорт/runtime"
        ModelFormat.PYTORCH_CHECKPOINT -> "Checkpoint импортирован; нужен исходный класс модели и безопасный экспорт в GGUF или PTE"
        ModelFormat.EXECUTORCH -> "PTE импортирован; запуск требует совместимого model adapter и tokenizer/input schema"
        ModelFormat.UNKNOWN -> "Формат не распознан"
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) throw IOException("Файл конфигурации превышает лимит ${maxBytes / 1024} КБ")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

object ToolManifestParser {
    private val allowed = setOf("calculator.evaluate", "dictionary.lookup")

    fun parse(raw: String): ToolManifest {
        if (raw.toByteArray(Charsets.UTF_8).size > 1024 * 1024) throw IOException("tools.json слишком большой")
        val root = JSONObject(raw)
        if (root.optInt("schemaVersion", -1) != 1) throw IOException("Неподдерживаемая schemaVersion в tools.json")
        val array = root.optJSONArray("tools") ?: throw IOException("В tools.json отсутствует массив tools")
        val enabled = linkedSetOf<String>()
        val dictionary = linkedMapOf<String, String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id !in allowed) throw IOException("Инструмент '$id' не входит в список разрешённых")
            if (!item.optBoolean("enabled", true)) continue
            enabled.add(id)
            if (id == "dictionary.lookup") {
                val entries = item.optJSONObject("entries")
                if (entries != null) {
                    val keys = entries.keys()
                    while (keys.hasNext()) {
                        val key = keys.next().take(100)
                        dictionary[key.lowercase()] = entries.optString(key).take(500)
                        if (dictionary.size > 5000) throw IOException("Словарь превышает лимит 5000 записей")
                    }
                }
            }
        }
        return ToolManifest(enabled, dictionary)
    }
}
