package dev.aiarena.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persists imported-model references; model bytes remain in app-private storage. */
object ModelStore {
    private const val PREFS = "ai_arena_store"

    fun loadModel(context: Context, slot: String): ImportedModel? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("model_$slot", null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val file = File(json.getString("path"))
            require(file.isFile && file.length() > 0L) { "Stored model file missing" }
            val format = ModelFormat.valueOf(json.getString("format"))
            val enabled = linkedSetOf<String>()
            val enabledJson = json.optJSONArray("enabledTools") ?: JSONArray()
            for (i in 0 until enabledJson.length()) enabled += enabledJson.getString(i)
            val dictionary = linkedMapOf<String, String>()
            val dictionaryJson = json.optJSONObject("dictionary") ?: JSONObject()
            val keys = dictionaryJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                dictionary[key] = dictionaryJson.getString(key)
            }
            ImportedModel(
                id = json.getString("id"),
                displayName = json.getString("displayName"),
                file = file,
                format = format,
                bytes = file.length(),
                runtimeNote = json.getString("runtimeNote"),
                enabledTools = enabled,
                dictionary = dictionary,
                toolManifestAttached = json.optBoolean("toolManifestAttached", false)
            )
        }.getOrElse {
            prefs.edit().remove("model_$slot").apply()
            null
        }
    }

    fun saveModel(context: Context, slot: String, model: ImportedModel) {
        val json = JSONObject()
            .put("id", model.id)
            .put("displayName", model.displayName)
            .put("path", model.file.absolutePath)
            .put("format", model.format.name)
            .put("runtimeNote", model.runtimeNote)
            .put("toolManifestAttached", model.toolManifestAttached)
            .put("enabledTools", JSONArray(model.enabledTools.toList()))
        val dictionary = JSONObject()
        model.dictionary.forEach { (key, value) -> dictionary.put(key, value) }
        json.put("dictionary", dictionary)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("model_$slot", json.toString()).apply()
    }

    fun loadTools(context: Context): ToolManifest {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tools", null)
            ?: return ToolManifest.builtIns()
        return runCatching { ToolManifestParser.parse(raw) }.getOrElse { ToolManifest.builtIns() }
    }

    fun saveTools(context: Context, manifest: ToolManifest) {
        val tools = JSONArray()
        manifest.enabledTools.forEach { id ->
            val tool = JSONObject().put("id", id).put("enabled", true)
            if (id == "dictionary.lookup") {
                val entries = JSONObject()
                manifest.dictionary.forEach { (key, value) -> entries.put(key, value) }
                tool.put("entries", entries)
            }
            tools.put(tool)
        }
        val raw = JSONObject().put("schemaVersion", 1).put("tools", tools).toString()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tools", raw).apply()
    }

    fun deleteModel(model: ImportedModel?) {
        model?.file?.delete()
    }
}
