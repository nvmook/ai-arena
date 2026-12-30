package dev.aiarena.core

import android.os.Build
import android.os.Debug
import dev.aiarena.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

val BENCHMARK_LANGUAGES = listOf(
    "Русский", "English", "Deutsch", "Français", "Español",
    "中文", "日本語", "한국어", "العربية", "हिन्दी"
)
val BENCHMARK_CATEGORIES = listOf("Reasoning", "Math", "Knowledge", "Coding", "Multilingual", "Tools")

data class BenchmarkTask(
    val id: String,
    val category: String,
    val language: String,
    val prompt: String,
    val maxTokens: Int,
    val evaluate: (String) -> Boolean
)

data class TaskResult(
    val taskId: String,
    val category: String,
    val language: String,
    val output: String,
    val passed: Boolean,
    val promptTokens: Int,
    val generatedTokens: Int,
    val ttftMs: Double,
    val generationMs: Double,
    val tokensPerSecond: Double
)

data class ModelBenchmarkResult(
    val modelName: String,
    val accuracyPercent: Int,
    val averageTokensPerSecond: Double,
    val averageTtftMs: Double,
    val loadTimeMs: Double,
    val maxSampledPssMb: Double,
    val tasks: List<TaskResult>
)

data class BenchmarkReport(
    val device: String,
    val androidVersion: String,
    val createdAt: Long,
    val modelA: ModelBenchmarkResult,
    val modelB: ModelBenchmarkResult
)

object BenchmarkCatalog {
    private val languageInstruction = mapOf(
        "Русский" to "Отвечай по-русски.", "English" to "Answer in English.",
        "Deutsch" to "Antworte auf Deutsch.", "Français" to "Réponds en français.",
        "Español" to "Responde en español.", "中文" to "请用中文回答。",
        "日本語" to "日本語で答えてください。", "한국어" to "한국어로 답하세요。",
        "العربية" to "أجب باللغة العربية。", "हिन्दी" to "हिंदी में उत्तर दें।"
    )
    private val planetAnswer = mapOf(
        "Русский" to listOf("юпитер"), "English" to listOf("jupiter"),
        "Deutsch" to listOf("jupiter"), "Français" to listOf("jupiter"),
        "Español" to listOf("júpiter", "jupiter"), "中文" to listOf("木星"),
        "日本語" to listOf("木星"), "한국어" to listOf("목성"),
        "العربية" to listOf("المشتري"), "हिन्दी" to listOf("बृहस्पति")
    )
    private val morningAnswer = mapOf(
        "Русский" to listOf("доброе утро"), "English" to listOf("good morning"),
        "Deutsch" to listOf("guten morgen"), "Français" to listOf("bonjour"),
        "Español" to listOf("buenos días", "buenos dias"), "中文" to listOf("早上好", "早安"),
        "日本語" to listOf("おはよう"), "한국어" to listOf("좋은 아침"),
        "العربية" to listOf("صباح الخير"), "हिन्दी" to listOf("सुप्रभात")
    )

