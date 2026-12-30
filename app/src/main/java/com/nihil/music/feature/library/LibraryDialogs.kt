package com.nihil.music.feature.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.ui.TrackCoverArt

@Composable
internal fun PickTracksForPlaylistDialog(
    playlistName: String,
    candidates: List<TrackEntity>,
    onDismiss: () -> Unit,
    onConfirm: (List<Long>) -> Unit,
) {
    val selectedIds = remember(candidates) { mutableStateMapOf<Long, Boolean>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Добавить в «$playlistName»", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (candidates.isEmpty()) {
                Text("Все треки из медиатеки уже добавлены в этот плейлист.", color = MistLavender)
            } else {
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    items(candidates, key = { it.id }) { t ->
                        val checked = selectedIds[t.id] == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedIds[t.id] = !checked }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { selectedIds[t.id] = it },
                                colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t.title, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    t.artist.ifBlank { "Неизвестный исполнитель" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistLavender,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (candidates.isNotEmpty()) {
                Button(
                    onClick = { onConfirm(selectedIds.filterValues { it }.keys.toList()) },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) { Text("Добавить") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Новый плейлист", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название") },
                singleLine = true,
            )
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name) },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun AddToPlaylistDialog(
    playlists: List<PlaylistEntity>,
    onDismiss: () -> Unit,
    onSelect: (PlaylistEntity) -> Unit,
    onCreateNew: (String) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Добавить в плейлист", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playlists.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ArcaneSurface)
                                    .clickable { onSelect(pl) }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, null, tint = ArcaneAmethystGlow, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(pl.name, color = StarlightWhite)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Или создай новый") },
                    singleLine = true,
                    trailingIcon = {
                        if (newName.isNotBlank()) {
                            IconButton(onClick = {
                                onCreateNew(newName)
                                newName = ""
                            }) {
                                Icon(Icons.Rounded.Add, null, tint = CelestialGold)
                            }
                        }
                    },
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
internal fun ImportFoldersDialog(
    folders: List<LibraryRepository.AudioFolderInfo>,
    onDismiss: () -> Unit,
    onImport: (List<LibraryRepository.AudioFolderInfo>) -> Unit,
) {
    val selectedPaths = remember(folders) { mutableStateMapOf<String, Boolean>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Импорт папок как плейлисты", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (folders.isEmpty()) {
                Text("Папки с аудиофайлами пока не найдены.", color = MistLavender)
            } else {
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    items(folders, key = { it.path }) { folder ->
                        val checked = selectedPaths[folder.path] == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedPaths[folder.path] = !checked }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { selectedPaths[folder.path] = it },
                                colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                            )
                            TrackCoverArt(
                                coverUri = folder.coverUri,
                                contentDescription = null,
                                modifier = Modifier.size(38.dp),
                                shape = RoundedCornerShape(8.dp),
                                iconSize = 18.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(folder.name, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    formatTracksCount(folder.trackIds.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistLavender,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (folders.isNotEmpty()) {
                Button(
                    onClick = { onImport(folders.filter { selectedPaths[it.path] == true }) },
                    enabled = selectedPaths.values.any { it },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) { Text("Импортировать") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun EditTrackDialog(
    track: TrackEntity,
    onDismiss: () -> Unit,
    onPickCover: (Uri) -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist) }
    var album by remember { mutableStateOf(track.album) }
    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri != null) onPickCover(uri)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Теги и обложка", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackCoverArt(
                        coverUri = track.coverUri,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(12.dp),
                        iconSize = 24.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = {
                            coverPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneSurface),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Image, null, tint = AstralCyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Своя обложка", color = AstralCyan)
                    }
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Исполнитель") }, singleLine = true)
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Альбом") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, artist, album) },
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
