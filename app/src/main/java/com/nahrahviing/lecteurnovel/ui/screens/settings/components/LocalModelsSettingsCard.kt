package com.nahrahviing.lecteurnovel.ui.screens.settings.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.translation.AiMemoryPolicy
import com.nahrahviing.lecteurnovel.data.translation.DeviceAiCapabilities
import com.nahrahviing.lecteurnovel.data.translation.LocalModelFormat
import com.nahrahviing.lecteurnovel.data.translation.LocalModelId
import com.nahrahviing.lecteurnovel.data.translation.LocalModelUiState
import com.nahrahviing.lecteurnovel.data.translation.ModelInstallStatus
import com.nahrahviing.lecteurnovel.data.translation.QualityModelProfile
import java.util.Locale

@Composable
fun LocalModelsSettingsCard(
    models: List<LocalModelUiState>,
    capabilities: DeviceAiCapabilities,
    wifiOnlyDownload: Boolean,
    memoryPolicy: AiMemoryPolicy,
    qualityProfile: QualityModelProfile,
    onToggleWifiOnly: (Boolean) -> Unit,
    onMemoryPolicyChange: (AiMemoryPolicy) -> Unit,
    onQualityProfileChange: (QualityModelProfile) -> Unit,
    onDownloadModel: (LocalModelId) -> Unit,
    onPauseDownload: (LocalModelId) -> Unit,
    onDeleteModel: (LocalModelId) -> Unit,
    modifier: Modifier = Modifier
) {
    var modelPendingDelete by remember { mutableStateOf<LocalModelUiState?>(null) }
    val coreModels = remember(models) { models.filter { it.spec.isRequiredForTranslation } }
    val qualityModels = remember(models) { models.filter { !it.spec.isRequiredForTranslation } }

    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Translate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_local_ai_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Traduction (ZH / JA / KO / EN → FR) & Lissage FR 100 % hors-ligne • arm64-v8a",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = "Ces modèles officiels Hugging Face sont 100 % facultatifs : LFM2.5 seul suffit pour lisser un roman déjà traduit en français ; les deux modèles ensemble permettent la traduction complète + lissage.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Diagnostic matériel (RAM + espace disque libre + architecture)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (capabilities.isArm64Device) Icons.Default.Memory else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (capabilities.isArm64Device) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = String.format(
                                Locale.FRANCE,
                                "RAM : %.1f Go (%.1f Go libres) • Stockage libre : %.1f Go",
                                capabilities.totalRamGb,
                                capabilities.availableRamGb,
                                capabilities.freeStorageGb
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (capabilities.isArm64Device) {
                                if (capabilities.recommendedStrictUnload) {
                                    "Déchargement automatique entre modèles activé pour préserver la RAM."
                                } else {
                                    "Appareil arm64-v8a compatible."
                                }
                            } else {
                                "Architecture arm64-v8a non détectée sur cet appareil."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Liste des deux modèles principaux (GGUF)
            coreModels.forEach { modelState ->
                LocalModelItemCard(
                    state = modelState,
                    onDownload = { onDownloadModel(modelState.spec.id) },
                    onPause = { onPauseDownload(modelState.spec.id) },
                    onRequestDelete = { modelPendingDelete = modelState }
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Section Contrôle qualité sémantique (Passe 4 • ONNX optionnel)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Contrôle qualité (Passe 4 • Optionnel)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Évalue la fidélité sémantique source ↔ français et relance LFM2.5 uniquement sur les passages faibles.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    QualityModelProfile.entries.forEachIndexed { idx, profile ->
                        SegmentedButton(
                            selected = qualityProfile == profile,
                            onClick = { onQualityProfileChange(profile) },
                            shape = SegmentedButtonDefaults.itemShape(idx, QualityModelProfile.entries.size),
                            modifier = Modifier.testTag("settings_ai_quality_${profile.storageKey}")
                        ) {
                            Text(
                                text = profile.shortLabel,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                    }
                }

                Text(
                    text = qualityProfile.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                qualityModels.forEach { modelState ->
                    LocalModelItemCard(
                        state = modelState,
                        onDownload = { onDownloadModel(modelState.spec.id) },
                        onPause = { onPauseDownload(modelState.spec.id) },
                        onRequestDelete = { modelPendingDelete = modelState }
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Option Wi-Fi uniquement
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Télécharger uniquement en Wi-Fi",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Recommandé (~2,8 Go au total pour les deux modèles)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = wifiOnlyDownload,
                    onCheckedChange = onToggleWifiOnly,
                    modifier = Modifier.testTag("settings_ai_wifi_only_switch")
                )
            }

            // Politique de déchargement RAM
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Gestion mémoire des modèles",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    AiMemoryPolicy.entries.forEachIndexed { idx, policy ->
                        SegmentedButton(
                            selected = memoryPolicy == policy,
                            onClick = { onMemoryPolicyChange(policy) },
                            shape = SegmentedButtonDefaults.itemShape(idx, AiMemoryPolicy.entries.size),
                            modifier = Modifier.testTag("settings_ai_memory_${policy.storageKey}")
                        ) {
                            Text(
                                text = if (policy == AiMemoryPolicy.AUTO) "Auto" else "Déchargement strict",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    }
                }
                Text(
                    text = memoryPolicy.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    modelPendingDelete?.let { target ->
        val formatName = if (target.spec.format == LocalModelFormat.ONNX) "ONNX" else "GGUF"
        AlertDialog(
            onDismissRequest = { modelPendingDelete = null },
            icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Supprimer ${target.spec.displayName} ?") },
            text = {
                Text(
                    "Le fichier $formatName local sera supprimé pour libérer de l'espace. Vos romans déjà traduits restent intacts hors-ligne."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteModel(target.spec.id)
                        modelPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { modelPendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun LocalModelItemCard(
    state: LocalModelUiState,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val sizeLabel = if (state.totalBytes >= 1_000_000_000L) {
        String.format(Locale.FRANCE, "%.2f Go", state.totalBytes / (1024.0 * 1024.0 * 1024.0))
    } else {
        String.format(Locale.FRANCE, "%.0f Mo", state.totalBytes / (1024.0 * 1024.0))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_model_card_${state.spec.id.storageKey}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = state.spec.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${state.spec.shortRole} • $sizeLabel (${state.spec.preferredQuantization})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Hugging Face : ${state.spec.huggingFaceRepoId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                StatusPill(status = state.status)
            }

            Text(
                text = state.spec.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.status == ModelInstallStatus.DOWNLOADING ||
                state.status == ModelInstallStatus.QUEUED ||
                state.status == ModelInstallStatus.PAUSED_PARTIAL
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.status == ModelInstallStatus.QUEUED && state.downloadedBytes == 0L) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { state.progressRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                    Text(
                        text = state.statusDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.status == ModelInstallStatus.ERROR && !state.errorMessage.isNullOrBlank()) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (state.status) {
                    ModelInstallStatus.NOT_INSTALLED, ModelInstallStatus.ERROR -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            modifier = Modifier.testTag("download_model_${state.spec.id.storageKey}")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.status == ModelInstallStatus.ERROR) "Réessayer" else "Télécharger")
                        }
                    }
                    ModelInstallStatus.PAUSED_PARTIAL -> {
                        TextButton(onClick = onRequestDelete) {
                            Text("Annuler", color = MaterialTheme.colorScheme.error)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = onDownload,
                            modifier = Modifier.testTag("resume_model_${state.spec.id.storageKey}")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reprendre")
                        }
                    }
                    ModelInstallStatus.QUEUED, ModelInstallStatus.DOWNLOADING -> {
                        OutlinedButton(
                            onClick = onPause,
                            modifier = Modifier.testTag("pause_model_${state.spec.id.storageKey}")
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Mettre en pause")
                        }
                    }
                    ModelInstallStatus.INSTALLED -> {
                        OutlinedButton(
                            onClick = onRequestDelete,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("delete_model_${state.spec.id.storageKey}")
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Supprimer")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: ModelInstallStatus) {
    val (bg, fg, label) = when (status) {
        ModelInstallStatus.INSTALLED -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            "Installé"
        )
        ModelInstallStatus.DOWNLOADING -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            "En cours"
        )
        ModelInstallStatus.QUEUED -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            "En attente"
        )
        ModelInstallStatus.PAUSED_PARTIAL -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            "En pause"
        )
        ModelInstallStatus.ERROR -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            "Erreur"
        )
        ModelInstallStatus.NOT_INSTALLED -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Non installé"
        )
    }

    Surface(shape = RoundedCornerShape(16.dp), color = bg) {
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
