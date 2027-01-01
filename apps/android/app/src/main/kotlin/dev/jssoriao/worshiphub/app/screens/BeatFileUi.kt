package dev.jssoriao.worshiphub.app.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.BeatFile
import dev.jssoriao.worshiphub.music.BeatFileError
import dev.jssoriao.worshiphub.music.BeatFileException
import dev.jssoriao.worshiphub.music.BeatFileResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Picks a beat file for a device song. */
@Stable
class BeatFileIntake internal constructor(val pick: () -> Unit)

/** Bytes of a picked file, at most one more than a beat file may hold (so a file that is too big is told from one that fits). Null when it can't be opened. */
internal fun readPickedBeatFile(context: Context, uri: Uri): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readNBytes(BeatFile.MAX_BYTES + 1) } }.getOrNull()

/**
 * "Add Beat File..." / "Replace Beat File..." of a device song: the system file picker (any file can be picked), the file read
 * through [BeatFile] (size, encoding, format, every row), then what it holds ("130 bpm · 4/4 · 696 beats") with Cancel and Save /
 * Replace. Nothing is written before the button. A file that can't be used goes to `note` with the reason. `saved` runs after a save.
 */
@Composable
fun rememberBeatFile(model: AppModel, song: Song, replaces: Boolean, note: (String) -> Unit, saved: () -> Unit): BeatFileIntake {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var staged by remember { mutableStateOf<BeatFileResult?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    staged = withContext(Dispatchers.IO) {
                        val bytes = readPickedBeatFile(context, uri) ?: throw IllegalStateException()
                        // beats after the end of the song (its longest stem, measured) are left out; else the file's own length is used
                        BeatFile.read(bytes, model.device.songLength(song.id))
                    }
                } catch (e: BeatFileException) {
                    note(e.message ?: BeatFileError.NotABeatFile.message)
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
            title = { Text(if (replaces) "Replace Beat File" else "Add Beat File") },
            text = {
                Column {
                    Text(found.summary)
                    if (found.trimmed > 0) {
                        Text(
                            "${found.trimmed} beat${if (found.trimmed == 1) "" else "s"} after the end of the song ${if (found.trimmed == 1) "was" else "were"} left out.",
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
                            model.saveBeatFile(song, found)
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
    return BeatFileIntake { picker.launch(arrayOf("*/*")) }
}

/** The saved beats as the About sheet shows them: "None", or "130 bpm · 4/4 · 696 beats". */
fun beatsSummary(song: Song, beatCount: Int?): String {
    if (beatCount == null) return "None"
    val beats = "$beatCount beat${if (beatCount == 1) "" else "s"}"
    val bpm = song.bpm ?: return beats
    val meter = song.meter ?: return beats
    return "${BeatFile.describe(bpm, meter)} · $beats"
}