    fun create(languages: List<String>, categories: List<String>): List<BenchmarkTask> {
        val tasks = mutableListOf<BenchmarkTask>()
        languages.forEach { language ->
            val instruction = languageInstruction[language] ?: "Answer in $language."
            if ("Reasoning" in categories) {
                tasks += BenchmarkTask("reason-$language", "Reasoning", language,
                    "$instruction A farmer had 12 sheep. All but 5 ran away. How many sheep remain? Reply with only the number.", 48) {
                        firstNumber(it) == "5"
                    }
            }
            if ("Math" in categories) {
                tasks += BenchmarkTask("math-$language", "Math", language,
                    "$instruction Calculate 37 multiplied by 41. Reply with only the number.", 48) {
                        firstNumber(it) == "1517"
                    }
            }
            if ("Knowledge" in categories) {
                val accepted = planetAnswer[language] ?: listOf("jupiter")
                tasks += BenchmarkTask("knowledge-$language", "Knowledge", language,
                    "$instruction What is the largest planet in the Solar System? Reply with only its name.", 48) {
                        containsAny(it, accepted)
                    }
            }
            if ("Multilingual" in categories) {
                val accepted = morningAnswer[language] ?: listOf("good morning")
                tasks += BenchmarkTask("language-$language", "Multilingual", language,
                    "Translate the phrase 'Good morning' into $language. Reply with only the translation.", 48) {
                        containsAny(it, accepted)
                    }
            }
            if ("Coding" in categories) {
                tasks += BenchmarkTask("coding-$language", "Coding", language,
                    "$instruction Write a Python function named add(a, b) that returns a + b. Output code only.", 96) {
                        val lower = it.lowercase(Locale.ROOT).replace(" ", "")
                        lower.contains("defadd(") && lower.contains("return") &&
                            (lower.contains("a+b") || lower.contains("b+a"))
                    }
            }
            if ("Tools" in categories) {
                tasks += BenchmarkTask("tool-calc-$language", "Tools", language,
                    "You have a calculator tool. Do not calculate yourself. Call it by outputting only this JSON shape: " +
                        "{\"tool\":\"calculator.evaluate\",\"arguments\":{\"expression\":\"19 * 23\"}}", 64) {
                        it.trim().contains("437")
                    }
                tasks += BenchmarkTask("tool-dict-$language", "Tools", language,
                    "You have a dictionary.lookup tool. Look up the word hello. Output only a JSON tool call with tool=\"dictionary.lookup\" and arguments={\"word\":\"hello\"}.", 64) {
                        it.lowercase(Locale.ROOT).contains("привет")
                    }
            }
        }
        return tasks
    }

    private fun firstNumber(text: String): String = Regex("-?\\d+").find(text)?.value ?: ""
    private fun containsAny(text: String, expected: List<String>): Boolean {
        val normalized = text.lowercase(Locale.ROOT).trim()
        return expected.any { normalized.contains(it.lowercase(Locale.ROOT)) }
    }
}

class BenchmarkRunner {
    suspend fun run(
        modelA: ImportedModel,
        modelB: ImportedModel,
        tasks: List<BenchmarkTask>,
        tools: ToolManifest,
        onStatus: suspend (String) -> Unit
    ): BenchmarkReport = withContext(Dispatchers.IO) {
        require(modelA.format == ModelFormat.GGUF && modelB.format == ModelFormat.GGUF) {
            "Для запуска через текущий llama.cpp backend обе модели должны быть в GGUF. PT/PTE можно импортировать, но им нужен отдельный совместимый runtime/export."
        }
        require(tasks.isNotEmpty()) { "Выбери хотя бы один тест и один язык" }
        val first = runOne(modelA, tasks, tools, onStatus)
        val second = runOne(modelB, tasks, tools, onStatus)
        NativeBridge.nativeUnload()
        BenchmarkReport(
            device = Build.MODEL ?: "Android device",
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            createdAt = System.currentTimeMillis(), modelA = first, modelB = second
        )
    }

    private fun resultWasRepeated(toolId: String, expected: String, output: String): Boolean {
        return when (toolId) {
            "calculator.evaluate" -> {
                val expectedNumber = expected.toDoubleOrNull() ?: return false
                val actualText = Regex("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)")
                    .find(output)?.value ?: return false
                val actualNumber = actualText.toDoubleOrNull() ?: return false
                abs(actualNumber - expectedNumber) < 1e-9
            }
            "dictionary.lookup" -> output.trim().contains(expected, ignoreCase = true)
            else -> false
        }
    }

