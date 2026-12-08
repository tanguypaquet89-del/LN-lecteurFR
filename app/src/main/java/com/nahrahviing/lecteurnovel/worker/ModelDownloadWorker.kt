package com.nahrahviing.lecteurnovel.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.translation.HfGgufFileInfo
import com.nahrahviing.lecteurnovel.data.translation.LocalModelCatalog
import com.nahrahviing.lecteurnovel.data.translation.LocalModelFormat
import com.nahrahviing.lecteurnovel.data.translation.LocalModelId
import com.nahrahviing.lecteurnovel.data.translation.LocalModelSpec
import com.nahrahviing.lecteurnovel.data.translation.LocalModelStorage
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

@HiltWorker
class ModelDownloadWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val KEY_MODEL_ID = "MODEL_ID"
        const val KEY_BYTES_DOWNLOADED = "BYTES_DOWNLOADED"
        const val KEY_TOTAL_BYTES = "TOTAL_BYTES"
        const val KEY_STATUS_TEXT = "STATUS_TEXT"
        const val KEY_ERROR = "ERROR"

        private const val USER_AGENT = "LN-lecteurFR/1.4 (Android; arm64-v8a)"
        private const val MAX_REDIRECTS = 8
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 350L

        fun uniqueWorkName(modelId: LocalModelId): String = "hf_model_download_${modelId.storageKey}"
    }

    private fun notificationIdFor(modelId: LocalModelId): Int =
        4200 + modelId.ordinal

    private fun createForegroundInfo(
        modelId: LocalModelId,
        displayName: String,
        progressPct: Int,
        statusText: String
    ): ForegroundInfo {
        val cancelIntent = WorkManager.getInstance(context).createCancelPendingIntent(id)
        val notifId = notificationIdFor(modelId)
        val notification = NotificationHelper.createDownloadNotification(
            context = context,
            novelTitle = displayName,
            progress = progressPct.coerceIn(0, 100),
            max = 100,
            statusText = statusText,
            cancelPendingIntent = cancelIntent
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private suspend fun setForegroundSafely(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Sur Android 12+, un retry en arrière-plan peut lever ForegroundServiceStartNotAllowedException
        }
    }

    private fun setForegroundAsyncSafely(info: ForegroundInfo) {
        try {
            setForegroundAsync(info)
        } catch (_: Exception) {
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val modelKey = inputData.getString(KEY_MODEL_ID)
        val modelId = LocalModelId.fromStorageKey(modelKey)
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "Modèle inconnu"))
        val spec = LocalModelCatalog.getSpec(modelId)

        NotificationHelper.initChannels(context)

        try {
            if (LocalModelStorage.isModelInstalled(context, modelId)) {
                val installedSize = LocalModelStorage.getInstalledModelSizeBytes(context, modelId)
                return@withContext Result.success(
                    workDataOf(
                        KEY_MODEL_ID to modelId.storageKey,
                        KEY_BYTES_DOWNLOADED to installedSize,
                        KEY_TOTAL_BYTES to installedSize,
                        KEY_STATUS_TEXT to "Modèle déjà installé"
                    )
                )
            }

            setForegroundSafely(createForegroundInfo(modelId, spec.displayName, 0, "Résolution sur Hugging Face…"))
            setProgress(
                workDataOf(
                    KEY_MODEL_ID to modelId.storageKey,
                    KEY_BYTES_DOWNLOADED to LocalModelStorage.getPartialSizeBytes(context, modelId),
                    KEY_TOTAL_BYTES to spec.estimatedSizeBytes,
                    KEY_STATUS_TEXT to "Résolution sur Hugging Face…"
                )
            )

            // 1. Résoudre le fichier GGUF officiel et vérifier la compatibilité avec un éventuel .part existant
            val existingMeta = LocalModelStorage.loadMetadata(context, modelId)
            val partialFile = LocalModelStorage.getPartialModelFile(context, modelId)
            val resolvedInfo = resolveAndValidateFileInfo(spec, existingMeta, partialFile)
                ?: return@withContext failWith(
                    modelId,
                    "Impossible de récupérer la liste officielle des fichiers sur Hugging Face (${spec.huggingFaceRepoId})."
                )

            LocalModelStorage.saveMetadata(context, modelId, resolvedInfo)

            val finalFile = LocalModelStorage.getModelFile(context, modelId)
            val existingOffset = if (partialFile.exists()) partialFile.length() else 0L
            val remainingBytes = (resolvedInfo.sizeBytes - existingOffset).coerceAtLeast(0L)

            if (!LocalModelStorage.hasEnoughSpaceFor(context, remainingBytes)) {
                val neededGb = (remainingBytes + 500L * 1024L * 1024L) / (1024.0 * 1024.0 * 1024.0)
                return@withContext failWith(
                    modelId,
                    String.format(Locale.FRANCE, "Espace disque insuffisant (%.2f Go libres requis).", neededGb)
                )
            }

            if (isStopped) {
                NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
                return@withContext Result.failure()
            }

            // 2. Télécharger avec reprise HTTP Range
            val downloadResult = downloadWithResume(
                modelId = modelId,
                spec = spec,
                info = resolvedInfo,
                partialFile = partialFile
            )
            if (downloadResult != null) {
                return@withContext failWith(modelId, downloadResult)
            }

            if (isStopped) {
                NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
                return@withContext Result.failure()
            }

            // 3. Vérification de taille, d'en-tête GGUF et de SHA-256 LFS officielle
            setForegroundSafely(createForegroundInfo(modelId, spec.displayName, 99, "Vérification d'intégrité SHA-256…"))
            setProgress(
                workDataOf(
                    KEY_MODEL_ID to modelId.storageKey,
                    KEY_BYTES_DOWNLOADED to partialFile.length(),
                    KEY_TOTAL_BYTES to resolvedInfo.sizeBytes,
                    KEY_STATUS_TEXT to "Vérification d'intégrité SHA-256…"
                )
            )

            val actualSize = partialFile.length()
            if (resolvedInfo.sizeBytes > 0L && actualSize != resolvedInfo.sizeBytes) {
                partialFile.delete()
                return@withContext failWith(
                    modelId,
                    "Taille du fichier incomplète ($actualSize / ${resolvedInfo.sizeBytes} octets). Réessayez."
                )
            }

            val validFormat = when (spec.format) {
                LocalModelFormat.GGUF -> LocalModelStorage.isValidGgufFile(partialFile, resolvedInfo.sizeBytes)
                LocalModelFormat.ONNX -> LocalModelStorage.isValidOnnxFile(partialFile, resolvedInfo.sizeBytes)
            }
            if (!validFormat) {
                partialFile.delete()
                val expectedLabel = if (spec.format == LocalModelFormat.ONNX) "ONNX" else "GGUF"
                return@withContext failWith(
                    modelId,
                    "Le fichier téléchargé n'est pas un modèle $expectedLabel valide. Réessayez."
                )
            }

            val expectedSha = resolvedInfo.sha256
            if (!expectedSha.isNullOrBlank()) {
                val actualSha = LocalModelStorage.computeSha256(partialFile) { isStopped }
                if (isStopped) {
                    NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
                    return@withContext Result.failure()
                }
                if (!expectedSha.equals(actualSha, ignoreCase = true)) {
                    partialFile.delete()
                    return@withContext failWith(
                        modelId,
                        "Empreinte SHA-256 invalide : le téléchargement est corrompu et a été réinitialisé."
                    )
                }
            }

            // 3b. Télécharger le fichier tokenizer compagnon (vocab.txt / tokenizer.json) pour les modèles ONNX
            val companionRemotePath = spec.companionTokenizerFilePath
            if (!companionRemotePath.isNullOrBlank()) {
                val tokTarget = LocalModelStorage.getTokenizerFile(context, modelId)
                val tokPart = LocalModelStorage.getPartialTokenizerFile(context, modelId)
                if (tokTarget != null && tokPart != null) {
                    setForegroundSafely(createForegroundInfo(modelId, spec.displayName, 99, "Téléchargement du tokenizer…"))
                    val tokError = downloadSimpleFile(spec.buildResolveUrl(companionRemotePath), tokPart)
                    if (tokError != null) {
                        tokPart.delete()
                        return@withContext failWith(modelId, tokError)
                    }
                    if (isStopped) {
                        NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
                        return@withContext Result.failure()
                    }
                    if (tokTarget.exists()) tokTarget.delete()
                    if (!tokPart.renameTo(tokTarget)) {
                        return@withContext failWith(modelId, "Impossible d'enregistrer le fichier tokenizer.")
                    }
                }
            }

            // 4. Finalisation atomique (.part -> .gguf / .onnx)
            if (finalFile.exists()) finalFile.delete()
            val renamed = partialFile.renameTo(finalFile)
            if (!renamed) {
                return@withContext failWith(modelId, "Impossible d'enregistrer le fichier modèle final.")
            }

            NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
            NotificationHelper.showDownloadCompleteNotification(
                context = context,
                novelTitle = "Modèle IA ${spec.displayName}",
                notificationId = notificationIdFor(modelId) + 100
            )

            Result.success(
                workDataOf(
                    KEY_MODEL_ID to modelId.storageKey,
                    KEY_BYTES_DOWNLOADED to finalFile.length(),
                    KEY_TOTAL_BYTES to finalFile.length(),
                    KEY_STATUS_TEXT to "Installé"
                )
            )
        } catch (e: CancellationException) {
            // Pause / annulation : conserver le fichier .part pour permettre la reprise !
            NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
            throw e
        } catch (e: Exception) {
            NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
            if (runAttemptCount < 2 && e is IOException) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_MODEL_ID to modelId.storageKey,
                        KEY_ERROR to (e.localizedMessage ?: "Erreur réseau lors du téléchargement")
                    )
                )
            }
        }
    }

    private fun failWith(modelId: LocalModelId, message: String): Result {
        NotificationHelper.cancelNotification(context, notificationIdFor(modelId))
        return Result.failure(
            workDataOf(
                KEY_MODEL_ID to modelId.storageKey,
                KEY_ERROR to message
            )
        )
    }

    /**
     * Interroge Hugging Face pour vérifier que la révision/taille/SHA-256 du fichier n'a pas changé
     * depuis une pause précédente ; si le fichier distant a changé, purge le `.part` obsolète avant reprise.
     */
    private fun resolveAndValidateFileInfo(
        spec: LocalModelSpec,
        existingMeta: HfGgufFileInfo?,
        partialFile: java.io.File
    ): HfGgufFileInfo? {
        val remoteInfo = fetchRemoteFileInfo(spec)
        if (remoteInfo != null) {
            if (existingMeta != null && partialFile.exists()) {
                val changedFile = existingMeta.filePath != remoteInfo.filePath ||
                    existingMeta.sizeBytes != remoteInfo.sizeBytes ||
                    (!existingMeta.sha256.isNullOrBlank() && !remoteInfo.sha256.isNullOrBlank() &&
                        !existingMeta.sha256.equals(remoteInfo.sha256, ignoreCase = true))
                if (changedFile) {
                    partialFile.delete()
                }
            }
            return remoteInfo
        }
        return existingMeta?.takeIf { it.repoId == spec.huggingFaceRepoId }
    }

    private fun fetchRemoteFileInfo(spec: LocalModelSpec): HfGgufFileInfo? {
        val connection = openHttpsConnectionWithRedirects(spec.treeApiUrl, rangeStart = null)
            ?: return null
        return try {
            val code = connection.responseCode
            if (code in 200..299) {
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                LocalModelCatalog.resolveBestModelEntry(spec, body)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadSimpleFile(url: String, targetFile: java.io.File): String? {
        val conn = openHttpsConnectionWithRedirects(url, rangeStart = null)
            ?: return "Impossible de télécharger le fichier tokenizer depuis Hugging Face."
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                return "Réponse inattendue pour le tokenizer (HTTP $code)."
            }
            val buffer = ByteArray(BUFFER_SIZE)
            BufferedInputStream(conn.inputStream, BUFFER_SIZE).use { input ->
                FileOutputStream(targetFile, false).use { output ->
                    while (true) {
                        if (isStopped) return null
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (targetFile.length() < 1024L) {
                "Fichier tokenizer incomplet ou vide."
            } else {
                null
            }
        } catch (e: Exception) {
            "Erreur téléchargement tokenizer : ${e.localizedMessage ?: e.message}"
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Retourne `null` en cas de succès, ou un message d'erreur explicite en cas d'échec.
     */
    private suspend fun downloadWithResume(
        modelId: LocalModelId,
        spec: LocalModelSpec,
        info: HfGgufFileInfo,
        partialFile: java.io.File
    ): String? {
        var existingBytes = if (partialFile.exists()) partialFile.length() else 0L
        if (info.sizeBytes > 0L && existingBytes == info.sizeBytes) {
            return null // Déjà téléchargé intégralement en .part, prêt pour vérification SHA-256
        }
        if (info.sizeBytes > 0L && existingBytes > info.sizeBytes) {
            partialFile.delete()
            existingBytes = 0L
        }

        val connection = openHttpsConnectionWithRedirects(
            initialUrl = info.downloadUrl,
            rangeStart = if (existingBytes > 0L) existingBytes else null
        ) ?: return "Connexion HTTPS impossible vers Hugging Face."

        try {
            val responseCode = connection.responseCode
            val appendMode: Boolean
            var downloadedBytes: Long

            when (responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    appendMode = true
                    downloadedBytes = existingBytes
                }
                HttpURLConnection.HTTP_OK -> {
                    appendMode = false
                    downloadedBytes = 0L
                }
                416 -> {
                    // Range non satisfiable : recommencer proprement
                    partialFile.delete()
                    return "Le fichier partiel ne correspond plus au serveur. Relancez le téléchargement."
                }
                else -> {
                    return "Réponse Hugging Face inattendue (HTTP $responseCode)."
                }
            }

            val contentLength = connection.contentLengthLong
            val totalBytes = when {
                info.sizeBytes > 0L -> info.sizeBytes
                appendMode && contentLength > 0L -> existingBytes + contentLength
                contentLength > 0L -> contentLength
                else -> spec.estimatedSizeBytes
            }

            val buffer = ByteArray(BUFFER_SIZE)
            var lastReportTime = 0L

            BufferedInputStream(connection.inputStream, BUFFER_SIZE).use { input ->
                FileOutputStream(partialFile, appendMode).use { output ->
                    while (true) {
                        if (isStopped) return null
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read

                        val now = System.currentTimeMillis()
                        if (now - lastReportTime >= PROGRESS_INTERVAL_MS || downloadedBytes >= totalBytes) {
                            lastReportTime = now
                            val pct = if (totalBytes > 0L) {
                                ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            } else 0
                            val statusText = String.format(
                                Locale.FRANCE,
                                "%.0f Mo / %.0f Mo (%d%%)",
                                downloadedBytes / (1024.0 * 1024.0),
                                totalBytes / (1024.0 * 1024.0),
                                pct
                            )
                            setProgressAsync(
                                workDataOf(
                                    KEY_MODEL_ID to modelId.storageKey,
                                    KEY_BYTES_DOWNLOADED to downloadedBytes,
                                    KEY_TOTAL_BYTES to totalBytes,
                                    KEY_STATUS_TEXT to statusText
                                )
                            )
                            setForegroundAsyncSafely(
                                createForegroundInfo(modelId, spec.displayName, pct, statusText)
                            )
                        }
                    }
                    output.flush()
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Suit les redirections HTTPS (Hugging Face -> CDN/Xet/S3) tout en conservant l'en-tête `Range`.
     */
    private fun openHttpsConnectionWithRedirects(
        initialUrl: String,
        rangeStart: Long?
    ): HttpURLConnection? {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS) {
            val url = URL(currentUrl)
            if (!url.protocol.equals("https", ignoreCase = true)) {
                throw SecurityException("URL non-HTTPS refusée : $currentUrl")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 45_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "*/*")
                if (rangeStart != null && rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) return null
                currentUrl = URL(url, location).toString()
            } else {
                return conn
            }
        }
        return null
    }
}
