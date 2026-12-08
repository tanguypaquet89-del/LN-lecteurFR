package com.nahrahviing.lecteurnovel.data.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.LongBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

data class SemanticSimilarityResult(
    val modelId: LocalModelId,
    val cosineSimilarity: Float,
    val scoreOutOf100: Int
)

/**
 * Interface de scoring sémantique multilingue (source ↔ français) pour la Passe 4.
 * Permet un remplacement facile par un faux moteur dans les tests unitaires JVM.
 */
interface SemanticQualityScorer {
    fun resolveActiveModelId(): LocalModelId?
    suspend fun scoreSemanticFidelity(
        sourceText: String,
        frenchText: String,
        threads: Int = 2
    ): SemanticSimilarityResult?
    suspend fun unloadModel()
    suspend fun unloadIfLoaded(modelId: LocalModelId)
}

/**
 * Moteur ONNX Runtime Android pour les encodeurs de contrôle qualité sémantique :
 * - **LaBSE (Max)** : `Xenova/LaBSE` (WordPiece `vocab.txt`, pooling `[CLS]`/`pooler_output`, L2-normalisé)
 * - **Multilingual-E5 Small (Lite)** : `Xenova/multilingual-e5-small` (Unigram `tokenizer.json`, mean pooling masqué, L2-normalisé)
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class OnnxSemanticScorer @Inject constructor(
    private val localModelManager: LocalModelManager
) : SemanticQualityScorer {

    companion object {
        private const val TAG = "OnnxSemanticScorer"
        private const val MAX_SEQ_LEN = 256

        /**
         * Convertit la similarité cosinus brute en score de fidélité sémantique 0..100 calibré
         * par famille d'encodeur (LaBSE a une plage cosinus plus étalée qu'E5-small).
         */
        fun calibrateCosineToScore(modelId: LocalModelId, cosine: Float): Int {
            val clamped = cosine.coerceIn(-1f, 1f)
            val (low, high) = when (modelId) {
                LocalModelId.QUALITY_LABSE_MAX -> 0.42f to 0.88f
                LocalModelId.QUALITY_E5_LITE -> 0.68f to 0.93f
                else -> 0.50f to 0.90f
            }
            val normalized = ((clamped - low) / (high - low)).coerceIn(0f, 1f)
            return (normalized * 100f).toInt().coerceIn(0, 100)
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.isEmpty() || a.size != b.size) return 0f
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in a.indices) {
                val va = a[i].toDouble()
                val vb = b[i].toDouble()
                dot += va * vb
                normA += va * va
                normB += vb * vb
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 1e-9) (dot / denom).toFloat().coerceIn(-1f, 1f) else 0f
        }
    }

    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val mutex = Mutex()

    private var ortEnv: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var tokenizer: OnnxTextTokenizer? = null
    private var loadedModelId: LocalModelId? = null
    private var loadedThreads: Int = -1

    init {
        localModelManager.registerBeforeDeleteHook { modelId ->
            if (modelId.isQualityModel) {
                unloadIfLoaded(modelId)
            }
        }
    }

    override fun resolveActiveModelId(): LocalModelId? =
        localModelManager.resolveActiveQualityModelId()

    override suspend fun scoreSemanticFidelity(
        sourceText: String,
        frenchText: String,
        threads: Int
    ): SemanticSimilarityResult? {
        val modelId = resolveActiveModelId() ?: return null
        if (sourceText.isBlank() || frenchText.isBlank()) return null

        return mutex.withLock {
            withContext(inferenceDispatcher) {
                try {
                    ensureLoadedLocked(modelId, threads.coerceIn(1, 4))
                    val activeSession = session ?: return@withContext null
                    val activeTokenizer = tokenizer ?: return@withContext null

                    // Si le bloc est long, comparer début et fin séparément pour éviter la troncature à 256 tokens
                    val cosine = if (sourceText.length > 700 || frenchText.length > 900) {
                        val srcHead = sourceText.take(600)
                        val srcTail = sourceText.takeLast(600)
                        val frHead = frenchText.take(800)
                        val frTail = frenchText.takeLast(800)
                        val simHead = cosineSimilarity(
                            embedLocked(activeSession, activeTokenizer, modelId, srcHead),
                            embedLocked(activeSession, activeTokenizer, modelId, frHead)
                        )
                        val simTail = cosineSimilarity(
                            embedLocked(activeSession, activeTokenizer, modelId, srcTail),
                            embedLocked(activeSession, activeTokenizer, modelId, frTail)
                        )
                        (simHead + simTail) / 2f
                    } else {
                        cosineSimilarity(
                            embedLocked(activeSession, activeTokenizer, modelId, sourceText),
                            embedLocked(activeSession, activeTokenizer, modelId, frenchText)
                        )
                    }

                    SemanticSimilarityResult(
                        modelId = modelId,
                        cosineSimilarity = cosine,
                        scoreOutOf100 = calibrateCosineToScore(modelId, cosine)
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Erreur scoring ONNX ($modelId)", e)
                    null
                }
            }
        }
    }

    private fun ensureLoadedLocked(modelId: LocalModelId, threads: Int) {
        if (session != null && tokenizer != null && loadedModelId == modelId && loadedThreads == threads) {
            return
        }
        unloadLocked()

        val modelFile = localModelManager.getInstalledModelFile(modelId)
            ?: throw IllegalStateException("Modèle ONNX $modelId introuvable")
        val tokenizerFile = localModelManager.getInstalledTokenizerFile(modelId)
            ?: throw IllegalStateException("Tokenizer ONNX $modelId introuvable")

        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        try {
            val newSession = env.createSession(modelFile.absolutePath, options)
            val newTokenizer: OnnxTextTokenizer = when (modelId) {
                LocalModelId.QUALITY_LABSE_MAX -> BertWordPieceTokenizer.fromVocabFile(
                    file = tokenizerFile,
                    doLowerCase = false
                )
                LocalModelId.QUALITY_E5_LITE -> UnigramJsonTokenizer.fromTokenizerJsonFile(
                    file = tokenizerFile,
                    textPrefix = "query: "
                )
                else -> throw IllegalArgumentException("Modèle non-ONNX : $modelId")
            }
            session = newSession
            tokenizer = newTokenizer
            loadedModelId = modelId
            loadedThreads = threads
        } finally {
            options.close()
        }
    }

    private fun embedLocked(
        activeSession: OrtSession,
        activeTokenizer: OnnxTextTokenizer,
        modelId: LocalModelId,
        text: String
    ): FloatArray {
        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        val encoded = activeTokenizer.encode(text, maxLength = MAX_SEQ_LEN)
        val seqLen = encoded.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        val inputNames = activeSession.inputNames
        val inputs = LinkedHashMap<String, OnnxTensor>(3)
        try {
            if ("input_ids" in inputNames) {
                inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.tokenTypeIds), shape)
            }

            activeSession.run(inputs).use { result ->
                val rawEmbedding = extractPooledEmbedding(result, modelId, encoded.attentionMask)
                return l2Normalize(rawEmbedding)
            }
        } finally {
            inputs.values.forEach { tensor ->
                try {
                    tensor.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractPooledEmbedding(
        result: OrtSession.Result,
        modelId: LocalModelId,
        attentionMask: LongArray
    ): FloatArray {
        // Pour LaBSE, utiliser pooler_output (2D [1, H]) si exposé directement par le graphe ONNX
        if (modelId == LocalModelId.QUALITY_LABSE_MAX) {
            val poolerOpt = result.get("pooler_output")
            if (poolerOpt.isPresent) {
                val value = poolerOpt.get().value
                if (value is Array<*> && value.isNotEmpty() && value[0] is FloatArray) {
                    return (value[0] as FloatArray).copyOf()
                }
            }
        }

        // Sinon récupérer last_hidden_state (3D [1, seqLen, H]) ou première sortie disponible
        val primaryVal = (if (result.get("last_hidden_state").isPresent) {
            result.get("last_hidden_state").get().value
        } else {
            result[0].value
        })

        // Sortie déjà 2D [1, H]
        if (primaryVal is Array<*> && primaryVal.isNotEmpty() && primaryVal[0] is FloatArray) {
            return (primaryVal[0] as FloatArray).copyOf()
        }

        // Sortie 3D [1, seqLen, H]
        if (primaryVal is Array<*> && primaryVal.isNotEmpty() && primaryVal[0] is Array<*>) {
            val tokenVectors = primaryVal[0] as Array<FloatArray>
            if (tokenVectors.isEmpty()) return FloatArray(0)
            if (modelId == LocalModelId.QUALITY_LABSE_MAX) {
                // LaBSE utilise le vecteur [CLS] (index 0)
                return tokenVectors[0].copyOf()
            }
            // Multilingual-E5 utilise le mean pooling pondéré par attention_mask
            val hiddenSize = tokenVectors[0].size
            val pooled = FloatArray(hiddenSize)
            var weightSum = 0f
            val limit = minOf(tokenVectors.size, attentionMask.size)
            for (t in 0 until limit) {
                val w = attentionMask[t].toFloat()
                if (w <= 0f) continue
                weightSum += w
                val vec = tokenVectors[t]
                for (h in 0 until hiddenSize) {
                    pooled[h] += vec[h] * w
                }
            }
            if (weightSum > 0f) {
                for (h in 0 until hiddenSize) {
                    pooled[h] /= weightSum
                }
            }
            return pooled
        }

        return FloatArray(0)
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        if (vec.isEmpty()) return vec
        var sumSq = 0.0
        for (v in vec) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-8f) return vec
        for (i in vec.indices) vec[i] /= norm
        return vec
    }

    override suspend fun unloadModel() {
        mutex.withLock {
            withContext(inferenceDispatcher) {
                unloadLocked()
            }
        }
    }

    override suspend fun unloadIfLoaded(modelId: LocalModelId) {
        mutex.withLock {
            withContext(inferenceDispatcher) {
                if (loadedModelId == modelId) {
                    unloadLocked()
                }
            }
        }
    }

    private fun unloadLocked() {
        try {
            session?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Erreur fermeture OrtSession", e)
        }
        session = null
        tokenizer = null
        loadedModelId = null
        loadedThreads = -1
    }
}
