package com.nahrahviing.lecteurnovel.ui.screens.profile

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.util.ReadingStatsCalculator
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibraryViewModel
import com.nahrahviing.lecteurnovel.ui.viewmodel.SettingsViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    libraryViewModel: LibraryViewModel,
    settingsViewModel: SettingsViewModel? = null,
    onNavigateToSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val savedNovels by libraryViewModel.savedNovels.collectAsStateWithLifecycle()
    val readingStats by libraryViewModel.allReadingStats.collectAsStateWithLifecycle()
    val dailyReading by libraryViewModel.allDailyReading.collectAsStateWithLifecycle()

    val totalNovels = savedNovels.size
    val totalReadingMinutes = readingStats.sumOf { it.totalReadingTimeMinutes }
    val totalChaptersFromStats = readingStats.sumOf { it.chaptersCompleted }
    val totalChaptersFromProgress = savedNovels.sumOf { it.lastReadChapterIndex }
    val totalChaptersRead = maxOf(totalChaptersFromStats, totalChaptersFromProgress)

    val last7Days = remember(dailyReading) { ReadingStatsCalculator.buildLast7DaysActivity(dailyReading) }
    val currentStreakDays = remember(dailyReading) { ReadingStatsCalculator.calculateCurrentStreakDays(dailyReading) }
    val hasAnyWeeklyActivity = remember(last7Days) { last7Days.any { it.minutesRead > 0L || it.chaptersRead > 0 } }

    val hours = totalReadingMinutes / 60
    val minutes = totalReadingMinutes % 60
    val timeFormatted = when {
        hours > 0 && minutes > 0 -> "${hours}h ${minutes}min"
        hours > 0 -> "${hours}h"
        minutes > 0 -> "$minutes min"
        else -> "0 min"
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null && settingsViewModel != null) {
            settingsViewModel.saveBackupToUri(uri) { _, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    var pendingDriveAction by remember { mutableStateOf<String?>(null) }
    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (data == null && result.resultCode != Activity.RESULT_OK) {
            Toast.makeText(context, "Connexion Google Drive annulée", Toast.LENGTH_SHORT).show()
            pendingDriveAction = null
            return@rememberLauncherForActivityResult
        }
        val task = GoogleSignIn.getSignedInAccountFromIntent(data)
        try {
            val account = task.getResult(ApiException::class.java)
            if (account != null && settingsViewModel != null) {
                when (pendingDriveAction) {
                    "backup" -> {
                        settingsViewModel.startDriveBackup(account)
                        Toast.makeText(context, "Sauvegarde Cloud lancée...", Toast.LENGTH_SHORT).show()
                    }
                    "restore" -> {
                        settingsViewModel.startDriveRestore(account)
                        Toast.makeText(context, "Restauration Cloud lancée...", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Erreur Google : ${e.message}", Toast.LENGTH_SHORT).show()
        }
        pendingDriveAction = null
    }

    Scaffold { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = "Avatar",
                            modifier = Modifier.size(42.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.profile_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Suivi réel de lecture et sauvegarde permanente",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatMetricCard("Temps de lecture", timeFormatted, Icons.Default.AccessTime, Modifier.weight(1f))
                    StatMetricCard("Chapitres lus", "$totalChaptersRead", Icons.AutoMirrored.Filled.MenuBook, Modifier.weight(1f))
                }
            }

            item {
                val totalWordsEstimated = totalChaptersRead * 2200L
                val wpmLabel = if (totalReadingMinutes > 0 && totalChaptersRead > 0) {
                    "${(totalWordsEstimated / totalReadingMinutes).coerceIn(100L, 600L)} mots/min"
                } else {
                    "—"
                }
                val wordsFormatted = when {
                    totalWordsEstimated >= 1_000_000 -> String.format(Locale.FRENCH, "%.1f M mots", totalWordsEstimated / 1_000_000f)
                    totalWordsEstimated >= 1000 -> String.format(Locale.FRENCH, "%d k mots", totalWordsEstimated / 1000)
                    else -> "$totalWordsEstimated mots"
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatMetricCard("Vitesse estimée", wpmLabel, Icons.Default.Speed, Modifier.weight(1f))
                    StatMetricCard("Mots estimés", wordsFormatted, Icons.Default.FormatQuote, Modifier.weight(1f))
                }
            }

            // Activité réelle des 7 derniers jours & Série consécutive
            item {
                Card(
                    modifier = Modifier.fillMaxWidth().testTag("profile_weekly_activity_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Whatshot, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${stringResource(R.string.profile_streak_days)} : $currentStreakDays jour${if (currentStreakDays > 1) "s" else ""}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = stringResource(R.string.profile_reading_activity),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            last7Days.forEachIndexed { idx, day ->
                                val barHeightDp = if (day.normalizedRatio > 0f) {
                                    (56f * day.normalizedRatio).coerceAtLeast(8f).dp
                                } else {
                                    4.dp
                                }
                                val isToday = idx == last7Days.lastIndex
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (day.minutesRead > 0L) {
                                        Text(
                                            text = "${day.minutesRead}m",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .width(18.dp)
                                            .height(barHeightDp)
                                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                            .background(
                                                when {
                                                    day.normalizedRatio <= 0f -> MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                                    isToday -> MaterialTheme.colorScheme.primary
                                                    else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                                }
                                            )
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = day.dayLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (!hasAnyWeeklyActivity) {
                            Text(
                                text = "Aucune session enregistrée cette semaine. Lisez un chapitre pour voir votre activité apparaître ici.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Jalons & Succès
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.MilitaryTech, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Jalons & Succès de Lecture", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        val milestones = listOf(
                            Triple("Premier Chapitre", "Avoir terminé 1 chapitre", totalChaptersRead >= 1),
                            Triple("Grand Dévoreur", "Avoir lu plus de 25 chapitres", totalChaptersRead >= 25),
                            Triple("Marathonien", "Plus de 5 heures de lecture", totalReadingMinutes >= 300),
                            Triple("Bibliophile", "Plus de 3 romans dans la bibliothèque", totalNovels >= 3)
                        )
                        milestones.forEach { (title, desc, isUnlocked) ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isUnlocked) Icons.Default.CheckCircle else Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (isUnlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isUnlocked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                                if (isUnlocked) {
                                    Badge(containerColor = MaterialTheme.colorScheme.primaryContainer) {
                                        Text("Débloqué", color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatMetricCard("Romans suivis", "$totalNovels", Icons.AutoMirrored.Filled.LibraryBooks, Modifier.weight(1f))
                    StatMetricCard("Statistiques actives", "${readingStats.size}", Icons.Default.Analytics, Modifier.weight(1f))
                }
            }

            // Actions Export & Cloud Backup
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CloudSync, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Sauvegarde & Export des Statistiques", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = "Vos statistiques de lecture et votre historique quotidien sont inclus dans les sauvegardes JSON et Google Drive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                modifier = Modifier.weight(1f).testTag("profile_drive_backup_button"),
                                onClick = {
                                    if (settingsViewModel != null) {
                                        val currentAcc = GoogleSignIn.getLastSignedInAccount(context)
                                        if (currentAcc != null) {
                                            settingsViewModel.startDriveBackup(currentAcc)
                                            Toast.makeText(context, "Sauvegarde Google Drive lancée...", Toast.LENGTH_SHORT).show()
                                        } else {
                                            pendingDriveAction = "backup"
                                            val client = settingsViewModel.googleDriveSyncManager.getGoogleSignInClient(context)
                                            googleSignInLauncher.launch(client.signInIntent)
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Drive Cloud", fontSize = 13.sp)
                            }
                            OutlinedButton(
                                modifier = Modifier.weight(1f).testTag("profile_export_json_button"),
                                onClick = {
                                    if (settingsViewModel != null) {
                                        createBackupLauncher.launch(settingsViewModel.generateDefaultBackupFileName())
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Exporter JSON", fontSize = 13.sp)
                            }
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth().testTag("profile_share_backup_button"),
                            onClick = {
                                settingsViewModel?.createBackupShareIntent(
                                    onReady = { intent -> context.startActivity(intent) },
                                    onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                                )
                            }
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Partager la sauvegarde complète")
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Détail par roman", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${savedNovels.size} au total", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (savedNovels.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = "Aucun roman dans votre bibliothèque pour le moment.\nOuvrez un roman dans le lecteur pour enregistrer du temps de lecture.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                val statsMap = readingStats.associateBy { it.novelUrl }
                val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                items(savedNovels, key = { it.originalUrl }) { novel ->
                    val stat = statsMap[novel.originalUrl]
                    val novelTimeMin = stat?.totalReadingTimeMinutes ?: 0L
                    val novelTimeStr = when {
                        novelTimeMin >= 60 -> "${novelTimeMin / 60}h ${novelTimeMin % 60}m"
                        novelTimeMin > 0 -> "$novelTimeMin min"
                        else -> "0 min"
                    }
                    val completed = maxOf(stat?.chaptersCompleted ?: 0, novel.lastReadChapterIndex)
                    val lastDate = stat?.lastSessionDate ?: novel.lastReadAt

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = novel.title,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.AccessTime, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Temps : $novelTimeStr", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Chapitres : $completed / ${novel.totalChapters}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (lastDate > 0L) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Dernière lecture : ${sdf.format(Date(lastDate))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatMetricCard(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(text = title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(text = value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}
