package dev.jssoriao.worshiphub.app.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.ChordsFile
import dev.jssoriao.worshiphub.music.ChordsFileError
import dev.jssoriao.worshiphub.music.ChordsFileException
import dev.jssoriao.worshiphub.music.ChordsFileResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Add Chords File..." / "Replace Chords File..." of a device song. `pick` opens the system file picker. */
class ChordsFileIntake internal constructor(val pick: () -> Unit)

/**
 * The chords of a device song come from a chords JSON file (and, beside it, a key file that says sharps or flats): the person picks
 * it, or both files together, with the system file picker. The chords file is read through [ChordsFile] (size, encoding, every
 * row), spelled by the key file, else the song's own key, and cut at the song's measured length; then what it holds
 * ("42 chords · key G") is shown with Cancel and Save / Replace. Nothing is written before the button. A file that can't be used
 * goes to `note` with the reason. `saved` runs after a save.
 */
@Composable
fun rememberChordsFile(model: AppModel, song: Song, replaces: Boolean, note: (String) -> Unit, saved: () -> Unit): ChordsFileIntake {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var staged by remember { mutableStateOf<ChordsFileResult?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                try {
                    staged = withContext(Dispatchers.IO) {
                        // the chords file, and the key file if it was picked with it: told apart by their content
                        val files = uris.take(4).map { readPickedBeatFile(context, it) ?: throw IllegalStateException() }
                        val chords = files.firstOrNull { ChordsFile.recognises(it) } ?: throw ChordsFileException(ChordsFileError.NotAChordsFile)
                        val key = files.firstOrNull { ChordsFile.keyInfo(it) != null }
                        ChordsFile.read(chords, key, song.key, model.device.songLength(song.id))
                    }
                } catch (e: ChordsFileException) {
                    note(e.message ?: ChordsFileError.NotAChordsFile.message)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    note("Couldn't open that file. Try another file.")
                }
            }
        }
    }
    staged?.let { found ->
        AlertDialog(
            onDismissRequest = { staged = null },
            title = { Text(if (replaces) "Replace Chords File" else "Add Chords File") },
            text = {
                Column {
                    Text(found.summary)
                    if (found.trimmed > 0) {
                        Text(
                            "${found.trimmed} chord${if (found.trimmed == 1) "" else "s"} after the end of the song ${if (found.trimmed == 1) "was" else "were"} left out.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    staged = null
                    scope.launch {
                        try {
                            model.saveChordsFile(song, found)
                            saved()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            note(e.shownMessage)
                        }
                    }
                }) { Text(if (replaces) "Replace" else "Save") }
            },
            dismissButton = { TextButton(onClick = { staged = null }) { Text("Cancel") } },
        )
    }
    return ChordsFileIntake { picker.launch(arrayOf("*/*")) }
}
