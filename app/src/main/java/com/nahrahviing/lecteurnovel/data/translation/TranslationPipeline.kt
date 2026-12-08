package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.local.ChapterEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterTranslationJobEntity
import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.local.TranslationDao
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

data class PipelineProgressUpdate(
    val novelTitle: String,
    val passNumber: Int, // 0 = téléchargement original, 1 = LFM termes, 2 = HY-MT trad, 3 = LFM syntaxe, 4 = Contrôle qualité
    val passLabel: String,
    val currentChapterNumber: Int,
    val totalChaptersInBatch: Int,
    val overallProgressRatio: Float,
    val detailText: String
)

@Serializable
internal data class PersistedPass2Draft(
    val translatedTitle: String,
    val chunks: List<String>,
    val chunkReliabilities: List<Boolean> = emptyList()
)

private data class PendingQualityChapter(
    val chapter: ChapterEntity,
    val finalTitle: String,
    val sourceBlocks: List<String>,
    val polishedChunks: MutableList<String>,
    val totalChunks: Int
)

/**
 * Exécute le pipeline de traduction locale en 4 passes par lots (pass-batched) avec reprise exacte
 * sur le brouillon Passe 2 persisté en Room :
 *  - Passe 1 (LFM2.5-2.6B) : analyse terminologique + termes à ne pas traduire sur le lot.
 *  - Passe 2 (HY-MT1.5-1.8B) : traduction fidèle guidée par la Bible du roman (contexte 4096).
 *  - Passe 3 (LFM2.5-2.6B) : relecture bilingue + fluidification FR.
 *  - Passe 4 (Audit + ONNX LaBSE / E5-Lite optionnel) : scoring qualité, rattrapage chirurgical ciblé
 *    par LFM2.5 sur les blocs faibles, puis sauvegarde hors-ligne immédiate avec note de qualité.
 *
 * Et le pipeline de lissage monolingue FR en 3 passes (LFM2.5-2.6B + contrôle qualité).
 */