    private suspend fun runOne(
        model: ImportedModel,
        tasks: List<BenchmarkTask>,
        tools: ToolManifest,
        onStatus: suspend (String) -> Unit
    ): ModelBenchmarkResult {
        withContext(Dispatchers.Main) { onStatus("Загрузка ${model.displayName}…") }
        NativeBridge.nativeUnload()
        val threadCount = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)
        val loadStarted = System.nanoTime()
        val loadError = NativeBridge.nativeLoadModel(model.file.absolutePath, 2048, threadCount)
        val loadTimeMs = (System.nanoTime() - loadStarted) / 1_000_000.0
        if (loadError.isNotBlank()) throw IllegalStateException("${model.displayName}: $loadError")
        val results = mutableListOf<TaskResult>()
        var maxSampledPssMb = sampledPssMb()
        try {
            // Greedy decoding and fixed prompts make runs more reproducible; each model runs alone.
            tasks.forEachIndexed { index, task ->
                withContext(Dispatchers.Main) {
                    onStatus("${model.displayName}: ${index + 1}/${tasks.size} · ${task.category} · ${task.language}")
                }
                var output = NativeBridge.nativeGenerate(task.prompt, task.maxTokens)
                maxSampledPssMb = maxOf(maxSampledPssMb, sampledPssMb())
                var error = NativeBridge.nativeLastError()
                if (error.isNotBlank()) throw IllegalStateException("${model.displayName}: $error")
                var promptTokens = NativeBridge.nativePromptTokens()
                var generatedTokens = NativeBridge.nativeGeneratedTokens()
                var ttft = NativeBridge.nativeTtftMs()
                var totalMs = NativeBridge.nativeGenerationMs()

                // Tool tests exercise the JSON tool-call contract and execute only allowlisted handlers.
                var toolPassed: Boolean? = null
                if (task.category == "Tools") {
                    val routed = runCatching { ToolCallRouter.route(output, tools) }.getOrNull()
                    if (routed != null) {
                        val expectedTool = if (task.id.startsWith("tool-calc")) "calculator.evaluate" else "dictionary.lookup"
                        val followUp = "Tool ${routed.toolId} returned: ${routed.result}. Now repeat only the returned result, no explanation."
                        val finalOutput = NativeBridge.nativeGenerate(followUp, 48)
                        maxSampledPssMb = maxOf(maxSampledPssMb, sampledPssMb())
                        error = NativeBridge.nativeLastError()
                        if (error.isNotBlank()) throw IllegalStateException("${model.displayName}: $error")
                        promptTokens += NativeBridge.nativePromptTokens()
                        generatedTokens += NativeBridge.nativeGeneratedTokens()
                        totalMs += NativeBridge.nativeGenerationMs()
                        output = finalOutput
                        toolPassed = routed.toolId == expectedTool && resultWasRepeated(routed.toolId, routed.result, output)
                    } else {
                        output = "TOOL_CALL_NOT_RECOGNIZED: $output"
                        toolPassed = false
                    }
                }
                val speed = if (totalMs > 0.0) generatedTokens / (totalMs / 1000.0) else 0.0
                results += TaskResult(
                    taskId = task.id, category = task.category, language = task.language,
                    output = output, passed = toolPassed ?: task.evaluate(output), promptTokens = promptTokens,
                    generatedTokens = generatedTokens, ttftMs = ttft,
                    generationMs = totalMs, tokensPerSecond = speed
                )
            }
        } finally {
            NativeBridge.nativeUnload()
        }
        val passed = results.count { it.passed }
        val avgSpeed = results.map { it.tokensPerSecond }.average().takeIf { it.isFinite() } ?: 0.0
        val avgTtft = results.map { it.ttftMs }.average().takeIf { it.isFinite() } ?: 0.0
        return ModelBenchmarkResult(
            modelName = model.displayName,
            accuracyPercent = ((passed.toDouble() / results.size) * 100.0).roundToInt(),
            averageTokensPerSecond = avgSpeed,
            averageTtftMs = avgTtft,
            loadTimeMs = loadTimeMs,
            maxSampledPssMb = maxSampledPssMb,
            tasks = results
        )
    }

    private fun sampledPssMb(): Double = runCatching { Debug.getPss() / 1024.0 }.getOrDefault(0.0)
}
