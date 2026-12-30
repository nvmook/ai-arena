package dev.aiarena

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Dictionary
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import dev.aiarena.core.*
import dev.aiarena.ui.theme.AIArenaTheme
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AIArenaTheme { ArenaScreen() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ArenaScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val importer = remember { ModelImporter(context.applicationContext) }
    var modelA by remember(context) { mutableStateOf(ModelStore.loadModel(context, "A")) }
    var modelB by remember(context) { mutableStateOf(ModelStore.loadModel(context, "B")) }
    var activeSlot by remember { mutableIntStateOf(0) }
    var toolManifest by remember(context) { mutableStateOf(ModelStore.loadTools(context)) }
    val selectedLanguages = remember { mutableStateListOf("Русский", "English") }
    val selectedCategories = remember { mutableStateListOf("Reasoning", "Math", "Knowledge") }
    var status by remember { mutableStateOf("Импортируй две модели, чтобы начать сравнение.") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<BenchmarkReport?>(null) }
    var calculatorInput by remember { mutableStateOf("(12 + 8) * 3") }
    var calculatorOutput by remember { mutableStateOf<String?>(null) }
    var dictionaryInput by remember { mutableStateOf("hello") }
    var dictionaryOutput by remember { mutableStateOf<String?>(null) }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                status = "Копирую и проверяю модель…"
                try {
                    val imported = importer.importModel(uri)
                    if (activeSlot == 0) {
                        ModelStore.deleteModel(modelA)
                        modelA = imported
                        ModelStore.saveModel(context, "A", imported)
                    } else {
                        ModelStore.deleteModel(modelB)
                        modelB = imported
                        ModelStore.saveModel(context, "B", imported)
                    }
                    if (imported.toolManifestAttached) {
                        toolManifest = ToolManifest(imported.enabledTools, imported.dictionary)
                        ModelStore.saveTools(context, toolManifest)
                    }
                    report = null
                    status = "Импортировано: ${imported.displayName}. ${imported.runtimeNote}"
                } catch (error: Throwable) {
                    status = "Ошибка импорта: ${error.message ?: "неизвестная ошибка"}"
                } finally { busy = false }
            }
        }
    }

    val toolsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                try {
                    toolManifest = importer.importTools(uri)
                    ModelStore.saveTools(context, toolManifest)
                    status = "Инструменты подключены: ${toolManifest.enabledTools.joinToString()}"
                } catch (error: Throwable) {
                    status = "Ошибка tools.json: ${error.message}"
                } finally { busy = false }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AI Arena", fontWeight = FontWeight.Bold)
                        Text("LOCAL MODEL BENCHMARK", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    Icon(Icons.Rounded.Bolt, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 18.dp))
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Две модели. Одни тесты.", style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Сравнивай локальные модели прямо на телефоне. Модели запускаются по очереди, чтобы экономить RAM.",
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Memory, contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            Spacer(Modifier.width(8.dp))
                            Text("Android 8+ · C++20 · llama.cpp · Material You",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
            }
            item { SectionTitle("Модели") }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ModelCard("Model A", modelA, Modifier.weight(1f)) {
                        activeSlot = 0
                        modelPicker.launch(arrayOf("*/*"))
                    }
                    ModelCard("Model B", modelB, Modifier.weight(1f)) {
                        activeSlot = 1
                        modelPicker.launch(arrayOf("*/*"))
                    }
                }
            }
            item {
                Text("Форматы: GGUF запускается через встроенный llama.cpp. PT/PTH можно импортировать и распознать, но для инференса нужен совместимый экспорт. PTE требует подходящего ExecuTorch adapter.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                SectionTitle("Языки тестирования")
                Text("Выбирай языки, на которых хочешь проверить ответы модели.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                    BENCHMARK_LANGUAGES.forEach { language ->
                        FilterChip(selected = language in selectedLanguages,
                            onClick = { if (language in selectedLanguages) selectedLanguages.remove(language) else selectedLanguages.add(language) },
                            label = { Text(language) })
                    }
                }
            }
            item {
                SectionTitle("Наборы тестов")
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    BENCHMARK_CATEGORIES.forEach { category ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = category in selectedCategories, onCheckedChange = { checked ->
                                if (checked) selectedCategories.add(category) else selectedCategories.remove(category)
                            })
                            Text(category)
                        }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                Button(
                    enabled = !busy && modelA != null && modelB != null && selectedLanguages.isNotEmpty() &&
                        selectedCategories.isNotEmpty() && modelA?.format == ModelFormat.GGUF && modelB?.format == ModelFormat.GGUF,
                    onClick = {
                        val a = modelA ?: return@Button
                        val b = modelB ?: return@Button
                        val tasks = BenchmarkCatalog.create(selectedLanguages.toList(), selectedCategories.toList())
                        scope.launch {
                            busy = true
                            report = null
                            try {
                                status = "Подготовка бенчмарка…"
                                val result = BenchmarkRunner().run(a, b, tasks, toolManifest) { message -> status = message }
                                report = result
                                status = "Бенчмарк завершён: ${tasks.size} заданий на каждую модель."
                            } catch (error: Throwable) {
                                status = "Бенчмарк остановлен: ${error.message}"
                            } finally { busy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(54.dp)
                ) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Text("Запустить сравнение")
                }
                if (modelA != null && modelB != null &&
                    (modelA?.format != ModelFormat.GGUF || modelB?.format != ModelFormat.GGUF)) {
                    Text("Для текущей версии бенчмарка обе модели должны быть GGUF. .pt/.pth/.pte импортируются, но не запускаются этим backend.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (report != null) {
                item { SectionTitle("Результаты") }
                item { ResultCard("Model A · ${report!!.modelA.modelName}", report!!.modelA) }
                item { ResultCard("Model B · ${report!!.modelB.modelName}", report!!.modelB) }
                item {
                    Text("Устройство: ${report!!.device} · ${report!!.androidVersion}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Divider()
                SectionTitle("Инструменты моделей")
                Text("В набор Tools входят тесты вызова инструментов: модель возвращает JSON-команду, AI Arena выполняет только разрешённый калькулятор или словарь и передаёт результат модели.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AssistChip(onClick = {}, label = { Text("Calculator") }, leadingIcon = { Icon(Icons.Rounded.Calculate, null) })
                    AssistChip(onClick = {}, label = { Text("Dictionary") }, leadingIcon = { Icon(Icons.Rounded.Dictionary, null) })
                }
                OutlinedButton(onClick = { toolsPicker.launch(arrayOf("application/json", "*/*")) }, enabled = !busy) {
                    Text("Импортировать tools.json")
                }
                Text("Активно: ${toolManifest.enabledTools.joinToString().ifBlank { "нет" }}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                OutlinedCard {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Проверка калькулятора", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(value = calculatorInput, onValueChange = { calculatorInput = it },
                            label = { Text("Выражение") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = {
                            calculatorOutput = runCatching {
                                ToolRegistry.execute("calculator.evaluate", JSONObject().put("expression", calculatorInput), toolManifest)
                            }.getOrElse { "Ошибка: ${it.message}" }
                        }) { Text("Вычислить") }
                        calculatorOutput?.let { Text("Результат: $it") }
                    }
                }
            }
            item {
                OutlinedCard {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Проверка словаря", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(value = dictionaryInput, onValueChange = { dictionaryInput = it },
                            label = { Text("Слово") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = {
                            dictionaryOutput = runCatching {
                                ToolRegistry.execute("dictionary.lookup", JSONObject().put("word", dictionaryInput), toolManifest)
                            }.getOrElse { "Ошибка: ${it.message}" }
                        }) { Text("Найти") }
                        dictionaryOutput?.let { Text("Ответ: $it") }
                    }
                }
            }
            item {
                Text("AI Arena не десериализует pickle и не запускает произвольный Python из .pt. Импорт моделей выполняется в приватное хранилище приложения.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun ModelCard(title: String, model: ImportedModel?, modifier: Modifier = Modifier, onPick: () -> Unit) {
    OutlinedCard(modifier = modifier, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(Icons.Rounded.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(model?.displayName ?: "Модель не выбрана", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, minLines = 2)
            if (model != null) {
                AssistChip(onClick = {}, label = { Text(model.format.title) })
                Text(model.runtimeNote, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, minLines = 2)
                Text("${model.bytes / (1024.0 * 1024.0)} MB", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(onClick = onPick, modifier = Modifier.fillMaxWidth()) {
                Text(if (model == null) "Добавить модель" else "Заменить")
            }
        }
    }
}

@Composable
private fun ResultCard(title: String, result: ModelBenchmarkResult) {
    OutlinedCard(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Metric("Точность", "${result.accuracyPercent}%")
                Metric("Токены/с", String.format("%.1f", result.averageTokensPerSecond))
                Metric("TTFT", "${result.averageTtftMs.toInt()} ms")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Metric("Загрузка", "${result.loadTimeMs.toLong()} ms")
                Metric("PSS (замер.)", String.format("%.0f MB", result.maxSampledPssMb))
            }
            Text("Успешно: ${result.tasks.count { it.passed }} / ${result.tasks.size}",
                style = MaterialTheme.typography.bodySmall)
            result.tasks.forEach { task ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (task.passed) "✓" else "×", color = if (task.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(8.dp))
                    Text("${task.category} · ${task.language}", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(String.format("%.1f tok/s", task.tokensPerSecond), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
