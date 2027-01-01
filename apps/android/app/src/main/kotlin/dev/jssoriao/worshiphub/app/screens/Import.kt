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
import androidx.compose.material.icons.outlined.TextFields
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
import androidx.compose.runtime.LaunchedEffect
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
import dev.jssoriao.worshiphub.kit.ImportSummary
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.BeatCandidate
import dev.jssoriao.worshiphub.music.BeatChoice
import dev.jssoriao.worshiphub.music.BeatFile
import dev.jssoriao.worshiphub.music.BeatFileChoice
import dev.jssoriao.worshiphub.music.BeatFileResult
import dev.jssoriao.worshiphub.music.ChartFile
import dev.jssoriao.worshiphub.music.ChartFileText
import dev.jssoriao.worshiphub.music.ChordsChoice
import dev.jssoriao.worshiphub.music.ChordsFileChoice
import dev.jssoriao.worshiphub.music.ChordsSource
import dev.jssoriao.worshiphub.kit.DeviceId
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
    /** what the scan found, shown before anything is copied: "12 stems in 3 groups, 842 MB" */
    internal var summary by mutableStateOf<ImportSummary?>(null)
    /** the beat file found beside the picked folder's stems (a zip's is in [summary]) */
    internal var beat by mutableStateOf<BeatFileResult?>(null)
    /** the chords file (and key file) found beside the picked folder's stems, kept to be read again after the copy */
    internal var chords by mutableStateOf<ChordsSource?>(null)
    /** the "chart without stems" dialog is showing */
    var newChart by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StemImporter(model: AppModel, state: StemImport) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun found(read: suspend () -> PickedFiles) {
        scope.launch {
            val (found, title, skipped, beatChoice, chordsChoice) = try {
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
            state.summary = ImportSummary(
                found.size, found.map { it.group }.filter { it.isNotEmpty() }.toSet().size, found.sumOf { maxOf(it.size, 0L) }, skipped,
                beat = beatChoice.result, chords = chordsChoice.result, warnings = beatChoice.warnings + chordsChoice.warnings,
            )
            state.beat = beatChoice.result
            state.chords = chordsChoice.source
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
    NewChartSong(model, state)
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
                ListItem(
                    onClick = {
                        state.choosing = false
                        state.newChart = true
                    },
                    leadingContent = { Icon(Icons.Outlined.TextFields, null) },
                ) { Text("A Chart Without Stems") }
            }
        }
    }
    val picked = state.picked
    val zipFile = state.zip
    // a zip is scanned (its directory only) before anything is copied out of it
    LaunchedEffect(zipFile) {
        if (zipFile == null) return@LaunchedEffect
        try {
            state.summary = withContext(Dispatchers.IO) { model.device.scanZip(zipFile) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            model.problem = e.shownMessage
            zipFile.delete()
            if (state.zip == zipFile) state.zip = null
        }
    }
    if (picked != null || zipFile != null) {
        fun leave() {
            zipFile?.delete()
            state.picked = null
            state.zip = null
            state.summary = null
            state.beat = null
            state.chords = null
        }
        AlertDialog(
            onDismissRequest = { leave() },
            title = { Text("Name the Song") },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    state.summary?.let { summary ->
                        Text(summaryText(summary), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // a beat file that was recognised but refused: the song is still added
                        summary.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    OutlinedTextField(value = state.title, onValueChange = { state.title = it }, label = { Text("Title") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val title = state.title
                    val beat = state.beat
                    val chords = state.chords
                    state.picked = null
                    state.zip = null
                    state.summary = null
                    state.beat = null
                    state.chords = null
                    // the model's scope: this dialog is gone as soon as the button is pressed
                    model.run {
                        // a zip's file is deleted by the import, whatever happens
                        if (zipFile != null) model.importZip(zipFile, title) else if (picked != null) model.importSong(picked, title, beat, chords)
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { leave() }) { Text("Cancel") } },
        )
    }
}

/** A picked folder: its audio, and one level of subfolders as groups (a combined stem is named like its folder). Hidden and other files are counted, not read. */
private fun foundInTree(context: Context, uri: Uri): PickedFiles {
    val root = DocumentFile.fromTreeUri(context, uri) ?: return PickedFiles(emptyList(), "", 0)
    val resolver = context.contentResolver
    val out = mutableListOf<DeviceLibrary.Found>()
    // .json files at the top level or in a `stems` folder: the beat file is one of them (told apart by content)
    val candidates = mutableListOf<BeatCandidate>()
    fun candidate(path: List<String>, f: DocumentFile) {
        candidates.add(BeatCandidate(path, f.length()) {
            runCatching { resolver.open(f.uri).use { it.readNBytes(BeatFile.MAX_BYTES + 1) }.takeIf { it.size <= BeatFile.MAX_BYTES } }.getOrNull()
        })
    }
    var skipped = 0
    var seen = 0
    // one more than allowed is enough to refuse; a huge folder is not walked to its end
    val enough = ImportRules.MAX_STEMS + 1
    fun tooMany() { throw IllegalArgumentException("This folder has too many files.") }
    for (item in root.listFiles().sortedBy { it.name?.lowercase() }) {
        if (out.size >= enough) break
        if (++seen > ImportRules.MAX_ZIP_ENTRIES) tooMany()
        val name = item.name ?: continue
        if (name.startsWith(".")) { skipped++; continue }
        if (item.isDirectory) {
            for (f in item.listFiles().sortedBy { it.name?.lowercase() }) {
                if (out.size >= enough) break
                if (++seen > ImportRules.MAX_ZIP_ENTRIES) tooMany()
                val fileName = f.name ?: continue
                if (!fileName.startsWith(".") && f.isFile && BeatFile.isCandidate(fileName) && BeatFileChoice.isPlace(listOf(name))) {
                    candidate(listOf(name, fileName), f)
                } else if (!fileName.startsWith(".") && f.isFile && DeviceLibrary.isAudio(fileName)) out.add(DeviceLibrary.Found("$name/$fileName", name, f.length()) { resolver.open(f.uri) }) else skipped++
            }
        } else if (item.isFile && DeviceLibrary.isAudio(name)) {
            out.add(DeviceLibrary.Found(name, "", item.length()) { resolver.open(item.uri) })
        } else if (item.isFile && BeatFile.isCandidate(name)) {
            candidate(listOf(name), item)
        } else {
            skipped++
        }
    }
    return PickedFiles(out, root.name ?: "", skipped, BeatFileChoice.choose(candidates, useFileDuration = false), ChordsFileChoice.choose(candidates))
}
/** Picked audio files: single stems. One file names the song. */
private fun foundInFiles(context: Context, uris: List<Uri>): PickedFiles {
    val resolver = context.contentResolver
    val named = uris.mapNotNull { uri -> DocumentFile.fromSingleUri(context, uri)?.let { Triple(it.name ?: return@let null, uri, it.length()) } }
    val out = named.filter { DeviceLibrary.isAudio(it.first) }.distinctBy { it.first }.sortedBy { it.first.lowercase() }
        .map { (name, uri, size) -> DeviceLibrary.Found(name, "", size) { resolver.open(uri) } }
    val title = if (out.size == 1) out[0].file.substringBeforeLast('.') else ""
    return PickedFiles(out, title, uris.size - out.size)
}
/** What a pick gave: the audio, a suggested title, how many files were left out, and the beat file found beside the stems. */
internal data class PickedFiles(val found: List<DeviceLibrary.Found>, val title: String, val skipped: Int, val beat: BeatChoice = BeatChoice(null, null, emptyList()), val chords: ChordsChoice = ChordsChoice.NONE)
/** "12 stems in 3 groups, 842 MB · chart · beat · chords" */
internal fun summaryText(s: ImportSummary): String {
    val stems = "${s.stems} ${if (s.stems == 1) "stem" else "stems"}"
    val groups = if (s.groups > 0) " in ${s.groups} ${if (s.groups == 1) "group" else "groups"}" else ""
    val size = if (s.bytes > 0) ", ${sizeText(s.bytes)}" else ""
    return stems + groups + size + (if (s.chart) " · chart" else "") + (if (s.beat != null) " · beat" else "") + (if (s.chords != null) " · chords" else "")
}
private fun Array<DocumentFile>.visible() = filter { it.name?.startsWith(".") == false }.sortedBy { it.name?.lowercase() }

private fun ContentResolver.open(uri: Uri) = openInputStream(uri) ?: throw FileNotFoundException("Can't read $uri")

/** Ways to bring a chart into a device song: a file, or pasted text. Both end in the same preview. `invoke` picks a file. */
class ChartIntake internal constructor(val file: () -> Unit, val paste: () -> Unit) {
    operator fun invoke() = file()
}
/**
 * Brings a chart into a device song: a file (`.pro`, `.cho`, `.chordpro`, `.crd`, or `.txt` picked by hand; no MIME type is
 * set, so any file can be picked) or pasted lyrics and chords. The text goes through [ChartFileText] (size, encoding,
 * hidden marks), then shows as the chart will look with Cancel and Save (or Replace Chart when the song has one). Nothing
 * is written before that is confirmed. Failures go to `note`.
 */
@Composable
fun rememberChartImport(model: AppModel, song: Song, note: (String) -> Unit): ChartIntake {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var staged by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var pasting by remember { mutableStateOf(false) }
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
    if (pasting) {
        PasteChartDialog(askTitle = false, cancel = { pasting = false }) { _, text ->
            pasting = false
            scope.launch { staged = text to (model.chartText(song) != null) }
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
    return ChartIntake({ picker.launch(arrayOf("*/*")) }, { pasting = true })
}
/**
 * Paste Lyrics & Chords: a text box, then Preview. The text is checked with [ChartFileText] (the same rule as a file) before
 * the preview. `askTitle` adds a Title field (a new chart-only song).
 */
@Composable
internal fun PasteChartDialog(askTitle: Boolean, cancel: () -> Unit, preview: (title: String, text: String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(if (askTitle) "A Chart Without Stems" else "Paste Lyrics & Chords") },
        text = {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                if (askTitle) OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(value = text, onValueChange = { text = it; problem = null }, label = { Text("Lyrics & Chords") }, minLines = 6, maxLines = 12, modifier = Modifier.fillMaxWidth())
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    val clean = ChartFileText.validate(text.encodeToByteArray())
                    val name = DisplayName.clean(title, "")
                    if (askTitle && name.isEmpty()) problem = "Give the song a name." else preview(name, clean)
                } catch (e: IllegalArgumentException) {
                    problem = e.message ?: "Can't use that text."
                }
            }) { Text("Preview") }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}
/** A new song with a title and a chart and no stems: paste, preview, Save. */
@Composable
internal fun NewChartSong(model: AppModel, state: StemImport) {
    if (!state.newChart) return
    var staged by remember { mutableStateOf<Pair<String, String>?>(null) }
    val current = staged
    if (current == null) {
        PasteChartDialog(askTitle = true, cancel = { state.newChart = false }) { title, text -> staged = title to text }
    } else {
        // a stand-in song, so the preview draws the chart the way the song page will
        val stand = Song(DeviceId.PREFIX + "0".repeat(24), current.first, hasStems = false)
        ChartImportPreview(model, stand, current.second, replaces = false, cancel = { state.newChart = false }) {
            state.newChart = false
            model.run { model.createChartOnly(current.first, current.second) }
        }
    }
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
