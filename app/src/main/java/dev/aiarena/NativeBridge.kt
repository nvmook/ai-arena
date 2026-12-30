package dev.aiarena

/** Thin JNI API. Only one model is kept loaded at a time to limit mobile RAM use. */
object NativeBridge {
    init {
        System.loadLibrary("aiarena")
        nativeInit()
    }

    external fun nativeInit(): String
    external fun nativeLoadModel(path: String, contextSize: Int, threads: Int): String
    external fun nativeGenerate(prompt: String, maxTokens: Int): String
    external fun nativeUnload()
    external fun nativeLastError(): String
    external fun nativePromptTokens(): Int
    external fun nativeGeneratedTokens(): Int
    external fun nativeTtftMs(): Double
    external fun nativeGenerationMs(): Double
}
