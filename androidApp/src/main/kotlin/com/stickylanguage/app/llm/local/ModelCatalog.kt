package com.stickylanguage.app.llm.local

import com.stickylanguage.shared.model.Language

/**
 * Curated on-device GGUF presets. Sizes and SHA-256 come from Hugging Face LFS metadata.
 */
object ModelCatalog {
    const val DEFAULT_ID = "qwen25-15b"

    val all: List<ModelSpec> = listOf(
        ModelSpec(
            id = "qwen25-05b",
            displayName = "Qwen2.5 0.5B",
            description = "Fastest. Shallow notes; best for low-RAM phones.",
            fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            bytes = 491_400_032L,
            sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
            minRamMb = 4_096,
            quant = "Q4_K_M",
        ),
        ModelSpec(
            id = DEFAULT_ID,
            displayName = "Qwen2.5 1.5B",
            description = "Default. Usable multilingual tutor on mid-range phones.",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            bytes = 1_117_320_736L,
            sha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            minRamMb = 6_144,
            quant = "Q4_K_M",
        ),
        ModelSpec(
            id = "qwen25-3b",
            displayName = "Qwen2.5 3B",
            description = "Best quality. Needs ~8 GB RAM.",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            bytes = 2_104_932_768L,
            sha256 = "626b4a6678b86442240e33df819e00132d3ba7dddfe1cdc4fbb18e0a9615c62d",
            minRamMb = 8_192,
            quant = "Q4_K_M",
        ),
        ModelSpec(
            id = "llama32-1b",
            displayName = "Llama 3.2 1B",
            description = "English-strong fallback; smaller multilingual edge.",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            bytes = 807_694_464L,
            sha256 = "6f85a640a97cf2bf5b8e764087b1e83da0fdb51d7c9fab7d0fece9385611df83",
            minRamMb = 4_096,
            quant = "Q4_K_M",
        ),
        // Qwen only publishes Q8_0 for this size; Q4_K_M comes from Unsloth's GGUF build.
        ModelSpec(
            id = "qwen3-17b",
            displayName = "Qwen3 1.7B",
            description = "Newer multilingual model. Similar speed to Qwen2.5 1.5B.",
            fileName = "Qwen3-1.7B-Q4_K_M.gguf",
            url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            bytes = 1_107_409_472L,
            sha256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            minRamMb = 6_144,
            quant = "Q4_K_M",
        ),
        ModelSpec(
            id = "lfm25-12b",
            displayName = "LFM2.5 1.2B",
            description = "Built for phone CPUs. Supports fewer languages.",
            fileName = "LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
            bytes = 730_895_168L,
            sha256 = "b1b3de114215d9507409a662a501a631095a479a419584e8a2ded6304b19b4f5",
            minRamMb = 4_096,
            quant = "Q4_K_M",
            // Model card languages that the app offers (Arabic is supported by the model but not by the app).
            supportedLanguageCodes = setOf("en", "zh", "fr", "de", "ja", "ko", "es"),
        ),
    )

    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }
}

data class ModelSpec(
    val id: String,
    val displayName: String,
    val description: String,
    val fileName: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
    val minRamMb: Int,
    val quant: String,
    /** ISO 639-1 codes the model handles well; null means every app language. */
    val supportedLanguageCodes: Set<String>? = null,
) {
    fun supports(language: Language): Boolean = supportedLanguageCodes?.contains(language.code) ?: true

    val sizeLabel: String
        get() {
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) String.format("%.1f GB", gb) else String.format("%.0f MB", bytes / (1024.0 * 1024.0))
        }
}
