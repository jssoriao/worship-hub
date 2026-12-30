package dev.jssoriao.worshiphub.app.screens

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.DisplayName
import dev.jssoriao.worshiphub.kit.ImportRules
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.ChartFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

/**
 * Importing stems as one song of this device: a folder, audio files or a zip, then the song's name. It lives in the
 * [AppModel] (not in one screen), so the name question shows on any screen when a zip is shared to the app.
 */
@Stable
class StemImport {
    /** the choice between a folder, files and a zip is showing */
    var choosing by mutableStateOf(false)
    internal var picked by mutableStateOf<List<DeviceLibrary.Found>?>(null)

    /** a zip already copied into the app's cache (picked, or shared to the app), waiting for its name */
    var zip by mutableStateOf<File?>(null)
    var title by mutableStateOf("")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StemImporter(model: AppModel, state: StemImport) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun found(read: suspend () -> Pair<List<DeviceLibrary.Found>, String>) {
        scope.launch {
            val (found, title) = try {
                withContext(Dispatchers.IO) { read() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                model.problem = e.message ?: "Can't read those files."
                return@launch
            }
            if (found.isEmpty()) {
                model.problem = DeviceLibrary.NO_AUDIO
                return@launch
            }
            model.problem = null
            state.title = DisplayName.clean(title, "")
            state.picked = found
        }
    }

    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) found { foundInTree(context, uri) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) found { foundInFiles(context, uris) }
    }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val name = DocumentFile.fromSingleUri(context, uri)?.name.orEmpty()
                val copy = model.copyToCache(uri) ?: return@launch
                state.title = DisplayName.clean(name.substringBeforeLast('.', name), "")
                state.zip = copy
            }
        }
    }
    if (state.choosing) {
        ModalBottomSheet(onDismissRequest = { state.choosing = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text("Import Stems", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
                ListItem(
                    onClick = {
                        state.choosing = false
                        folder.launch(null)
                    },
                    leadingContent = { Icon(Icons.Outlined.Folder, null) },
                    colors = sheetRowColors(),
                ) { Text("A Folder of Stems") }
                ListItem(
                    onClick = {
                        state.choosing = false
                        files.launch(arrayOf("audio/*"))
                    },
                    leadingContent = { Icon(Icons.Outlined.AudioFile, null) },
                    colors = sheetRowColors(),
                ) { Text("Audio Files") }
                ListItem(
                    onClick = {
                        state.choosing = false
                        zip.launch(arrayOf("application/zip", "application/x-zip-compressed"))
                    },
                    leadingContent = { Icon(Icons.Outlined.FolderZip, null) },
                ) { Text("A Zip File") }
            }
        }
    }
    val picked = state.picked
    val zipFile = state.zip
    if (picked != null || zipFile != null) {
        fun leave() {
            zipFile?.delete()
            state.picked = null
            state.zip = null
        }
        AlertDialog(
            onDismissRequest = { leave() },
            title = { Text("Name the Song") },
            text = {
                OutlinedTextField(value = state.title, onValueChange = { state.title = it }, label = { Text("Title") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val title = state.title
                    state.picked = null
                    state.zip = null
                    scope.launch {
                        // a zip's file is deleted by the import, whatever happens
                        if (zipFile != null) model.importZip(zipFile, title) else if (picked != null) model.importSong(picked, title)
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { leave() }) { Text("Cancel") } },
        )
    }
}

/** A picked folder: its audio, and one level of subfolders as groups (a combined stem is named like its folder). */
private fun foundInTree(context: Context, uri: Uri): Pair<List<DeviceLibrary.Found>, String> {
    val root = DocumentFile.fromTreeUri(context, uri) ?: return emptyList<DeviceLibrary.Found>() to ""
    val resolver = context.contentResolver
    val out = mutableListOf<DeviceLibrary.Found>()
    // one more than allowed is enough to refuse: a huge folder is not walked to its end
    val enough = ImportRules.MAX_STEMS + 1
    for (item in root.listFiles().visible()) {
        if (out.size >= enough) break
        val name = item.name ?: continue
        if (item.isDirectory) {
            for (f in item.listFiles().visible()) {
                if (out.size >= enough) break
                val fileName = f.name ?: continue
                if (f.isFile && DeviceLibrary.isAudio(fileName)) out.add(DeviceLibrary.Found("$name/$fileName", name, f.length()) { resolver.open(f.uri) })
            }
        } else if (item.isFile && DeviceLibrary.isAudio(name)) {
            out.add(DeviceLibrary.Found(name, "", item.length()) { resolver.open(item.uri) })
        }
    }
    return out to (root.name ?: "")
}

/** Picked audio files: single stems. One file names the song. */
private fun foundInFiles(context: Context, uris: List<Uri>): Pair<List<DeviceLibrary.Found>, String> {
    val resolver = context.contentResolver
    val named = uris.mapNotNull { uri -> DocumentFile.fromSingleUri(context, uri)?.let { Triple(it.name ?: return@let null, uri, it.length()) } }
    val out = named.filter { DeviceLibrary.isAudio(it.first) }.distinctBy { it.first }.sortedBy { it.first.lowercase() }
        .map { (name, uri, size) -> DeviceLibrary.Found(name, "", size) { resolver.open(uri) } }
    val title = if (out.size == 1) out[0].file.substringBeforeLast('.') else ""
    return out to title
}

private fun Array<DocumentFile>.visible() = filter { it.name?.startsWith(".") == false }.sortedBy { it.name?.lowercase() }

private fun ContentResolver.open(uri: Uri) = openInputStream(uri) ?: throw FileNotFoundException("Can't read $uri")

/**
 * Picks a chart file for a device song: `.pro`, `.cho`, `.chordpro` or `.txt` (no MIME type is set for them, so any file
 * can be picked). Reads at most the limit, refuses what is not plain text, then shows the chart as it will look with
 * Cancel and Save (or Replace Chart when the song has one). Nothing is written before that is confirmed. Returns what
 * opens the picker; its failures go to `note`.
 */
@Composable
fun rememberChartImport(model: AppModel, song: Song, note: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var staged by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        val name = DocumentFile.fromSingleUri(context, uri)?.name.orEmpty()
                        val stream = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
                        val bytes = stream.use { ChartFile.readBounded(it, ChartFile.DEVICE_MAX) } ?: throw IllegalArgumentException("This chart is too long.")
                        ChartFile.read(name, bytes)
                    }
                    staged = text to (model.chartText(song) != null)
                } catch (e: IllegalArgumentException) {
                    note(e.message ?: "Can't use that file.")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    note("Can't read that file.")
                }
            }
        }
    }
    staged?.let { (text, replaces) ->
        ChartImportPreview(model, song, text, replaces, cancel = { staged = null }) {
            staged = null
            scope.launch {
                try {
                    model.saveChart(song, text)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    note(e.shownMessage)
                }
            }
        }
    }
    return { picker.launch(arrayOf("*/*")) }
}

/** The picked chart file drawn as the song page will draw it, with Cancel and Save / Replace Chart. Nothing is written until the button. */
@Composable
private fun ChartImportPreview(model: AppModel, song: Song, text: String, replaces: Boolean, cancel: () -> Unit, confirm: () -> Unit) {
    val tablet = androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600
    val state = remember(text) { ChartState(model, song, null, tablet, preview = true).also { it.showText(text) } }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = cancel, Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                    Text("Preview", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    TextButton(onClick = confirm, Modifier.heightIn(min = 48.dp)) { Text(if (replaces) "Replace Chart" else "Save") }
                }
                Box(Modifier.weight(1f)) { ChartPane(model, state) }
            }
        }
    }
}
