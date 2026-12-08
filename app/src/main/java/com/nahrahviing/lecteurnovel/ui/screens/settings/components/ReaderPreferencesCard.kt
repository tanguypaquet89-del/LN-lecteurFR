package com.nahrahviing.lecteurnovel.ui.screens.settings.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderFontMode
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderThemeMode

@Composable
fun ReaderPreferencesCard(
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    isPagedMode: Boolean,
    onPagedModeChange: (Boolean) -> Unit,
    fontMode: String,
    onFontModeChange: (String) -> Unit,
    fontSize: Float,
    onFontSizeChange: (Float) -> Unit,
    lineHeight: Float,
    onLineHeightChange: (Float) -> Unit,
    keepScreenOn: Boolean,
    onKeepScreenOnChange: (Boolean) -> Unit,
    autoScrollSpeed: Int,
    onAutoScrollSpeedChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.MenuBook,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    "Affichage & Confort de lecture par défaut",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                "Définissez l'apparence et le comportement par défaut de la liseuse lors de l'ouverture d'un nouveau chapitre ou roman.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            // 1. Mode de lecture (Défilement continu vs Tourner la page)
            Text(
                "Mode de lecture par défaut",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !isPagedMode,
                    onClick = { onPagedModeChange(false) },
                    leadingIcon = { Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Défilement continu") }
                )
                FilterChip(
                    selected = isPagedMode,
                    onClick = { onPagedModeChange(true) },
                    leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Tourner la page") }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 2. Thème de lecture par défaut
            Text(
                "Thème de couleur",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderThemeMode.values().forEach { mode ->
                    val isSelected = themeMode == mode.name
                    FilterChip(
                        selected = isSelected,
                        onClick = { onThemeModeChange(mode.name) },
                        label = {
                            val label = when (mode) {
                                ReaderThemeMode.SYSTEM -> "Système"
                                ReaderThemeMode.LIGHT -> "Clair"
                                ReaderThemeMode.SEPIA -> "Sépia"
                                ReaderThemeMode.DARK -> "Sombre"
                                ReaderThemeMode.OLED -> "OLED"
                                ReaderThemeMode.MINT -> "Menthe"
                                ReaderThemeMode.MIDNIGHT -> "Minuit"
                            }
                            Text(label)
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 3. Police de caractères
            Text(
                "Typographie",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    ReaderFontMode.SYSTEM to "Système",
                    ReaderFontMode.LORA to "Lora",
                    ReaderFontMode.MERRIWEATHER to "Merriweather",
                    ReaderFontMode.ROBOTO_SERIF to "Roboto Serif",
                    ReaderFontMode.CINZEL to "Cinzel",
                    ReaderFontMode.SERIF to "Serif",
                    ReaderFontMode.SANS_SERIF to "Sans-Serif",
                    ReaderFontMode.MONOSPACE to "Monospace"
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = fontMode == mode.name,
                        onClick = { onFontModeChange(mode.name) },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 4. Taille de police
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Taille de texte :", style = MaterialTheme.typography.bodyMedium)
                Text("${fontSize.toInt()} sp", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = fontSize,
                onValueChange = onFontSizeChange,
                valueRange = 12f..30f,
                steps = 17,
                modifier = Modifier.fillMaxWidth()
            )

            // 5. Interligne
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Interligne :", style = MaterialTheme.typography.bodyMedium)
                Text(String.format("%.1f", lineHeight), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = lineHeight,
                onValueChange = onLineHeightChange,
                valueRange = 1.2f..2.5f,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

            // 6. Maintien de l'écran allumé
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Garder l'écran allumé", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text("Empêche la mise en veille automatique pendant la lecture", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(checked = keepScreenOn, onCheckedChange = onKeepScreenOnChange)
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 7. Vitesse de défilement automatique
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Vitesse de défilement auto :", style = MaterialTheme.typography.bodyMedium)
                Text("Niveau $autoScrollSpeed / 10", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = autoScrollSpeed.toFloat(),
                onValueChange = { onAutoScrollSpeedChange(it.toInt()) },
                valueRange = 1f..10f,
                steps = 8,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
