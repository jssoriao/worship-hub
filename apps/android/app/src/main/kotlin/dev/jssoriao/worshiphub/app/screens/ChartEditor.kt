package dev.jssoriao.worshiphub.app.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.PlayerModel
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.ChartFile
import dev.jssoriao.worshiphub.music.ChartText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The ChordPro text of a song's chart. Cancel, Back and every other way out ask "Save your changes?" while there are
 * unsaved changes ([AppModel.requestEditorExit]). The draft survives rotation and process death; it is compared with what
 * is stored. A phone shows Edit or Preview, a wide screen both.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChartEditor(model: AppModel, song: Song, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val player = model.player
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val wide = LocalConfiguration.current.smallestScreenWidthDp >= 600
    // what is stored (or the template for a song with no chart): the draft is compared with it
    var base by remember { mutableStateOf<String?>(null) }
    var loadProblem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var drafted by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val limit = if (song.isOnDevice) ChartFile.DEVICE_MAX else ChartFile.CHURCH_MAX
    val dirty = base != null && value.text != base

    DisposableEffect(Unit) {
        model.editorOpened()
        onDispose { model.editorClosed() }
    }
    LaunchedEffect(dirty) { model.editorChanged(dirty) }
    LaunchedEffect(song.id, reload) {
        loadProblem = null
        try {
            val stored = model.chartTextForEdit(song)
            val start = stored?.takeIf { it.isNotBlank() } ?: ChartText.template
            base = start
            // a restored draft stays; a new editor starts from what is stored
            if (!drafted) {
                value = TextFieldValue(start)
                drafted = true
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            loadProblem = e.shownMessage
        }
    }
    val preview = remember(song.id) { ChartState(model, song, null, wide, preview = true) }
    LaunchedEffect(value.text, base) {
        delay(250)
        preview.showText(value.text)
    }

    /** Saves the text; true when it is stored (the failure is shown in the note, the draft stays). */
    suspend fun save(): Boolean {
        if (saving) return false
        val text = value.text
        saving = true
        note = null
        try {
            val clean = if (text.isBlank()) {
                if (!song.isOnDevice) throw IllegalArgumentException("A chart can't be empty.")
                ""
            } else {
                ChartFile.text(text.encodeToByteArray(), limit)
            }
            model.saveChart(song, clean)
            base = clean.ifBlank { ChartText.template }
            value = TextFieldValue(base.orEmpty(), TextRange(minOf(value.selection.end, base.orEmpty().length)))
            return true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            note = if (e is IllegalArgumentException) e.message else e.shownMessage
            return false
        } finally {
            saving = false
        }
    }

    fun leave() {
        scope.launch { model.requestEditorExit { close() } }
    }

    fun insert(edit: ChartText.Edit) {
        value = TextFieldValue(edit.text, TextRange(edit.cursor))
        note = null
        // the text box is only there on the Edit tab
        tab = 0
        scope.launch {
            delay(50)
            try {
                focus.requestFocus()
            } catch (_: IllegalStateException) {
            }
        }
    }

    fun line(text: String) {
        val a = minOf(value.selection.start, value.selection.end)
        val b = maxOf(value.selection.start, value.selection.end)
        insert(ChartText.insertLine(text, value.text, a, b))
    }

    val song0 = player.song
    val isThisSong = song0?.id == song.id
    val ready = isThisSong && player.phase == PlayerModel.Phase.Ready

    BackHandler { leave() }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                navigationIcon = { TextButton(onClick = { leave() }, Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
                title = { Text("Edit Chart", style = MaterialTheme.typography.titleMedium) },
                actions = {
                    TextButton(
                        onClick = { scope.launch { if (save()) close() } },
                        // a church chart needs the server: offline, Save waits and the draft stays
                        enabled = dirty && !saving && (song.isOnDevice || !model.offline),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Save") }
                },
            )
        },
        bottomBar = {
            if (base != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.navigationBarsPadding().imePadding()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Tool("Chord") { insert(ChartText.insertChord(value.text, value.selection.start, value.selection.end)) }
                            Tool("Section") { picking = "section" }
                            Tool("Key") { picking = "key" }
                            Tool("Mark Cue", enabled = ready) { line(ChartText.cue(player.position)) }
                        }
                        if (song.hasStems) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                when {
                                    ready -> Tool(if (player.isPlaying) "Pause" else "Play", icon = if (player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow) { player.togglePlay() }
                                    isThisSong && player.phase is PlayerModel.Phase.Loading -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                    }
                                    else -> Tool("Play", icon = Icons.Filled.PlayArrow) { player.open(song) }
                                }
                                if (ready) Text(clock(player.position) + " / " + clock(player.duration), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            when {
                loadProblem != null -> CantLoad("the Chart", loadProblem!!) { reload++ }
                base == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                else -> {
                    note?.let { Note(it) { note = null } }
                    if (value.text.encodeToByteArray().size > limit && note == null) Note("This chart is too long.") {}
                    if (!wide) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            listOf("Edit", "Preview").forEachIndexed { i, label ->
                                SegmentedButton(
                                    selected = tab == i,
                                    onClick = {
                                        if (i == 1) focusManager.clearFocus()
                                        tab = i
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(label) }
                            }
                        }
                    }
                    Row(Modifier.fillMaxSize()) {
                        if (wide || tab == 0) {
                            TextBox(value, { value = it; note = null }, focus, Modifier.weight(1f).fillMaxSize())
                        }
                        if (wide || tab == 1) {
                            Box(Modifier.weight(1f).fillMaxSize()) { ChartPane(model, preview) }
                        }
                    }
                }
            }
        }
    }

    when (picking) {
        "section" -> PickerSheet({ picking = null }) {
            ChartText.sectionNames.forEach { name ->
                ListItem(
                    onClick = {
                        picking = null
                        line(ChartText.heading(name, value.text))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(name) }
            }
        }
        "key" -> PickerSheet({ picking = null }) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val major = ChartText.keys.take(12)
                val minor = ChartText.keys.drop(12)
                for (group in listOf(major, minor)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        group.forEach { key ->
                            OutlinedButton(
                                onClick = {
                                    picking = null
                                    line(ChartText.keyChange(key))
                                },
                                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 72.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) { Text(key) }
                        }
                    }
                    if (group === major) HorizontalDivider()
                }
            }
        }
    }

    if (model.exitQuestion) {
        AlertDialog(
            onDismissRequest = { if (!saving) model.exitCancelled() },
            title = { Text("Save your changes?") },
            text = note?.let { { Text(it) } },
            confirmButton = {
                TextButton(onClick = { scope.launch { if (save()) model.exitSaved() } }, enabled = !saving && (song.isOnDevice || !model.offline)) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { model.exitDiscarded() }, enabled = !saving) { Text("Don't Save") }
                    TextButton(onClick = { model.exitCancelled() }, enabled = !saving) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun TextBox(value: TextFieldValue, change: (TextFieldValue) -> Unit, focus: FocusRequester, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp).focusRequester(focus),
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, fontSize = 15.sp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
    )
}

/** A toolbar button: at least 48 dp high, with its label always visible. */
@Composable
private fun Tool(label: String, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(18.dp))
            Box(Modifier.size(4.dp))
        }
        Text(label)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerSheet(dismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { content() }
    }
}

private fun clock(seconds: Double): String {
    val total = maxOf(0, seconds.toInt())
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}
