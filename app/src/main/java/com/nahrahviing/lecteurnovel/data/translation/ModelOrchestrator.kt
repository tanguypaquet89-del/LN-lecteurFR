package com.nahrahviing.lecteurnovel.data.translation

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrateur mémoire & thermique pour les deux modèles GGUF locaux (`LFM2.5-2.6B` et `HY-MT1.5-1.8B`).
 *
 * Garantit qu'un modèle est complètement déchargé avant le chargement de l'autre, applique les
 * hyperparamètres d'échantillonnage adaptés à chaque modèle, réagit aux signaux `onTrimMemory`,
 * et régule thermiquement les pauses/threads pendant les longues sessions d'inférence.
 */
@Singleton
class ModelOrchestrator @Inject constructor(
    private val context: Context,
    private val localModelManager: LocalModelManager,
    private val engine: LocalLlmEngine
) {
    companion object {
        @Volatile
        var hasActiveInstance: Boolean = false
            private set

        private const val THERMAL_COOLDOWN_STEP_MS = 4_000L
        private const val MAX_THERMAL_WAIT_STEPS = 5
    }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val trimMemoryHooks = CopyOnWriteArrayList<suspend () -> Unit>()

    @Volatile
    private var trimMemoryRequested = false

    init {
        hasActiveInstance = true
        localModelManager.registerBeforeDeleteHook { modelId ->
            releaseModelIfLoaded(modelId)
        }
    }

    fun registerTrimMemoryHook(hook: suspend () -> Unit) {
        trimMemoryHooks.add(hook)
    }

    fun optimalThreadCount(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val baseThreads = (cores / 2).coerceIn(2, 6)
        return if (isDeviceWarmOrHot()) {
            minOf(baseThreads, 2)
        } else {
            baseThreads
        }
    }

    fun shouldUnloadBeforeSwitch(): Boolean {
        if (trimMemoryRequested) return true
        if (localModelManager.memoryPolicy.value == AiMemoryPolicy.STRICT_SEQUENTIAL) return true

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val totalRamGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        val availRamGb = info.availMem / (1024.0 * 1024.0 * 1024.0)
        return info.lowMemory || totalRamGb < 11.5 || availRamGb < 4.2
    }

    /**
     * Détermine si le modèle actif doit être libéré entre deux sous-lots de chapitres.
     * En mode AUTO, on évite les rechargements redondants de 1,7 Go sauf si Android demande de
     * libérer la RAM (`onTrimMemory`) ou si la mémoire disponible est critique.
     */
    fun shouldReleaseBetweenBatches(): Boolean {
        if (trimMemoryRequested) return true
        if (localModelManager.memoryPolicy.value == AiMemoryPolicy.STRICT_SEQUENTIAL) return true
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val availRamGb = info.availMem / (1024.0 * 1024.0 * 1024.0)
        return info.lowMemory || availRamGb < 2.2
    }

    private fun currentThermalStatus(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return 0
        return pm.currentThermalStatus
    }

    fun isDeviceWarmOrHot(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return currentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE
    }

    fun isDeviceOverheating(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return currentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE
    }

    /**
     * À appeler entre les chunks / chapitres : suspend l'inférence par paliers tant que l'appareil
     * est en état thermique sévère (jusqu'à 20 s max) tout en restant annulable immédiatement.
     */
    suspend fun awaitThermalSafety(
        isCancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {}
    ) {
        if (!isDeviceOverheating()) return
        var step = 0
        while (isDeviceOverheating() && step < MAX_THERMAL_WAIT_STEPS) {
            yield()
            if (isCancelled()) throw CancellationException("Traitement IA annulé pendant la pause thermique")
            step++
            onStatus("Pause thermique (${step * 4}s) pour protéger l'appareil…")
            delay(THERMAL_COOLDOWN_STEP_MS)
        }
    }

    /**
     * Exécute un bloc d'inférence avec le modèle demandé en garantissant :
     * 1. Vérification que le modèle GGUF est installé localement et valide ;
     * 2. Déchargement explicite du modèle précédent avant de charger le nouveau ;
     * 3. Configuration des hyperparamètres d'échantillonnage adaptés au modèle ;
     * 4. Pause thermique si le téléphone surchauffe.
     */
    suspend fun <T> withModel(
        modelId: LocalModelId,
        contextSize: Int = 4096,
        sampling: LlmSamplingParams = LlmSamplingParams.defaultFor(modelId),
        isCancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {},
        block: suspend (LocalLlmEngine) -> T
    ): T = mutex.withLock {
        val modelFile = localModelManager.getInstalledModelFile(modelId)
            ?: throw IllegalStateException(
                "Le modèle ${LocalModelCatalog.getSpec(modelId).displayName} n'est pas installé ou est incomplet. Téléchargez-le dans Paramètres → Traduction locale."
            )

        awaitThermalSafety(isCancelled = isCancelled, onStatus = onStatus)

        val current = engine.loadedModelId()
        if (current != modelId) {
            if (current != null) {
                onStatus("Déchargement de ${LocalModelCatalog.getSpec(current).displayName} (libération RAM)…")
                engine.unloadModel()
                trimMemoryRequested = false
                if (shouldUnloadBeforeSwitch()) {
                    delay(150L)
                }
            }
            onStatus("Chargement de ${LocalModelCatalog.getSpec(modelId).displayName}…")
        }

        engine.loadModel(
            modelId = modelId,
            modelPath = modelFile.absolutePath,
            contextSize = contextSize,
            threads = optimalThreadCount(),
            sampling = sampling
        )

        block(engine)
    }

    suspend fun releaseActiveModel() = mutex.withLock {
        if (engine.loadedModelId() != null) {
            engine.unloadModel()
        }
        trimMemoryRequested = false
    }

    suspend fun releaseModelIfLoaded(modelId: LocalModelId) = mutex.withLock {
        if (engine.loadedModelId() == modelId) {
            engine.unloadModel()
        }
    }

    fun onTrimMemory(level: Int) {
        // Ne pas décharger sur TRIM_MEMORY_UI_HIDDEN (simple passage en arrière-plan / écran verrouillé
        // pendant un Worker de traduction actif). Réagir uniquement à une vraie pression mémoire Android.
        val isRealMemoryPressure = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (isRealMemoryPressure) {
            trimMemoryRequested = true
            scope.launch {
                if (mutex.tryLock()) {
                    try {
                        engine.unloadModel()
                    } finally {
                        mutex.unlock()
                    }
                }
                for (hook in trimMemoryHooks) {
                    try {
                        hook()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
