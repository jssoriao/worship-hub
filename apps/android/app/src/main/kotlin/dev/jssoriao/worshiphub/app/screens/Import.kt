package dev.jssoriao.worshiphub.app.screens

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/** Importing stems as one song of this device: a folder or audio files, then the song's name. */
@Stable
class StemImport {
    /** the choice between a folder and files is showing */
    var choosing by mutableStateOf(false)
    internal var picked by mutableStateOf<List<DeviceLibrary.Found>?>(null)
    internal var title by mutableStateOf("")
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
                model.problem = e.message ?: "Can't read those files."
                return@launch
            }
            if (found.isEmpty()) {
                model.problem = DeviceLibrary.NO_AUDIO
                return@launch
            }
            model.problem = null
            state.title = title
            state.picked = found
        }
    }

    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) found { foundInTree(context, uri) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) found { foundInFiles(context, uris) }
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
            }
        }
    }

    val picked = state.picked
    if (picked != null) {
        AlertDialog(
            onDismissRequest = { state.picked = null },
            title = { Text("Name the Song") },
            text = {
                OutlinedTextField(value = state.title, onValueChange = { state.title = it }, label = { Text("Title") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val title = state.title
                    state.picked = null
                    scope.launch { model.importSong(picked, title) }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { state.picked = null }) { Text("Cancel") } },
        )
    }
}

/** A picked folder: its audio, and one level of subfolders as groups (a combined stem is named like its folder). */
private fun foundInTree(context: Context, uri: Uri): Pair<List<DeviceLibrary.Found>, String> {
    val root = DocumentFile.fromTreeUri(context, uri) ?: return emptyList<DeviceLibrary.Found>() to ""
    val resolver = context.contentResolver
    val out = mutableListOf<DeviceLibrary.Found>()
    for (item in root.listFiles().visible()) {
        val name = item.name ?: continue
        if (item.isDirectory) {
            for (f in item.listFiles().visible()) {
                val fileName = f.name ?: continue
                if (f.isFile && DeviceLibrary.isAudio(fileName)) out.add(DeviceLibrary.Found("$name/$fileName", name) { resolver.open(f.uri) })
            }
        } else if (item.isFile && DeviceLibrary.isAudio(name)) {
            out.add(DeviceLibrary.Found(name, "") { resolver.open(item.uri) })
        }
    }
    return out to (root.name ?: "")
}

/** Picked audio files: single stems. One file names the song. */
private fun foundInFiles(context: Context, uris: List<Uri>): Pair<List<DeviceLibrary.Found>, String> {
    val resolver = context.contentResolver
    val named = uris.mapNotNull { uri -> DocumentFile.fromSingleUri(context, uri)?.name?.let { it to uri } }
    val out = named.filter { DeviceLibrary.isAudio(it.first) }.distinctBy { it.first }.sortedBy { it.first.lowercase() }
        .map { (name, uri) -> DeviceLibrary.Found(name, "") { resolver.open(uri) } }
    val title = if (out.size == 1) out[0].file.substringBeforeLast('.') else ""
    return out to title
}

private fun Array<DocumentFile>.visible() = filter { it.name?.startsWith(".") == false }.sortedBy { it.name?.lowercase() }

private fun ContentResolver.open(uri: Uri) = openInputStream(uri) ?: throw FileNotFoundException("Can't read $uri")
