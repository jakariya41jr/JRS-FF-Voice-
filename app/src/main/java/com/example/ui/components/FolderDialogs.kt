package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundFolderEntity
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.MutedAccentPalette
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.folderAccentColor

@Composable
fun FolderEditorDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    initialColorIndex: Int,
    showColorPicker: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, colorIndex: Int) -> Unit
) {
    var folderName by remember(initialName) { mutableStateOf(initialName) }
    var selectedColorIdx by remember(initialColorIndex) { mutableIntStateOf(initialColorIndex) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MutedSurface,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { if (it.length <= 28) folderName = it },
                    singleLine = true,
                    label = { Text("Folder Name") },
                    placeholder = { Text("e.g. Rush, Funny, Squad", color = MutedText) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("folder_name_input")
                )

                if (showColorPicker) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Accent Color",
                            style = MaterialTheme.typography.labelMedium,
                            color = MutedText
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MutedAccentPalette.forEachIndexed { idx, color ->
                                val isSelected = idx == selectedColorIdx
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(color.copy(alpha = if (isSelected) 0.95f else 0.50f))
                                        .clickable { selectedColorIdx = idx }
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Selected",
                                            tint = Color(0xFF0A1014),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = folderName.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed, selectedColorIdx)
                    }
                },
                enabled = folderName.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanVoice,
                    contentColor = Color(0xFF061318)
                ),
                modifier = Modifier.testTag("folder_dialog_confirm")
            ) {
                Text(confirmLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun DeleteFolderDialog(
    folder: SoundFolderEntity,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MutedSurface,
        title = { Text("Delete Folder?") },
        text = {
            Text(
                text = "\"${folder.name}\" ফোল্ডারটি মুছে ফেলা হবে। এর ভেতরের সব অডিও ক্লিপ \"All Sounds\"-এ নিরাপদ থাকবে।",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmDelete,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SoftRedStop,
                    contentColor = Color.White
                ),
                modifier = Modifier.testTag("confirm_delete_folder_button")
            ) {
                Text("Delete", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun AssignFoldersDialog(
    card: SoundCardEntity,
    folders: List<SoundFolderEntity>,
    assignedFolderIds: Set<Long>,
    onToggleFolder: (folderId: Long, included: Boolean) -> Unit,
    onCreateNewFolderClick: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MutedSurface,
        title = {
            Text(
                text = "Add to Folder",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = CyanVoice,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "ক্লিপটি এক বা একাধিক ফোল্ডারে যোগ করুন (All Sounds-এও থাকবে)।",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedText
                )

                if (folders.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MutedCard,
                        border = BorderStroke(1.dp, MutedBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "এখনও কোনো কাস্টম ফোল্ডার তৈরি হয়নি। নিচের বাটনে ট্যাপ করে নতুন ফোল্ডার তৈরি করুন।",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        folders.forEach { folder ->
                            val isChecked = folder.id in assignedFolderIds
                            val accent = folderAccentColor(folder.colorIndex)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isChecked) accent.copy(alpha = 0.14f) else MutedCard,
                                border = BorderStroke(1.dp, if (isChecked) accent.copy(alpha = 0.7f) else MutedBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onToggleFolder(folder.id, !isChecked) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked -> onToggleFolder(folder.id, checked) },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = accent,
                                            checkmarkColor = Color(0xFF0A1014),
                                            uncheckedColor = MutedText
                                        )
                                    )
                                    Icon(
                                        imageVector = Icons.Filled.Folder,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = folder.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isChecked) FontWeight.SemiBold else FontWeight.Normal,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onCreateNewFolderClick,
                    border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("create_folder_from_assign_dialog")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "New Folder",
                        tint = CyanVoice,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Folder", color = CyanVoice, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanVoice,
                    contentColor = Color(0xFF061318)
                )
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    )
}
