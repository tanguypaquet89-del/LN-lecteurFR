package com.nahrahviing.lecteurnovel.ui.screens.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibrarySortType

@Composable
internal fun AddCategoryDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var newCatName by remember { mutableStateOf("") }
    val quickTags = listOf("Isekai", "Fantasy", "Action", "Romance", "En pause", "Chef-d'œuvre")

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Nouvelle catégorie / Tag") },
        text = {
            Column {
                Text("Créez une catégorie pour classer vos romans :", style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = newCatName,
                    onValueChange = { newCatName = it },
                    label = { Text("Nom de la catégorie") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text("Suggestions rapides :", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickTags.forEach { tag ->
                        SuggestionChip(onClick = { newCatName = tag }, label = { Text(tag, fontSize = 11.sp) })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { if (newCatName.isNotBlank()) onCreate(newCatName) },
                enabled = newCatName.isNotBlank()
            ) { Text("Créer") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
internal fun EditNovelCategoryDialog(
    novel: SavedNovelEntity,
    allCategories: List<String>,
    onDismiss: () -> Unit,
    onSave: (String, Boolean) -> Unit
) {
    var selectedCat by remember { mutableStateOf(novel.category) }
    var isCustomInput by remember { mutableStateOf(false) }
    var customInputText by remember { mutableStateOf("") }
    val options = remember(allCategories) { (allCategories.filter { it != "Tous" } + listOf("Général")).distinct() }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Classer « ${novel.title} »") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Sélectionnez la catégorie ou le tag pour ce roman :", style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(12.dp))
                options.forEach { opt ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedCat = opt; isCustomInput = false }
                            .padding(vertical = 4.dp)
                    ) {
                        RadioButton(selected = !isCustomInput && selectedCat == opt, onClick = { selectedCat = opt; isCustomInput = false })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(opt, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { isCustomInput = true }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(selected = isCustomInput, onClick = { isCustomInput = true })
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Autre catégorie...", style = MaterialTheme.typography.bodyMedium)
                }
                if (isCustomInput) {
                    OutlinedTextField(
                        value = customInputText,
                        onValueChange = { customInputText = it },
                        label = { Text("Nouvelle catégorie") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val finalCat = if (isCustomInput) customInputText.trim() else selectedCat
                if (finalCat.isNotBlank()) onSave(finalCat, isCustomInput) else onDismiss()
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibrarySortBottomSheet(
    sortType: LibrarySortType,
    sortAscending: Boolean,
    onToggleDirection: () -> Unit,
    onSelectSort: (LibrarySortType) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 36.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Trier la bibliothèque", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = onToggleDirection) {
                    Icon(
                        if (sortAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (sortAscending) "Croissant" else "Décroissant")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            LibrarySortType.entries.forEach { sort ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectSort(sort) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = sortType == sort, onClick = { onSelectSort(sort) })
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(sort.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
internal fun DeleteFilesConfirmDialog(
    novel: SavedNovelEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Supprimer les fichiers locaux ?") },
        text = {
            Text(
                "Cette action supprime les fichiers EPUB, PDF, ODT, TXT et chapitres stockés pour « ${novel.title} » afin de libérer l'espace disque. Le roman restera présent dans votre bibliothèque en lecture en ligne."
            )
        },
        confirmButton = { Button(onClick = onConfirm) { Text("Supprimer les fichiers") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
internal fun DeleteNovelConfirmDialog(
    novel: SavedNovelEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Supprimer de la bibliothèque ?") },
        text = {
            Text("Voulez-vous retirer définitivement « ${novel.title} » de votre bibliothèque et supprimer tous ses fichiers téléchargés ?")
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text("Tout supprimer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}
