package dev.jssoriao.worshiphub.app.screens

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.OfflinePrefs
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.SongStorage
import dev.jssoriao.worshiphub.kit.StemFiles

/** One song on the device: its stems and saved files, how big, when they came. */
private class StoredSong(val id: String, val title: String, val stems: SongStorage?, val files: List<SavedStore.SavedFile>) {
    val bytes: Long get() = (stems?.bytes ?: 0) + files.sumOf { it.bytes }
    val updated: Long? get() = (listOfNotNull(stems?.downloaded) + files.map { it.savedAt }).maxOrNull()
}

/** What is on the device: each song's stems and files, how big, when they came; and the download choices. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(model: AppModel, back: () -> Unit) {
    val offline = model.player.offline
    var quality by remember { mutableStateOf(offline.quality) }
    var onMobileData by remember { mutableStateOf(offline.stemsOnMobileData) }
    var choosing by remember { mutableStateOf(false) }
    var confirmingRemoveAll by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<StoredSong>>(emptyList()) }
    // what is on the phone: a stem two songs share counts once
    var used by remember { mutableLongStateOf(0L) }
    LaunchedEffect(revision) {
        val stems = model.player.files.report().associateBy { it.songId }
        val files = model.saved.songFiles()
        val titles = model.knownTitles()
        used = model.player.files.total() + files.values.sumOf { list -> list.sumOf { it.bytes } }
        rows = (stems.keys + files.keys).map { id ->
            StoredSong(id, titles[id] ?: "Removed song", stems[id], files[id].orEmpty())
        }.sortedByDescending { it.updated ?: 0 }
    }
    fun remove(id: String) {
        // the open song plays from its files: close it first
        if (model.player.song?.id == id) model.player.dismiss()
        model.player.files.remove(id)
        model.saved.removeSong(id)
        revision++
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Storage") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item {
                Box {
                    ListItem(
                        onClick = { choosing = true },
                        supportingContent = { Text("Auto: Data Saver on mobile data, Standard on Wi-Fi.") },
                        trailingContent = { Text(quality.label, style = MaterialTheme.typography.bodyLarge, color = WorshipHubTheme.colors.highlight) },
                    ) { Text("Quality") }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        for (q in OfflinePrefs.Quality.entries) {
                            DropdownMenuItem(text = { Text(q.label) }, onClick = {
                                quality = q
                                offline.quality = q
                                choosing = false
                            })
                        }
                    }
                }
            }
            item {
                ListItem(
                    onClick = {
                        onMobileData = !onMobileData
                        offline.stemsOnMobileData = onMobileData
                    },
                    trailingContent = { Switch(checked = onMobileData, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = fillColor(), checkedBorderColor = fillColor(), checkedThumbColor = MaterialTheme.colorScheme.background)) },
                ) { Text("Stems on Mobile Data") }
            }
            item { HorizontalDivider() }
            item {
                ListItem(trailingContent = { Text("${sizeText(used)} of ${sizeText(StemFiles.LIMIT)}", style = MaterialTheme.typography.bodyLarge) }) { Text("Used") }
            }
            item { HorizontalDivider() }
            if (rows.isEmpty()) {
                item { ListItem { Text("Nothing saved", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            }
            items(rows, key = { it.id }) { row ->
                ListItem(
                    supportingContent = { Text(detail(row), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(sizeText(row.bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton(onClick = { remove(row.id) }) { Icon(Icons.Outlined.Delete, contentDescription = "Remove ${row.title}") }
                        }
                    },
                ) { Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (rows.isNotEmpty()) {
                item {
                    TextButton(onClick = { confirmingRemoveAll = true }, modifier = Modifier.padding(8.dp)) {
                        Text("Remove All", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (confirmingRemoveAll) {
        AlertDialog(
            onDismissRequest = { confirmingRemoveAll = false },
            title = { Text("Remove everything saved on this device?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingRemoveAll = false
                    model.player.dismiss()
                    model.player.files.removeAll()
                    rows.forEach { model.saved.removeSong(it.id) }
                    revision++
                }) { Text("Remove All", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmingRemoveAll = false }) { Text("Cancel") } },
        )
    }
}

/** "Stems (Standard) · chart · lyrics · downloaded 2 hours ago · played yesterday" */
private fun detail(row: StoredSong): String {
    val parts = mutableListOf<String>()
    row.stems?.let { s ->
        val tiers = s.tiers.map { t -> OfflinePrefs.Quality.entries.firstOrNull { it.id == t }?.label ?: t }
        parts.add("Stems" + if (tiers.isEmpty()) "" else " (${tiers.joinToString()})")
    }
    for (f in row.files) {
        when (f.path) {
            "chart.pro" -> parts.add("chart")
            "analysis.json" -> parts.add("lyrics")
        }
    }
    row.updated?.let { parts.add("downloaded ${ago(it)}") }
    row.stems?.lastUsed?.let { parts.add("played ${ago(it)}") }
    return parts.joinToString(" · ")
}

private fun ago(at: Long): String =
    DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()
