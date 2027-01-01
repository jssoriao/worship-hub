package dev.jssoriao.worshiphub.app.screens

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.PhoneAndroid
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
import dev.jssoriao.worshiphub.kit.DeviceId
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.SavedStore
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.SongStorage
import dev.jssoriao.worshiphub.kit.StemFiles
import dev.jssoriao.worshiphub.kit.StorageRules
import dev.jssoriao.worshiphub.kit.isOnDevice

/** One song on the device: its stems and saved files, how big, when they came. */
private class StoredSong(val id: String, val title: String, val stems: SongStorage?, val files: List<SavedStore.SavedFile>, val churchNames: List<String> = emptyList()) {
    val bytes: Long get() = (stems?.bytes ?: 0) + files.sumOf { it.bytes }
    val removable: Boolean get() = StorageRules.removable(stems != null, files.size, bytes)
    val updated: Long? get() = (listOfNotNull(stems?.downloaded) + files.map { it.savedAt }).maxOrNull()
}

/** A song of this device's library, for the storage screen: its size and what it has. */
private class DeviceRow(val song: Song?, val brokenId: String?, val title: String, val bytes: Long, val detail: String) {
    val id: String get() = song?.id ?: brokenId.orEmpty()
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
    var deviceRows by remember { mutableStateOf<List<DeviceRow>>(emptyList()) }
    var removingDevice by remember { mutableStateOf<DeviceRow?>(null) }
    LaunchedEffect(revision, model.songs, model.brokenSongs) {
        // the device's own songs: their own section, never part of what Remove All clears
        deviceRows = withContext(Dispatchers.IO) {
            model.device.list().map { e ->
                val parts = buildList {
                    add(if (e.missing) "Stems missing" else if (e.stems.isEmpty()) "Chart only" else "${e.stems.size} ${if (e.stems.size == 1) "stem" else "stems"}")
                    if (model.device.hasChart(e.id)) add("chart")
                    if (model.device.hasBeats(e.id)) add("beat")
                    if (model.device.hasChords(e.id)) add("chords")
                }
                DeviceRow(e.song, null, e.title, runCatching { model.device.size(e.id) }.getOrDefault(0L), parts.joinToString(" · "))
            } + model.device.broken().map { DeviceRow(null, it.id, "Can't open this song", it.bytes, "Delete only") }
        }
        val stems = model.player.files.report().associateBy { it.songId }
        val files = model.saved.songFiles()
        val titles = model.knownTitles()
        val churchNames = model.savedSongChurchNames()
        used = StorageRules.used(model.player.files.total(), files.values.flatMap { list -> list.map { it.bytes } })
        // a device song never has church files; by title, the same title in two churches by church
        rows = StorageRules.order(
            (stems.keys + files.keys + churchNames.keys).distinct().filter { !DeviceId.looksLikeDevice(it) }.map { id ->
                StoredSong(id, titles[id] ?: "Removed song", stems[id], files[id].orEmpty(), churchNames[id].orEmpty())
            },
            { it.title }, { it.churchNames },
        )
    }
    fun remove(id: String) {
        // the open song plays from its files: close it first
        if (model.player.song?.id == id) model.player.dismiss()
        model.player.files.remove(id)
        model.saved.removeSong(id)
        revision++
    }

    // church sections: shown to a signed-in person, or while anything from a church is still saved
    val showChurch = model.isSignedIn || rows.isNotEmpty()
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
            item { SectionTitle("On This Device", Icons.Outlined.PhoneAndroid, deviceRows.sumOf { it.bytes }) }
            if (deviceRows.isEmpty()) {
                item { ListItem { Text("No songs", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            }
            items(deviceRows, key = { "device-" + it.id }) { row ->
                ListItem(
                    supportingContent = { Text(row.detail, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(sizeText(row.bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton(onClick = { removingDevice = row }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Delete, contentDescription = "Delete ${row.title}")
                            }
                        }
                    },
                ) { Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (showChurch) {
            item { HorizontalDivider() }
            item { SectionTitle("Church Downloads", Icons.Outlined.Download, used) }
            item {
                ListItem(trailingContent = { Text("${sizeText(used)} of ${sizeText(StemFiles.LIMIT)}", style = MaterialTheme.typography.bodyLarge) }) { Text("Church downloads") }
            }
            item {
                Box {
                    ListItem(
                        onClick = { choosing = true },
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
            item { Text("Auto: Data Saver on mobile data, Standard on Wi-Fi.", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { HorizontalDivider() }
            item { SectionTitle("Church Songs", Icons.Outlined.LibraryMusic, if (rows.isEmpty()) null else used) }
            if (rows.isEmpty()) {
                item { ListItem { Text("Nothing saved", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            }
            items(rows, key = { it.id }) { row ->
                ListItem(
                    supportingContent = { Text(detail(row), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(sizeText(row.bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (row.removable) {
                                IconButton(onClick = { remove(row.id) }, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Delete, contentDescription = "Remove ${row.title}") }
                            }
                        }
                    },
                ) { Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (rows.any { it.removable }) {
                item {
                    TextButton(onClick = { confirmingRemoveAll = true }, modifier = Modifier.padding(8.dp)) {
                        Text("Remove All", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            }
        }
    }
    removingDevice?.let { row ->
        val song = row.song
        if (song != null) {
            ConfirmRemove(model, song) {
                removingDevice = null
                revision++
            }
        } else {
            ConfirmRemoveBroken(model, DeviceLibrary.Broken(row.id, row.bytes)) {
                removingDevice = null
                revision++
            }
        }
    }
    if (confirmingRemoveAll) {
        AlertDialog(
            onDismissRequest = { confirmingRemoveAll = false },
            title = { Text("Remove all church downloads?") },
            text = { Text("Songs on This Device stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingRemoveAll = false
                    // a device song is never touched: it stays open
                    if (model.player.song?.isOnDevice == false) model.player.dismiss()
                    model.player.files.removeAll()
                    rows.filter { it.removable }.forEach { model.saved.removeSong(it.id) }
                    revision++
                }) { Text("Remove All", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmingRemoveAll = false }) { Text("Cancel") } },
        )
    }
}

/** A section title: icon, name (brighter and larger than the rows), the size on the right. */
@Composable
private fun SectionTitle(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, bytes: Long?) {
    androidx.compose.foundation.layout.Row(
        Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (bytes != null) Text(sizeText(bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
/** "Stems (Standard) · chart · lyrics · downloaded 2 hours ago · played yesterday" */
private fun detail(row: StoredSong): String {
    val parts = mutableListOf<String>()
    if (row.churchNames.isNotEmpty()) parts.add(row.churchNames.joinToString(", "))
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
