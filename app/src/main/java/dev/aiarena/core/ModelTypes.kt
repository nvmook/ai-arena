package dev.aiarena.core

enum class ModelFormat(val title: String, val extension: String) {
    GGUF("GGUF · llama.cpp", "gguf"),
    PYTORCH_TORCHSCRIPT("PyTorch TorchScript .pt", "pt"),
    PYTORCH_CHECKPOINT("PyTorch checkpoint .pt/.pth", "pt"),
    EXECUTORCH("ExecuTorch .pte", "pte"),
    UNKNOWN("Unknown", "")
}

data class ImportedModel(
    val id: String,
    val displayName: String,
    val file: java.io.File,
    val format: ModelFormat,
    val bytes: Long,
    val runtimeNote: String,
    val enabledTools: Set<String> = emptySet(),
    val dictionary: Map<String, String> = emptyMap(),
    val toolManifestAttached: Boolean = false
)

data class ToolManifest(
    val enabledTools: Set<String> = setOf("calculator.evaluate", "dictionary.lookup"),
    val dictionary: Map<String, String> = emptyMap()
) {
    companion object { fun builtIns() = ToolManifest() }
}
