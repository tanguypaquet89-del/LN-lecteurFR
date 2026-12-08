package com.nahrahviing.lecteurnovel.data.translation

import android.util.Log
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Paramètres d'échantillonnage appliqués au chargement d'un modèle GGUF via `LlamaConfig`.
 */
data class LlmSamplingParams(
    val temperature: Float = 0.25f,
    val topP: Float = 0.85f,
    val topK: Int = 40
) {
    companion object {
        /** Réglages officiels recommandés par Tencent pour HY-MT1.5-1.8B. */
        val HY_MT_TRANSLATION = LlmSamplingParams(
            temperature = 0.7f,
            topP = 0.6f,
            topK = 20
        )

        /** Réglages déterministes recommandés par Liquid AI pour LFM2.5-2.6B (extraction JSON, relecture & lissage FR). */
        val LFM_STRUCTURED_POLISH = LlmSamplingParams(
            temperature = 0.1f,
            topP = 0.85f,
            topK = 50
        )

        fun defaultFor(modelId: LocalModelId): LlmSamplingParams = when (modelId) {
            LocalModelId.HY_MT_1_5_1_8B -> HY_MT_TRANSLATION
            LocalModelId.LFM_2_5_2_6B -> LFM_STRUCTURED_POLISH
            else -> LFM_STRUCTURED_POLISH
        }
    }
}

/**
 * Abstraction du moteur d'inférence local `llama.cpp` (facilite les tests unitaires du pipeline
 * 3 passes sans nécessiter de poids GGUF en CI).
 */
interface LocalLlmEngine {
    suspend fun loadModel(
        modelId: LocalModelId,
        modelPath: String,
        contextSize: Int,
        threads: Int,
        sampling: LlmSamplingParams = LlmSamplingParams.defaultFor(modelId)
    )

    suspend fun complete(prompt: String, systemPrompt: String = "", maxTokens: Int = 1024): String
    suspend fun unloadModel()
    fun loadedModelId(): LocalModelId?
}

/**
 * Implémentation native `arm64-v8a` basée sur `dev.ffmpegkit-maintained:llama-android`.
 * Maintient au maximum un seul modèle chargé en RAM native, isole l'inférence JNI bloquante
 * sur un dispatcher dédié (sans saturer `Dispatchers.Default`), et libère explicitement la mémoire C++
 * via `Llama.releaseModel(...)` à chaque déchargement.
 */
class LlamaAndroidEngine : LocalLlmEngine {

    companion object {
        private const val TAG = "LlamaAndroidEngine"
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val mutex = Mutex()
    @Volatile
    private var currentModelId: LocalModelId? = null
    private var currentModelHandle: LlamaModel? = null
    private var currentContextSize: Int = 0
    private var currentThreads: Int = 0
    private var currentSampling: LlmSamplingParams? = null

    override fun loadedModelId(): LocalModelId? = currentModelId

    override suspend fun loadModel(
        modelId: LocalModelId,
        modelPath: String,
        contextSize: Int,
        threads: Int,
        sampling: LlmSamplingParams
    ) = mutex.withLock {
        if (
            currentModelId == modelId &&
            currentModelHandle != null &&
            currentContextSize == contextSize &&
            currentThreads == threads &&
            currentSampling == sampling
        ) {
            return@withLock
        }
        // Décharger systématiquement le modèle précédent avant d'en charger un nouveau
        unloadInternal()

        val handle = withContext(inferenceDispatcher) {
            coroutineContext.ensureActive()
            try {
                Llama.loadModel(
                    modelPath = modelPath,
                    config = LlamaConfig(
                        contextSize = contextSize,
                        threads = threads,
                        temperature = sampling.temperature,
                        topP = sampling.topP,
                        topK = sampling.topK
                    )
                )
            } catch (e: UnsatisfiedLinkError) {
                throw IllegalStateException(
                    "Le moteur IA local (llama.cpp) requiert un appareil Android ARM64 (arm64-v8a).",
                    e
                )
            }
        }
        currentModelHandle = handle
        currentModelId = modelId
        currentContextSize = contextSize
        currentThreads = threads
        currentSampling = sampling
    }

    override suspend fun complete(
        prompt: String,
        systemPrompt: String,
        maxTokens: Int
    ): String = mutex.withLock {
        coroutineContext.ensureActive()
        val handle = currentModelHandle
            ?: throw IllegalStateException("Aucun modèle GGUF n'est actuellement chargé en mémoire.")

        withContext(inferenceDispatcher) {
            coroutineContext.ensureActive()
            val result = if (systemPrompt.isNotBlank()) {
                Llama.complete(
                    model = handle,
                    prompt = prompt,
                    systemPrompt = systemPrompt,
                    maxTokens = maxTokens
                )
            } else {
                Llama.complete(
                    model = handle,
                    prompt = prompt,
                    maxTokens = maxTokens
                )
            }
            result.text
        }
    }

    override suspend fun unloadModel() = mutex.withLock {
        unloadInternal()
    }

    private suspend fun unloadInternal() {
        val handle = currentModelHandle
        currentModelHandle = null
        currentModelId = null
        currentContextSize = 0
        currentThreads = 0
        currentSampling = null
        if (handle != null) {
            withContext(inferenceDispatcher) {
                try {
                    Llama.releaseModel(handle)
                } catch (e: Exception) {
                    Log.w(TAG, "Erreur lors de la libération native du modèle GGUF", e)
                }
            }
        }
    }
}