@Singleton
class TranslationPipeline @Inject constructor(
    private val orchestrator: ModelOrchestrator,
    private val novelRepository: NovelRepository,
    private val translationDao: TranslationDao,
    private val semanticScorer: SemanticQualityScorer
) {
    companion object {
        private const val MAX_REPAIRS_PER_CHAPTER = 3
    }

    private val draftJson = Json { ignoreUnknownKeys = true }

    init {
        orchestrator.registerTrimMemoryHook {
            semanticScorer.unloadModel()
        }
    }

    private fun encodePass2Draft(draft: PersistedPass2Draft): String =
        draftJson.encodeToString(draft)

    private fun decodePass2Draft(raw: String): PersistedPass2Draft? {
        if (raw.isBlank()) return null
        return try {
            draftJson.decodeFromString<PersistedPass2Draft>(raw)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun translateChaptersBatch(
        originalNovel: SavedNovelEntity,
        sourceChapters: List<ChapterEntity>,
        sourceLanguage: SourceLanguage,
        releaseModelAtEnd: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (PipelineProgressUpdate) -> Unit = {}
    ): Int {
        if (sourceChapters.isEmpty()) return 0

        val aiNovel = novelRepository.ensureAiTranslatedNovel(originalNovel, sourceLanguage)
        val total = sourceChapters.size
        val canonicalUrl = originalNovel.originalUrl

        val sourceChunksByChap = sourceChapters.associate { chap ->
            chap.chapterIndex to TranslationPrompts.splitIntoChunks(chap.content, sourceLanguage)
        }

        // Vérifier les jobs existants pour reprendre directement en Passe 3 si le brouillon Passe 2 est déjà valide
        val pass2Titles = mutableMapOf<Int, String>()
        val pass2DraftChunks = mutableMapOf<Int, List<String>>()
        val pass2ChunkReliabilities = mutableMapOf<Int, List<Boolean>>()
        val chaptersNeedingPass1And2 = mutableListOf<ChapterEntity>()
        val jobsToUpsert = mutableListOf<ChapterTranslationJobEntity>()

        for (chap in sourceChapters) {
            val expectedChunkCount = sourceChunksByChap[chap.chapterIndex]?.size ?: 0
            val existing = translationDao.getJob(canonicalUrl, chap.chapterIndex)
            val cachedDraft = existing
                ?.takeIf {
                    it.sourceLanguage.equals(sourceLanguage.code, ignoreCase = true) &&
                        it.pass2DraftContent.isNotBlank() &&
                        it.status != ChapterTranslationJobEntity.STATUS_COMPLETED
                }
                ?.let { decodePass2Draft(it.pass2DraftContent) }
                ?.takeIf { it.chunks.size == expectedChunkCount }

            if (cachedDraft != null) {
                pass2Titles[chap.chapterIndex] = cachedDraft.translatedTitle
                pass2DraftChunks[chap.chapterIndex] = cachedDraft.chunks
                pass2ChunkReliabilities[chap.chapterIndex] = cachedDraft.chunkReliabilities
            } else {
                chaptersNeedingPass1And2.add(chap)
                jobsToUpsert.add(
                    ChapterTranslationJobEntity(
                        id = existing?.id ?: 0L,
                        sourceNovelUrl = canonicalUrl,
                        translatedNovelUrl = aiNovel.originalUrl,
                        chapterIndex = chap.chapterIndex,
                        sourceLanguage = sourceLanguage.code,
                        status = ChapterTranslationJobEntity.STATUS_QUEUED,
                        currentPass = 0,
                        totalChunks = expectedChunkCount.coerceAtLeast(1)
                    )
                )
            }
        }
        if (jobsToUpsert.isNotEmpty()) {
            translationDao.upsertJobs(jobsToUpsert)
        }

        var completedChapters = 0

        try {
            // =========================================================================
            // PASSE 1 : LFM2.5-2.6B — Extraction des termes complexes & intouchables
            // =========================================================================
            if (chaptersNeedingPass1And2.isNotEmpty()) {
                val p1Total = chaptersNeedingPass1And2.size
                orchestrator.withModel(
                    modelId = LocalModelId.LFM_2_5_2_6B,
                    contextSize = 4096,
                    sampling = LlmSamplingParams.LFM_STRUCTURED_POLISH,
                    isCancelled = isCancelled,
                    onStatus = { status ->
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = originalNovel.title,
                                passNumber = 1,
                                passLabel = "Passe 1/4 • Analyse terminologique (LFM2.5)",
                                currentChapterNumber = 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.02f,
                                detailText = status
                            )
                        )
                    }
                ) { engine ->
                    chaptersNeedingPass1And2.forEachIndexed { idx, chap ->
                        yield()
                        if (isCancelled()) throw CancellationException("Traduction annulée")
                        orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                            onProgress(
                                PipelineProgressUpdate(
                                    novelTitle = originalNovel.title,
                                    passNumber = 1,
                                    passLabel = "Passe 1/4 • Pause thermique",
                                    currentChapterNumber = idx + 1,
                                    totalChaptersInBatch = total,
                                    overallProgressRatio = 0.04f + (idx.toFloat() / p1Total) * 0.18f,
                                    detailText = cooling
                                )
                            )
                        }

                        translationDao.updateJobProgress(
                            sourceNovelUrl = canonicalUrl,
                            chapterIndex = chap.chapterIndex,
                            status = ChapterTranslationJobEntity.STATUS_PASS1_TERMS,
                            currentPass = 1,
                            completedChunks = 0,
                            totalChunks = sourceChunksByChap[chap.chapterIndex]?.size ?: 1
                        )

                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = originalNovel.title,
                                passNumber = 1,
                                passLabel = "Passe 1/4 • Terminologie (LFM2.5)",
                                currentChapterNumber = idx + 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.04f + (idx.toFloat() / p1Total) * 0.18f,
                                detailText = "Analyse ch. ${chap.chapterIndex.coerceAtLeast(1)} (${idx + 1}/$p1Total)…"
                            )
                        )

                        val existingGlossary = translationDao.getGlossaryForNovelSync(canonicalUrl)
                        val prompt = TranslationPrompts.buildPass1TerminologyPrompt(
                            sourceLang = sourceLanguage,
                            chapterExcerpt = "${chap.title}\n\n${chap.content}",
                            existingEntries = existingGlossary
                        )

                        val rawJson = engine.complete(
                            prompt = prompt,
                            systemPrompt = TranslationPrompts.PASS1_SYSTEM_PROMPT,
                            maxTokens = 512
                        )
                        val extracted = TranslationPrompts.parsePass1TerminologyJson(rawJson)
                        mergeExtractedTermsIntoGlossary(canonicalUrl, sourceLanguage.code, existingGlossary, extracted)
                    }
                }
            }

            // =========================================================================
            // PASSE 2 : HY-MT1.5-1.8B — Traduction fidèle avec intervention terminologique
            // =========================================================================
            val mergedGlossary = translationDao.getGlossaryForNovelSync(canonicalUrl)
            val doNotTranslateSet = mergedGlossary
                .filter { it.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE }
                .map { it.sourceTerm }
                .toSet()

            if (chaptersNeedingPass1And2.isNotEmpty()) {
                val p2Total = chaptersNeedingPass1And2.size
                orchestrator.withModel(
                    modelId = LocalModelId.HY_MT_1_5_1_8B,
                    contextSize = 4096,
                    sampling = LlmSamplingParams.HY_MT_TRANSLATION,
                    isCancelled = isCancelled,
                    onStatus = { status ->
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = originalNovel.title,
                                passNumber = 2,
                                passLabel = "Passe 2/4 • Traduction (HY-MT1.5)",
                                currentChapterNumber = 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.24f,
                                detailText = status
                            )
                        )
                    }
                ) { engine ->
                    chaptersNeedingPass1And2.forEachIndexed { idx, chap ->
                        yield()
                        if (isCancelled()) throw CancellationException("Traduction annulée")

                        val chunks = sourceChunksByChap[chap.chapterIndex].orEmpty()
                        val totalChunks = chunks.size.coerceAtLeast(1)

                        translationDao.updateJobProgress(
                            sourceNovelUrl = canonicalUrl,
                            chapterIndex = chap.chapterIndex,
                            status = ChapterTranslationJobEntity.STATUS_PASS2_TRANSLATE,
                            currentPass = 2,
                            completedChunks = 0,
                            totalChunks = totalChunks
                        )

                        // Traduire et valider le titre du chapitre
                        val titlePrompt = TranslationPrompts.buildPass2HyMtPrompt(
                            sourceLang = sourceLanguage,
                            sourceBlock = chap.title,
                            glossaryEntries = mergedGlossary
                        )
                        val rawTranslatedTitle = engine.complete(prompt = titlePrompt, systemPrompt = "", maxTokens = 96)
                        val titleValidation = TranslationPrompts.validateTranslatedTitle(
                            originalTitle = chap.title,
                            rawTranslatedTitle = rawTranslatedTitle,
                            sourceLang = sourceLanguage,
                            doNotTranslate = doNotTranslateSet
                        )
                        pass2Titles[chap.chapterIndex] = titleValidation.text

                        // Traduire chaque bloc avec contexte glissant (2 derniers paragraphes FR)
                        val translatedChunks = mutableListOf<String>()
                        val chunkReliabilities = mutableListOf<Boolean>()
                        var prevContext = ""

                        chunks.forEachIndexed { chunkIdx, paragraphs ->
                            yield()
                            if (isCancelled()) throw CancellationException("Traduction annulée")
                            orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                                val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / p2Total
                                onProgress(
                                    PipelineProgressUpdate(
                                        novelTitle = originalNovel.title,
                                        passNumber = 2,
                                        passLabel = "Passe 2/4 • Pause thermique",
                                        currentChapterNumber = idx + 1,
                                        totalChaptersInBatch = total,
                                        overallProgressRatio = 0.25f + chunkRatio * 0.35f,
                                        detailText = cooling
                                    )
                                )
                            }

                            val blockText = paragraphs.joinToString("\n\n")
                            val prompt = TranslationPrompts.buildPass2HyMtPrompt(
                                sourceLang = sourceLanguage,
                                sourceBlock = blockText,
                                glossaryEntries = mergedGlossary,
                                previousFrenchContext = prevContext
                            )
                            val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / p2Total
                            onProgress(
                                PipelineProgressUpdate(
                                    novelTitle = originalNovel.title,
                                    passNumber = 2,
                                    passLabel = "Passe 2/4 • Traduction (HY-MT1.5)",
                                    currentChapterNumber = idx + 1,
                                    totalChaptersInBatch = total,
                                    overallProgressRatio = 0.25f + chunkRatio * 0.35f,
                                    detailText = "Ch. ${chap.chapterIndex.coerceAtLeast(1)} • bloc ${chunkIdx + 1}/$totalChunks"
                                )
                            )

                            val rawTranslated = engine.complete(
                                prompt = prompt,
                                systemPrompt = "",
                                maxTokens = TranslationPrompts.estimateMaxOutputTokens(
                                    sourceText = blockText,
                                    sourceLang = sourceLanguage,
                                    isPolish = false
                                )
                            )
                            val pass2Check = TranslationPrompts.validatePass2Translation(
                                sourceBlock = blockText,
                                rawTranslated = rawTranslated,
                                sourceLang = sourceLanguage,
                                doNotTranslate = doNotTranslateSet,
                                previousFrenchContext = prevContext
                            )
                            translatedChunks.add(pass2Check.text)
                            chunkReliabilities.add(pass2Check.isReliable)

                            if (pass2Check.isReliable) {
                                prevContext = pass2Check.text
                                    .split("\n")
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .takeLast(2)
                                    .joinToString("\n")
                            }

                            translationDao.updateJobProgress(
                                sourceNovelUrl = canonicalUrl,
                                chapterIndex = chap.chapterIndex,
                                status = ChapterTranslationJobEntity.STATUS_PASS2_TRANSLATE,
                                currentPass = 2,
                                completedChunks = chunkIdx + 1,
                                totalChunks = totalChunks
                            )
                        }

                        pass2DraftChunks[chap.chapterIndex] = translatedChunks
                        pass2ChunkReliabilities[chap.chapterIndex] = chunkReliabilities
                        translationDao.updateJobPass2Draft(
                            sourceNovelUrl = canonicalUrl,
                            chapterIndex = chap.chapterIndex,
                            draftContent = encodePass2Draft(
                                PersistedPass2Draft(
                                    translatedTitle = titleValidation.text,
                                    chunks = translatedChunks,
                                    chunkReliabilities = chunkReliabilities
                                )
                            )
                        )
                    }
                }
            }

            // =========================================================================
            // PASSE 3 : LFM2.5-2.6B — Relecture bilingue, correction & syntaxe FR
            // =========================================================================
            val pendingQualityChapters = mutableListOf<PendingQualityChapter>()

            orchestrator.withModel(
                modelId = LocalModelId.LFM_2_5_2_6B,
                contextSize = 4096,
                sampling = LlmSamplingParams.LFM_STRUCTURED_POLISH,
                isCancelled = isCancelled,
                onStatus = { status ->
                    onProgress(
                        PipelineProgressUpdate(
                            novelTitle = originalNovel.title,
                            passNumber = 3,
                            passLabel = "Passe 3/4 • Relecture & syntaxe FR (LFM2.5)",
                            currentChapterNumber = 1,
                            totalChaptersInBatch = total,
                            overallProgressRatio = 0.61f,
                            detailText = status
                        )
                    )
                }
            ) { engine ->
                sourceChapters.forEachIndexed { idx, chap ->
                    yield()
                    if (isCancelled()) throw CancellationException("Traduction annulée")

                    val srcChunks = sourceChunksByChap[chap.chapterIndex].orEmpty()
                    val draftChunks = pass2DraftChunks[chap.chapterIndex].orEmpty()
                    val draftReliabilities = pass2ChunkReliabilities[chap.chapterIndex].orEmpty()
                    val totalChunks = srcChunks.size.coerceAtLeast(1)
                    val sourceBlocks = mutableListOf<String>()
                    val polishedChunks = mutableListOf<String>()
                    var prevPolishedContext = ""

                    translationDao.updateJobProgress(
                        sourceNovelUrl = canonicalUrl,
                        chapterIndex = chap.chapterIndex,
                        status = ChapterTranslationJobEntity.STATUS_PASS3_POLISH,
                        currentPass = 3,
                        completedChunks = 0,
                        totalChunks = totalChunks
                    )

                    srcChunks.forEachIndexed { chunkIdx, paragraphs ->
                        yield()
                        if (isCancelled()) throw CancellationException("Traduction annulée")
                        orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                            val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / total
                            onProgress(
                                PipelineProgressUpdate(
                                    novelTitle = originalNovel.title,
                                    passNumber = 3,
                                    passLabel = "Passe 3/4 • Pause thermique",
                                    currentChapterNumber = idx + 1,
                                    totalChaptersInBatch = total,
                                    overallProgressRatio = 0.62f + chunkRatio * 0.25f,
                                    detailText = cooling
                                )
                            )
                        }

                        val sourceBlock = paragraphs.joinToString("\n\n")
                        sourceBlocks.add(sourceBlock)
                        val draftBlock = draftChunks.getOrNull(chunkIdx).orEmpty().ifBlank { sourceBlock }
                        val isReliable = draftReliabilities.getOrNull(chunkIdx) ?: true

                        val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / total
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = originalNovel.title,
                                passNumber = 3,
                                passLabel = "Passe 3/4 • Syntaxe FR (LFM2.5)",
                                currentChapterNumber = idx + 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.62f + chunkRatio * 0.25f,
                                detailText = "Relecture ch. ${chap.chapterIndex.coerceAtLeast(1)} • bloc ${chunkIdx + 1}/$totalChunks"
                            )
                        )

                        val polishPrompt = TranslationPrompts.buildPass3PolishPrompt(
                            sourceLang = sourceLanguage,
                            sourceBlock = sourceBlock,
                            pass2FrenchDraft = draftBlock,
                            glossaryEntries = mergedGlossary,
                            draftIsReliable = isReliable
                        )
                        val rawPolished = engine.complete(
                            prompt = polishPrompt,
                            systemPrompt = TranslationPrompts.PASS3_SYSTEM_PROMPT,
                            maxTokens = TranslationPrompts.estimateMaxOutputTokens(
                                sourceText = if (isReliable) draftBlock else sourceBlock,
                                sourceLang = sourceLanguage,
                                isPolish = isReliable
                            )
                        )
                        val validatedChunk = TranslationPrompts.validateAndFinalizePass3(
                            pass2Draft = draftBlock,
                            pass3Raw = rawPolished,
                            doNotTranslate = doNotTranslateSet,
                            draftIsReliable = isReliable,
                            sourceBlock = sourceBlock,
                            previousFrenchContext = prevPolishedContext
                        )
                        polishedChunks.add(validatedChunk)
                        prevPolishedContext = validatedChunk
                            .split("\n")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .takeLast(2)
                            .joinToString("\n")

                        translationDao.updateJobProgress(
                            sourceNovelUrl = canonicalUrl,
                            chapterIndex = chap.chapterIndex,
                            status = ChapterTranslationJobEntity.STATUS_PASS3_POLISH,
                            currentPass = 3,
                            completedChunks = chunkIdx + 1,
                            totalChunks = totalChunks
                        )
                    }

                    val draftTitle = pass2Titles[chap.chapterIndex] ?: chap.title
                    val finalTitle = if (draftTitle.length > 12) {
                        val titlePolishPrompt = TranslationPrompts.buildFrenchTitlePolishPrompt(
                            originalTitle = draftTitle,
                            glossaryEntries = mergedGlossary
                        )
                        val rawPolishedTitle = engine.complete(
                            prompt = titlePolishPrompt,
                            systemPrompt = TranslationPrompts.POLISH_ONLY_SYSTEM_PROMPT,
                            maxTokens = 80
                        )
                        TranslationPrompts.validatePolishedTitle(draftTitle, rawPolishedTitle)
                    } else {
                        draftTitle
                    }

                    pendingQualityChapters.add(
                        PendingQualityChapter(
                            chapter = chap,
                            finalTitle = finalTitle,
                            sourceBlocks = sourceBlocks,
                            polishedChunks = polishedChunks,
                            totalChunks = totalChunks
                        )
                    )
                }
            }

            // =========================================================================
            // PASSE 4 : Contrôle qualité (Audit + LaBSE / E5-Lite ONNX) + rattrapage ciblé
            //           + sauvegarde hors-ligne immédiate dans « Traduits par IA »
            // =========================================================================
            val (savedCount, avgQuality) = runQualityPassAndSave(
                novelTitle = originalNovel.title,
                pendingChapters = pendingQualityChapters,
                sourceLanguage = sourceLanguage,
                glossaryEntries = mergedGlossary,
                doNotTranslateSet = doNotTranslateSet,
                passNumber = 4,
                totalPasses = 4,
                progressStart = 0.88f,
                isCancelled = isCancelled,
                onProgress = onProgress
            ) { pending, finalChapterText, qualityReport ->
                novelRepository.saveTranslatedChapterOffline(
                    aiNovel = aiNovel,
                    chapterIndex = pending.chapter.chapterIndex,
                    translatedTitle = pending.finalTitle,
                    translatedContent = finalChapterText,
                    sourceChapterUrl = pending.chapter.url,
                    qualityScore = qualityReport.score,
                    qualitySummary = qualityReport.summary
                )

                translationDao.updateJobProgress(
                    sourceNovelUrl = canonicalUrl,
                    chapterIndex = pending.chapter.chapterIndex,
                    status = ChapterTranslationJobEntity.STATUS_COMPLETED,
                    currentPass = 4,
                    completedChunks = pending.totalChunks,
                    totalChunks = pending.totalChunks
                )
                // Purger le brouillon Passe 2 une fois le chapitre finalisé pour économiser l'espace SQLite
                translationDao.updateJobPass2Draft(canonicalUrl, pending.chapter.chapterIndex, "")
            }
            completedChapters = savedCount

            val qualitySuffix = avgQuality?.let { " • Qualité moy. $it/100" } ?: ""
            onProgress(
                PipelineProgressUpdate(
                    novelTitle = originalNovel.title,
                    passNumber = 4,
                    passLabel = "Traduction terminée",
                    currentChapterNumber = total,
                    totalChaptersInBatch = total,
                    overallProgressRatio = 1f,
                    detailText = "$completedChapters chapitre(s) enregistré(s)$qualitySuffix"
                )
            )
            return completedChapters
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                markIncompleteJobs(
                    canonicalUrl = canonicalUrl,
                    sourceChapters = sourceChapters,
                    targetStatus = ChapterTranslationJobEntity.STATUS_PAUSED,
                    errorMessage = null
                )
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                markIncompleteJobs(
                    canonicalUrl = canonicalUrl,
                    sourceChapters = sourceChapters,
                    targetStatus = ChapterTranslationJobEntity.STATUS_FAILED,
                    errorMessage = e.localizedMessage ?: "Erreur lors de la traduction"
                )
            }
            throw e
        } finally {
            if (releaseModelAtEnd) {
                withContext(NonCancellable) {
                    orchestrator.releaseActiveModel()
                    semanticScorer.unloadModel()
                }
            }
        }
    }

    /**
     * Exécute le pipeline de lissage monolingue FR pour un roman déjà traduit (modèle LFM2.5-2.6B uniquement) :
     *  - Passe 1/2 (LFM2.5-2.6B) : repérage des noms propres / termes récurrents dans la Bible du roman.
     *  - Passe 2/2 (LFM2.5-2.6B) : lissage syntaxique, grammatical et stylistique en français littéraire
     *    + sauvegarde hors-ligne immédiate dans la section dédiée « Romans lissés par IA ».
     */
    suspend fun polishChaptersBatch(
        sourceNovel: SavedNovelEntity,
        sourceChapters: List<ChapterEntity>,
        releaseModelAtEnd: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (PipelineProgressUpdate) -> Unit = {}
    ): Int {
        if (sourceChapters.isEmpty()) return 0

        val polishedNovel = novelRepository.ensureAiPolishedNovel(sourceNovel)
        val total = sourceChapters.size
        val glossaryKeyUrl = SavedNovelEntity.extractSourceUrl(sourceNovel.originalUrl)
        val polishJobKeyUrl = polishedNovel.originalUrl

        val sourceChunksByChap = sourceChapters.associate { chap ->
            chap.chapterIndex to TranslationPrompts.splitIntoChunks(chap.content, sourceLang = null)
        }

        // Initialiser la persistance des jobs de lissage en Room (clé dédiée ai_polish:: sans collision avec la traduction)
        val polishJobsToUpsert = sourceChapters.map { chap ->
            val existing = translationDao.getJob(polishJobKeyUrl, chap.chapterIndex)
            ChapterTranslationJobEntity(
                id = existing?.id ?: 0L,
                sourceNovelUrl = polishJobKeyUrl,
                translatedNovelUrl = polishedNovel.originalUrl,
                chapterIndex = chap.chapterIndex,
                sourceLanguage = "FR",
                status = ChapterTranslationJobEntity.STATUS_QUEUED,
                currentPass = 0,
                totalChunks = (sourceChunksByChap[chap.chapterIndex]?.size ?: 1).coerceAtLeast(1)
            )
        }
        if (polishJobsToUpsert.isNotEmpty()) {
            translationDao.upsertJobs(polishJobsToUpsert)
        }

        var completedChapters = 0
        val pendingPolishQuality = mutableListOf<PendingQualityChapter>()
        var polishMergedGlossary: List<NovelGlossaryEntryEntity> = emptyList()
        var polishDoNotTranslateSet: Set<String> = emptySet()

        try {
            orchestrator.withModel(
                modelId = LocalModelId.LFM_2_5_2_6B,
                contextSize = 4096,
                sampling = LlmSamplingParams.LFM_STRUCTURED_POLISH,
                isCancelled = isCancelled,
                onStatus = { status ->
                    onProgress(
                        PipelineProgressUpdate(
                            novelTitle = sourceNovel.title,
                            passNumber = 1,
                            passLabel = "Passe 1/3 • Préparation (LFM2.5)",
                            currentChapterNumber = 1,
                            totalChaptersInBatch = total,
                            overallProgressRatio = 0.02f,
                            detailText = status
                        )
                    )
                }
            ) { engine ->
                // =========================================================================
                // PASSE 1/3 : LFM2.5-2.6B — Extraction des noms propres & termes cohérents
                // =========================================================================
                sourceChapters.forEachIndexed { idx, chap ->
                    yield()
                    if (isCancelled()) throw CancellationException("Lissage annulé")
                    orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = sourceNovel.title,
                                passNumber = 1,
                                passLabel = "Passe 1/3 • Pause thermique",
                                currentChapterNumber = idx + 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.04f + (idx.toFloat() / total) * 0.16f,
                                detailText = cooling
                            )
                        )
                    }

                    onProgress(
                        PipelineProgressUpdate(
                            novelTitle = sourceNovel.title,
                            passNumber = 1,
                            passLabel = "Passe 1/3 • Cohérence & noms propres (LFM2.5)",
                            currentChapterNumber = idx + 1,
                            totalChaptersInBatch = total,
                            overallProgressRatio = 0.04f + (idx.toFloat() / total) * 0.16f,
                            detailText = "Analyse ch. ${chap.chapterIndex.coerceAtLeast(1)} (${idx + 1}/$total)…"
                        )
                    )

                    translationDao.updateJobProgress(
                        sourceNovelUrl = polishJobKeyUrl,
                        chapterIndex = chap.chapterIndex,
                        status = ChapterTranslationJobEntity.STATUS_PASS1_TERMS,
                        currentPass = 1,
                        completedChunks = 0,
                        totalChunks = (sourceChunksByChap[chap.chapterIndex]?.size ?: 1).coerceAtLeast(1)
                    )

                    val existingGlossary = translationDao.getGlossaryForNovelSync(glossaryKeyUrl)
                    val prompt = TranslationPrompts.buildFrenchPolishTermsPrompt(
                        chapterExcerpt = "${chap.title}\n\n${chap.content}",
                        existingEntries = existingGlossary
                    )
                    val rawJson = engine.complete(
                        prompt = prompt,
                        systemPrompt = TranslationPrompts.POLISH_TERMS_SYSTEM_PROMPT,
                        maxTokens = 512
                    )
                    val extracted = TranslationPrompts.parsePass1TerminologyJson(rawJson)
                    mergeExtractedTermsIntoGlossary(glossaryKeyUrl, "FR", existingGlossary, extracted)
                }

                // =========================================================================
                // PASSE 2/3 : LFM2.5-2.6B — Lissage syntaxique & stylistique FR
                // =========================================================================
                polishMergedGlossary = translationDao.getGlossaryForNovelSync(glossaryKeyUrl)
                polishDoNotTranslateSet = polishMergedGlossary
                    .filter { it.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE }
                    .map { it.sourceTerm }
                    .toSet()

                sourceChapters.forEachIndexed { idx, chap ->
                    yield()
                    if (isCancelled()) throw CancellationException("Lissage annulé")

                    val chunks = sourceChunksByChap[chap.chapterIndex].orEmpty()
                    val totalChunks = chunks.size.coerceAtLeast(1)
                    val sourceBlocks = mutableListOf<String>()
                    val polishedChunks = mutableListOf<String>()
                    var prevContext = ""

                    // Lissage dédié pour le titre (sans prompt de paragraphes/dialogues)
                    val polishedTitle = if (chap.title.length <= 16) {
                        chap.title
                    } else {
                        val titlePrompt = TranslationPrompts.buildFrenchTitlePolishPrompt(
                            originalTitle = chap.title,
                            glossaryEntries = polishMergedGlossary
                        )
                        val rawTitle = engine.complete(
                            prompt = titlePrompt,
                            systemPrompt = TranslationPrompts.POLISH_ONLY_SYSTEM_PROMPT,
                            maxTokens = 80
                        )
                        TranslationPrompts.validatePolishedTitle(chap.title, rawTitle)
                    }

                    chunks.forEachIndexed { chunkIdx, paragraphs ->
                        yield()
                        if (isCancelled()) throw CancellationException("Lissage annulé")
                        orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                            val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / total
                            onProgress(
                                PipelineProgressUpdate(
                                    novelTitle = sourceNovel.title,
                                    passNumber = 2,
                                    passLabel = "Passe 2/3 • Pause thermique",
                                    currentChapterNumber = idx + 1,
                                    totalChaptersInBatch = total,
                                    overallProgressRatio = 0.22f + chunkRatio * 0.63f,
                                    detailText = cooling
                                )
                            )
                        }

                        val blockText = paragraphs.joinToString("\n\n")
                        sourceBlocks.add(blockText)
                        val chunkRatio = (idx + (chunkIdx.toFloat() / totalChunks)) / total
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = sourceNovel.title,
                                passNumber = 2,
                                passLabel = "Passe 2/3 • Lissage syntaxe FR (LFM2.5)",
                                currentChapterNumber = idx + 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = 0.22f + chunkRatio * 0.63f,
                                detailText = "Lissage ch. ${chap.chapterIndex.coerceAtLeast(1)} • bloc ${chunkIdx + 1}/$totalChunks"
                            )
                        )

                        val polishPrompt = TranslationPrompts.buildFrenchPolishOnlyPrompt(
                            frenchBlock = blockText,
                            glossaryEntries = polishMergedGlossary,
                            previousFrenchContext = prevContext
                        )
                        val rawPolished = engine.complete(
                            prompt = polishPrompt,
                            systemPrompt = TranslationPrompts.POLISH_ONLY_SYSTEM_PROMPT,
                            maxTokens = TranslationPrompts.estimateMaxOutputTokens(
                                sourceText = blockText,
                                sourceLang = null,
                                isPolish = true
                            )
                        )
                        val validated = TranslationPrompts.validateAndFinalizeFrenchPolish(
                            originalFrench = blockText,
                            polishedRaw = rawPolished,
                            doNotTranslate = polishDoNotTranslateSet,
                            previousFrenchContext = prevContext
                        )
                        polishedChunks.add(validated)

                        translationDao.updateJobProgress(
                            sourceNovelUrl = polishJobKeyUrl,
                            chapterIndex = chap.chapterIndex,
                            status = ChapterTranslationJobEntity.STATUS_PASS3_POLISH,
                            currentPass = 2,
                            completedChunks = chunkIdx + 1,
                            totalChunks = totalChunks
                        )

                        prevContext = validated
                            .split("\n")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .takeLast(2)
                            .joinToString("\n")
                    }

                    pendingPolishQuality.add(
                        PendingQualityChapter(
                            chapter = chap,
                            finalTitle = polishedTitle,
                            sourceBlocks = sourceBlocks,
                            polishedChunks = polishedChunks,
                            totalChunks = totalChunks
                        )
                    )
                }
            }

            // =========================================================================
            // PASSE 3/3 : Contrôle qualité + rattrapage ciblé + sauvegarde hors-ligne
            // =========================================================================
            val (savedCount, avgQuality) = runQualityPassAndSave(
                novelTitle = sourceNovel.title,
                pendingChapters = pendingPolishQuality,
                sourceLanguage = null,
                glossaryEntries = polishMergedGlossary,
                doNotTranslateSet = polishDoNotTranslateSet,
                passNumber = 3,
                totalPasses = 3,
                progressStart = 0.86f,
                isCancelled = isCancelled,
                onProgress = onProgress
            ) { pending, finalChapterText, qualityReport ->
                novelRepository.savePolishedChapterOffline(
                    polishedNovel = polishedNovel,
                    chapterIndex = pending.chapter.chapterIndex,
                    polishedTitle = pending.finalTitle,
                    polishedContent = finalChapterText,
                    sourceChapterUrl = pending.chapter.url,
                    qualityScore = qualityReport.score,
                    qualitySummary = qualityReport.summary
                )
                translationDao.updateJobProgress(
                    sourceNovelUrl = polishJobKeyUrl,
                    chapterIndex = pending.chapter.chapterIndex,
                    status = ChapterTranslationJobEntity.STATUS_COMPLETED,
                    currentPass = 3,
                    completedChunks = pending.totalChunks,
                    totalChunks = pending.totalChunks
                )
            }
            completedChapters = savedCount

            val qualitySuffix = avgQuality?.let { " • Qualité moy. $it/100" } ?: ""
            onProgress(
                PipelineProgressUpdate(
                    novelTitle = sourceNovel.title,
                    passNumber = 3,
                    passLabel = "Lissage terminé",
                    currentChapterNumber = total,
                    totalChaptersInBatch = total,
                    overallProgressRatio = 1f,
                    detailText = "$completedChapters chapitre(s) enregistré(s)$qualitySuffix"
                )
            )
            return completedChapters
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                markIncompleteJobs(
                    canonicalUrl = polishJobKeyUrl,
                    sourceChapters = sourceChapters,
                    targetStatus = ChapterTranslationJobEntity.STATUS_PAUSED,
                    errorMessage = null
                )
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                markIncompleteJobs(
                    canonicalUrl = polishJobKeyUrl,
                    sourceChapters = sourceChapters,
                    targetStatus = ChapterTranslationJobEntity.STATUS_FAILED,
                    errorMessage = e.localizedMessage ?: "Erreur lors du lissage"
                )
            }
            throw e
        } finally {
            if (releaseModelAtEnd) {
                withContext(NonCancellable) {
                    orchestrator.releaseActiveModel()
                    semanticScorer.unloadModel()
                }
            }
        }
    }

    /**
     * Exécute la passe finale de contrôle qualité (audit déterministe + scoring sémantique ONNX
     * LaBSE/E5-Lite optionnel), lance une réparation chirurgicale par LFM2.5 uniquement sur les
     * blocs notés sous le seuil (max 3/chapitre), puis sauvegarde chaque chapitre avec son score.
     *
     * IMPORTANT : doit toujours être appelée EN DEHORS d'un bloc `orchestrator.withModel(...)`
     * car `ModelOrchestrator.mutex` est non réentrant.
     */
    private suspend fun runQualityPassAndSave(
        novelTitle: String,
        pendingChapters: List<PendingQualityChapter>,
        sourceLanguage: SourceLanguage?,
        glossaryEntries: List<NovelGlossaryEntryEntity>,
        doNotTranslateSet: Set<String>,
        passNumber: Int,
        totalPasses: Int,
        progressStart: Float,
        isCancelled: () -> Boolean,
        onProgress: (PipelineProgressUpdate) -> Unit,
        onSaveChapter: suspend (PendingQualityChapter, String, ChapterQualityReport) -> Unit
    ): Pair<Int, Int?> {
        if (pendingChapters.isEmpty()) return 0 to null

        val total = pendingChapters.size
        val activeQualityModel = semanticScorer.resolveActiveModelId()
        val qualityLabel = when (activeQualityModel) {
            LocalModelId.QUALITY_LABSE_MAX -> "LaBSE"
            LocalModelId.QUALITY_E5_LITE -> "E5-Lite"
            else -> "Audit"
        }
        val strictRam = orchestrator.shouldUnloadBeforeSwitch()

        // Sur les téléphones à RAM limitée, décharger LFM2.5 avant de charger LaBSE (~475 Mo)
        if (activeQualityModel == LocalModelId.QUALITY_LABSE_MAX && strictRam) {
            onProgress(
                PipelineProgressUpdate(
                    novelTitle = novelTitle,
                    passNumber = passNumber,
                    passLabel = "Passe $passNumber/$totalPasses • Contrôle qualité ($qualityLabel)",
                    currentChapterNumber = 1,
                    totalChaptersInBatch = total,
                    overallProgressRatio = progressStart,
                    detailText = "Libération RAM avant évaluation sémantique ($qualityLabel)…"
                )
            )
            orchestrator.releaseActiveModel()
        }

        val reportsByChapter = LinkedHashMap<Int, MutableList<ChunkQualityReport>>(total)
        val repairTargets = mutableListOf<Pair<PendingQualityChapter, Int>>()
        val scoreSpan = (0.98f - progressStart) * 0.6f

        pendingChapters.forEachIndexed { idx, pending ->
            yield()
            if (isCancelled()) throw CancellationException("Contrôle qualité annulé")

            val chunkReports = mutableListOf<ChunkQualityReport>()
            var flaggedForChapter = 0
            val chunkCount = pending.polishedChunks.size.coerceAtLeast(1)

            pending.polishedChunks.forEachIndexed { chunkIdx, frBlock ->
                yield()
                if (isCancelled()) throw CancellationException("Contrôle qualité annulé")

                val srcBlock = pending.sourceBlocks.getOrNull(chunkIdx).orEmpty()
                val det = TranslationQualityEvaluator.evaluateDeterministic(
                    sourceBlock = srcBlock,
                    frenchBlock = frBlock,
                    sourceLang = sourceLanguage,
                    glossaryEntries = glossaryEntries
                )
                val sem = if (activeQualityModel != null) {
                    semanticScorer.scoreSemanticFidelity(
                        sourceText = srcBlock,
                        frenchText = frBlock,
                        threads = orchestrator.optimalThreadCount().coerceAtMost(4)
                    )
                } else {
                    null
                }
                val combined = TranslationQualityEvaluator.combineScores(det, sem)
                chunkReports.add(combined)
                if (combined.needsRepair && flaggedForChapter < MAX_REPAIRS_PER_CHAPTER) {
                    repairTargets.add(pending to chunkIdx)
                    flaggedForChapter++
                }

                val ratio = (idx + (chunkIdx + 1).toFloat() / chunkCount) / total
                onProgress(
                    PipelineProgressUpdate(
                        novelTitle = novelTitle,
                        passNumber = passNumber,
                        passLabel = "Passe $passNumber/$totalPasses • Contrôle qualité ($qualityLabel)",
                        currentChapterNumber = idx + 1,
                        totalChaptersInBatch = total,
                        overallProgressRatio = progressStart + ratio * scoreSpan,
                        detailText = "Audit ch. ${pending.chapter.chapterIndex.coerceAtLeast(1)} • bloc ${chunkIdx + 1}/$chunkCount (${combined.totalScore}/100)"
                    )
                )
            }
            reportsByChapter[pending.chapter.chapterIndex] = chunkReports
        }

        val repairedCounts = mutableMapOf<Int, Int>()
        if (repairTargets.isNotEmpty()) {
            // Libérer l'encodeur ONNX sur appareil à RAM limitée avant de recharger LFM2.5
            if (activeQualityModel != null && strictRam) {
                semanticScorer.unloadModel()
            }
            val canRescoreSemantic = activeQualityModel != null && !strictRam
            val repairBase = progressStart + scoreSpan
            val repairSpan = 0.98f - repairBase

            orchestrator.withModel(
                modelId = LocalModelId.LFM_2_5_2_6B,
                contextSize = 4096,
                sampling = LlmSamplingParams.LFM_STRUCTURED_POLISH,
                isCancelled = isCancelled,
                onStatus = { status ->
                    onProgress(
                        PipelineProgressUpdate(
                            novelTitle = novelTitle,
                            passNumber = passNumber,
                            passLabel = "Passe $passNumber/$totalPasses • Correction ciblée (LFM2.5)",
                            currentChapterNumber = 1,
                            totalChaptersInBatch = total,
                            overallProgressRatio = repairBase,
                            detailText = status
                        )
                    )
                }
            ) { engine ->
                repairTargets.forEachIndexed { rIdx, (pending, chunkIdx) ->
                    yield()
                    if (isCancelled()) throw CancellationException("Correction qualité annulée")
                    orchestrator.awaitThermalSafety(isCancelled = isCancelled) { cooling ->
                        onProgress(
                            PipelineProgressUpdate(
                                novelTitle = novelTitle,
                                passNumber = passNumber,
                                passLabel = "Passe $passNumber/$totalPasses • Pause thermique",
                                currentChapterNumber = 1,
                                totalChaptersInBatch = total,
                                overallProgressRatio = repairBase + ((rIdx.toFloat() / repairTargets.size) * repairSpan),
                                detailText = cooling
                            )
                        )
                    }

                    val chapReports = reportsByChapter[pending.chapter.chapterIndex] ?: return@forEachIndexed
                    val oldReport = chapReports[chunkIdx]
                    val srcBlock = pending.sourceBlocks.getOrNull(chunkIdx).orEmpty()
                    val curFr = pending.polishedChunks[chunkIdx]
                    val prevCtx = if (chunkIdx > 0) {
                        pending.polishedChunks[chunkIdx - 1]
                            .split("\n")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .takeLast(2)
                            .joinToString("\n")
                    } else {
                        ""
                    }

                    onProgress(
                        PipelineProgressUpdate(
                            novelTitle = novelTitle,
                            passNumber = passNumber,
                            passLabel = "Passe $passNumber/$totalPasses • Correction ciblée (LFM2.5)",
                            currentChapterNumber = (rIdx + 1).coerceAtMost(total),
                            totalChaptersInBatch = total,
                            overallProgressRatio = repairBase + ((rIdx.toFloat() / repairTargets.size) * repairSpan),
                            detailText = "Rattrapage ch. ${pending.chapter.chapterIndex.coerceAtLeast(1)} • bloc ${chunkIdx + 1} (${rIdx + 1}/${repairTargets.size})"
                        )
                    )

                    val repairPrompt = TranslationQualityEvaluator.buildTargetedRepairPrompt(
                        sourceLang = sourceLanguage,
                        sourceBlock = srcBlock,
                        currentFrenchBlock = curFr,
                        issues = oldReport.issues,
                        glossaryEntries = glossaryEntries
                    )
                    val rawRepaired = engine.complete(
                        prompt = repairPrompt,
                        systemPrompt = if (sourceLanguage != null) {
                            TranslationPrompts.PASS3_SYSTEM_PROMPT
                        } else {
                            TranslationPrompts.POLISH_ONLY_SYSTEM_PROMPT
                        },
                        maxTokens = TranslationPrompts.estimateMaxOutputTokens(
                            sourceText = curFr.ifBlank { srcBlock },
                            sourceLang = sourceLanguage,
                            isPolish = true
                        )
                    )
                    val candidate = if (sourceLanguage != null) {
                        TranslationPrompts.validateAndFinalizePass3(
                            pass2Draft = curFr,
                            pass3Raw = rawRepaired,
                            doNotTranslate = doNotTranslateSet,
                            draftIsReliable = true,
                            sourceBlock = srcBlock,
                            previousFrenchContext = prevCtx
                        )
                    } else {
                        TranslationPrompts.validateAndFinalizeFrenchPolish(
                            originalFrench = curFr,
                            polishedRaw = rawRepaired,
                            doNotTranslate = doNotTranslateSet,
                            previousFrenchContext = prevCtx
                        )
                    }

                    val newDet = TranslationQualityEvaluator.evaluateDeterministic(
                        sourceBlock = srcBlock,
                        frenchBlock = candidate,
                        sourceLang = sourceLanguage,
                        glossaryEntries = glossaryEntries
                    )
                    val newSem = if (canRescoreSemantic) {
                        semanticScorer.scoreSemanticFidelity(
                            sourceText = srcBlock,
                            frenchText = candidate,
                            threads = orchestrator.optimalThreadCount().coerceAtMost(4)
                        )
                    } else {
                        null
                    }

                    val oldCritical = oldReport.issues.any { it.startsWith("CRITIQUE:") }
                    val candidateReport = if (newSem != null) {
                        TranslationQualityEvaluator.combineScores(newDet, newSem)
                    } else if (oldReport.semanticScore != null) {
                        val updatedBlend = (newDet.deterministicScore * 0.45 + oldReport.semanticScore * 0.55).toInt()
                        newDet.copy(
                            totalScore = maxOf(oldReport.totalScore, updatedBlend).coerceIn(0, 100),
                            semanticScore = oldReport.semanticScore,
                            semanticModelName = oldReport.semanticModelName
                        )
                    } else {
                        newDet
                    }
                    val newCritical = candidateReport.issues.any { it.startsWith("CRITIQUE:") }

                    val improved = if (newSem != null) {
                        candidateReport.totalScore > oldReport.totalScore ||
                            (oldCritical && !newCritical && candidateReport.totalScore >= oldReport.totalScore - 2)
                    } else {
                        (newDet.deterministicScore > oldReport.deterministicScore && (!newCritical || !oldCritical)) ||
                            (oldCritical && !newCritical)
                    }

                    if (improved && candidate.isNotBlank() && candidate != curFr) {
                        pending.polishedChunks[chunkIdx] = candidate
                        chapReports[chunkIdx] = candidateReport
                        repairedCounts[pending.chapter.chapterIndex] =
                            (repairedCounts[pending.chapter.chapterIndex] ?: 0) + 1
                    }
                }
            }
        }

        val chapterScores = mutableListOf<Int>()
        var saved = 0
        for (pending in pendingChapters) {
            val finalChapterText = TranslationPrompts.joinChunksWithoutOverlap(pending.polishedChunks)
            val chapReports = reportsByChapter[pending.chapter.chapterIndex].orEmpty()
            val repairedCount = repairedCounts[pending.chapter.chapterIndex] ?: 0
            val qualityReport = TranslationQualityEvaluator.summarizeChapter(chapReports, repairedCount)
            chapterScores.add(qualityReport.score)
            onSaveChapter(pending, finalChapterText, qualityReport)
            saved++
        }

        val avgScore = chapterScores.takeIf { it.isNotEmpty() }?.average()?.toInt()
        return saved to avgScore
    }

    private suspend fun markIncompleteJobs(
        canonicalUrl: String,
        sourceChapters: List<ChapterEntity>,
        targetStatus: String,
        errorMessage: String?
    ) {
        sourceChapters.forEach { chap ->
            val existing = translationDao.getJob(canonicalUrl, chap.chapterIndex)
            if (existing != null && existing.status != ChapterTranslationJobEntity.STATUS_COMPLETED) {
                translationDao.updateJobProgress(
                    sourceNovelUrl = canonicalUrl,
                    chapterIndex = chap.chapterIndex,
                    status = targetStatus,
                    currentPass = existing.currentPass,
                    completedChunks = existing.completedChunks,
                    totalChunks = existing.totalChunks,
                    errorMessage = errorMessage
                )
            }
        }
    }

    private suspend fun mergeExtractedTermsIntoGlossary(
        novelUrl: String,
        sourceLanguageCode: String,
        existing: List<NovelGlossaryEntryEntity>,
        extracted: Pass1TerminologyResult
    ) {
        val lockedSources = existing
            .filter { it.isLockedByUser }
            .map { it.sourceTerm.lowercase() }
            .toSet()
        val existingSources = existing
            .map { it.sourceTerm.lowercase() }
            .toSet()

        val toInsert = mutableListOf<NovelGlossaryEntryEntity>()

        for (term in extracted.doNotTranslate) {
            val key = term.lowercase()
            if (key in lockedSources || key in existingSources) continue
            toInsert.add(
                NovelGlossaryEntryEntity(
                    novelUrl = novelUrl,
                    sourceTerm = term,
                    targetTerm = term,
                    entryType = NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE,
                    note = "Ne pas traduire (détecté par LFM2.5)",
                    sourceLanguage = sourceLanguageCode,
                    isLockedByUser = false
                )
            )
        }

        for (item in extracted.complexTerms) {
            val key = item.source.lowercase()
            if (key in lockedSources || key in existingSources) continue
            if (toInsert.any { it.sourceTerm.equals(item.source, ignoreCase = true) }) continue
            toInsert.add(
                NovelGlossaryEntryEntity(
                    novelUrl = novelUrl,
                    sourceTerm = item.source,
                    targetTerm = item.fr,
                    entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY,
                    note = item.note,
                    sourceLanguage = sourceLanguageCode,
                    isLockedByUser = false
                )
            )
        }

        if (toInsert.isNotEmpty()) {
            translationDao.upsertGlossaryEntries(toInsert)
        }
    }
}
