package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Church
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.BuildConfig
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.formatBpm
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import dev.jssoriao.worshiphub.kit.Church
import dev.jssoriao.worshiphub.kit.ChurchMenu
import dev.jssoriao.worshiphub.kit.DeviceLibrary
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.isOnDevice
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import kotlinx.coroutines.launch
import dev.jssoriao.worshiphub.kit.shownMessage

/**
 * The songs of the library on screen: this device's (when nobody is signed in, or chosen) or the active church's, with
 * search and pull to refresh. A tap opens the song's page. On the device, stems are imported here and swiped away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongsScreen(model: AppModel, open: (Song) -> Unit, openStorage: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val importer = model.importState
    var removing by remember { mutableStateOf<Song?>(null) }
    var editingSong by remember { mutableStateOf<Song?>(null) }
    var removingBroken by remember { mutableStateOf<DeviceLibrary.Broken?>(null) }
    val device = model.showingDevice
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val words = search.trim()
    val shown = if (words.isEmpty()) model.songs else model.songs.filter {
        it.title.contains(words, ignoreCase = true) || it.artist?.contains(words, ignoreCase = true) == true
    }


    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        dev.jssoriao.worshiphub.app.ui.LogoMark(height = 28.dp)
                        Text(if (device) "On This Device" else model.activeChurch?.name ?: "Songs", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    if (device) {
                        IconButton(onClick = { importer.choosing = true }, enabled = !model.importing) {
                            Icon(Icons.Outlined.Add, contentDescription = "Import Stems")
                        }
                    }
                    AccountMenu(model, openStorage = openStorage)
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = model.loadingSongs && model.songs.isNotEmpty(),
            onRefresh = { scope.launch { model.loadSongs() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (model.importing) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = fillColor()) }
                if (!device) item { OfflineNote(model) }
                // a failed import, while there are songs (an empty list says it itself)
                if (model.songs.isNotEmpty()) model.problem?.let { item { Note(it) { model.problem = null } } }
                if (device && model.skippedFiles > 0) item { Note("${model.skippedFiles} ${if (model.skippedFiles == 1) "file wasn't" else "files weren't"} imported.") { model.skippedFiles = 0 } }
                item {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("Search songs") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        shape = MaterialTheme.shapes.extraLarge,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (device) {
                    items(model.brokenSongs, key = { "broken-" + it.id }) { broken ->
                        ListItem(
                            supportingContent = { Text(sizeText(broken.bytes)) },
                            trailingContent = {
                                IconButton(onClick = { removingBroken = broken }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete this song", tint = MaterialTheme.colorScheme.error)
                                }
                            },
                        ) { Text("Can't open this song") }
                    }
                }
                items(shown, key = { it.id }) { song ->
                    if (song.isOnDevice) {
                        SwipeActionsRow(edit = { editingSong = song }, delete = { removing = song }) {
                            SongRow(song, playing = model.player.song?.id == song.id, onClick = { open(song) })
                        }
                    } else {
                        SongRow(song, playing = model.player.song?.id == song.id, onClick = { open(song) })
                    }
                }
            }
            when {
                model.songs.isEmpty() && device && model.brokenSongs.isEmpty() -> Empty(
                    "No Songs Yet", model.problem, icon = Icons.Outlined.MusicNote,
                    retry = { importer.choosing = true }.takeUnless { model.importing }, retryLabel = "Import Stems",
                )
                model.songs.isEmpty() && model.loadingSongs -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
                model.songs.isEmpty() && model.problem != null -> CantLoad("Songs", model.problem!!) { scope.launch { model.loadSongs() } }
                model.songs.isEmpty() -> Empty("No Songs Yet", icon = Icons.Outlined.MusicNote)
                shown.isEmpty() -> Empty("No Results", "Nothing matches “$words”.", icon = Icons.Outlined.Search)
            }
        }
    }
    removing?.let { song -> ConfirmRemove(model, song) { removing = null } }
    editingSong?.let { song -> EditDetails(model, song, note = { model.problem = it }) { editingSong = null } }
    removingBroken?.let { broken -> ConfirmRemoveBroken(model, broken) { removingBroken = null } }
}

/** "Delete “title”? It will be deleted from this device and can't be recovered. Frees 142 MB." */
@Composable
fun ConfirmRemove(model: AppModel, song: Song, done: (removed: Boolean) -> Unit) {
    val bytes by produceState(0L, song.id) { value = withContext(Dispatchers.IO) { runCatching { model.device.size(song.id) }.getOrDefault(0L) } }
    AlertDialog(
        onDismissRequest = { done(false) },
        title = { Text("Delete “${song.title}”?") },
        text = { Text("It will be deleted from this device and can't be recovered. Frees ${sizeText(bytes)}.") },
        confirmButton = {
            TextButton(onClick = {
                // on the model's scope: the dialog and this page leave as soon as the button is pressed
                model.run { model.removeDeviceSong(song) }
                done(true)
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { done(false) }) { Text("Cancel") } },
    )
}

/** A folder that does not open: deleted after the same question. */
@Composable
fun ConfirmRemoveBroken(model: AppModel, broken: DeviceLibrary.Broken, done: () -> Unit) {
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Delete this song?") },
        text = { Text("It will be deleted from this device and can't be recovered. Frees ${sizeText(broken.bytes)}.") },
        confirmButton = {
            TextButton(onClick = {
                model.run { model.removeBroken(broken.id) }
                done()
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
}

/**
 * A row swiped from the end shows two actions, Edit then Delete. The swipe stops at the actions: it never deletes by itself
 * (a full swipe goes no further), and Delete asks first.
 */
@Composable
private fun SwipeActionsRow(edit: () -> Unit, delete: () -> Unit, content: @Composable () -> Unit) {
    val actionWidth = 76.dp
    val maxPx = with(androidx.compose.ui.platform.LocalDensity.current) { (actionWidth * 2).toPx() }
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier.width(actionWidth).fillMaxHeight().background(MaterialTheme.colorScheme.secondaryContainer)
                    .clickable { scope.launch { offset.animateTo(0f) }; edit() },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text("Edit", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            Box(
                Modifier.width(actionWidth).fillMaxHeight().background(MaterialTheme.colorScheme.errorContainer)
                    .clickable { scope.launch { offset.animateTo(0f) }; delete() },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text("Delete", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        Box(
            Modifier
                .offset { androidx.compose.ui.unit.IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.background)
                .draggable(
                    orientation = androidx.compose.foundation.gestures.Orientation.Horizontal,
                    state = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
                        scope.launch { offset.snapTo((offset.value + delta).coerceIn(-maxPx, 0f)) }
                    },
                    onDragStopped = { offset.animateTo(if (offset.value < -maxPx / 2) -maxPx else 0f) },
                ),
        ) { content() }
    }
}
/**
 * Signed in: the email, the libraries (this device, then the person's churches, one at a time, never mixed), Storage,
 * Sign Out. Signed out: Sign In to a Church, Storage.
 */
@Composable
internal fun AccountMenu(model: AppModel, openStorage: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    var allChurches by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (allChurches) AllChurchesSheet(model) { allChurches = false }
    if (appearance) AppearanceSheet { appearance = false }
    // the menu stays open with a spinner on the church being switched to, and closes when that switch is over
    var waiting by remember { mutableStateOf(false) }
    LaunchedEffect(model.switchingTo, model.switchQuestion, model.notice) {
        if (model.switchingTo != null) waiting = true
        else if (waiting || model.switchQuestion != null || model.notice != null) {
            waiting = false
            open = false
        }
    }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.AccountCircle, contentDescription = "Account") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val account = model.account
            if (account != null) {
                Text(account.email, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                // the libraries: this device, then each church, one at a time; the one on screen has a check
                DropdownMenuItem(
                    text = { Text("On This Device") },
                    leadingIcon = { Icon(Icons.Outlined.PhoneAndroid, null) },
                    trailingIcon = { if (model.showingDevice) Icon(Icons.Filled.Check, contentDescription = "Shown now", tint = WorshipHubTheme.colors.highlight) },
                    onClick = {
                        open = false
                        if (!model.showingDevice) model.run { model.requestOpenDevice() }
                    },
                )
                val openId = if (model.showingDevice) null else model.activeChurch?.id
                for (church in ChurchMenu.shown(model.churches, openId, model.recentChurches)) {
                    ChurchItem(model, church, current = church.id == openId, close = { open = false })
                }
                if (ChurchMenu.isShort(model.churches)) {
                    DropdownMenuItem(
                        text = { Text("All Churches") },
                        leadingIcon = { Icon(Icons.Outlined.Church, null) },
                        onClick = {
                            open = false
                            allChurches = true
                        },
                    )
                }
                HorizontalDivider()
            } else {
                DropdownMenuItem(text = { Text("Sign In to a Church") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Login, null) }, onClick = {
                    open = false
                    model.run { model.requestSignIn() }
                })
            }
            DropdownMenuItem(text = { Text("Appearance") }, leadingIcon = { Icon(Icons.Outlined.Palette, null) }, onClick = {
                open = false
                appearance = true
            })
            DropdownMenuItem(text = { Text("Storage") }, leadingIcon = { Icon(Icons.Outlined.SdStorage, null) }, onClick = {
                open = false
                openStorage()
            })
            if (account != null) {
                DropdownMenuItem(
                    text = { Text("Sign Out", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Logout, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = {
                        open = false
                        model.run { model.requestSignOut() }
                    },
                )
            }
            // what someone has installed, when they ask whether they have the latest
            HorizontalDivider()
            Text(
                "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One church in the account menu: a check on the open one, a spinner while switching to it, "Nothing saved" offline. */
@Composable
private fun ChurchItem(model: AppModel, church: Church, current: Boolean, close: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(church.name)
                if (model.offline && !current && !model.hasSavedSongs(church.id)) {
                    Text("Nothing saved", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        leadingIcon = { Icon(Icons.Outlined.Church, null) },
        trailingIcon = {
            if (model.switchingTo == church.name) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else if (current) Icon(Icons.Filled.Check, contentDescription = "Shown now", tint = WorshipHubTheme.colors.highlight)
        },
        onClick = {
            if (current) close()
            else model.run { model.requestChoose(church) }
        },
    )
}
/** Every church, with a search, for a person who is in many. A choice closes the sheet, then runs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AllChurchesSheet(model: AppModel, close: () -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    val openId = if (model.showingDevice) null else model.activeChurch?.id
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = close, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("All Churches", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = words,
            onValueChange = { words = it },
            singleLine = true,
            placeholder = { Text("Search churches") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            items(ChurchMenu.search(model.churches, words), key = { it.id }) { church ->
                val current = church.id == openId
                ListItem(
                    onClick = {
                        close()
                        if (!current) model.run { model.requestChoose(church) }
                    },
                    leadingContent = { Icon(Icons.Outlined.Church, null) },
                    trailingContent = { if (current) Icon(Icons.Filled.Check, contentDescription = "Shown now", tint = WorshipHubTheme.colors.highlight) },
                ) { Text(church.name) }
            }
        }
    }
}
/** One song in the list: its title, then the artist, with the key on the right; a mark while it is the open song. Long titles wrap. */
@Composable
fun SongRow(song: Song, playing: Boolean, onClick: () -> Unit) {
    val facts = song.artist.orEmpty()
    ListItem(
        onClick = onClick,
        supportingContent = if (facts.isEmpty()) null else ({ Text(facts) }),
        trailingContent = song.key?.takeIf { it.isNotBlank() }?.let { key -> { Text(key, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (playing) Icon(Icons.Filled.GraphicEq, contentDescription = "Open in the player", Modifier.size(18.dp), tint = WorshipHubTheme.colors.highlight)
            Text(song.title)
        }
    }
}
/**
 * A song: its chart (with the key bar at the bottom), its title (all of it, on two lines when long), Play into the dock,
 * Follow and View, and its facts. `serviceShift`: semitones a service plays it from the recording.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongPage(model: AppModel, song: Song, serviceShift: Int?, back: () -> Unit, edit: () -> Unit) {
    var showingFacts by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var removingBeat by remember { mutableStateOf(false) }
    var addingChart by remember { mutableStateOf(false) }
    var removingChart by remember { mutableStateOf(false) }
    var removingChords by remember { mutableStateOf(false) }
    var chordsRevision by remember { mutableIntStateOf(0) }
    var chordsText by remember { mutableStateOf<String?>(null) }
    var beatRevision by remember { mutableIntStateOf(0) }
    var beatCount by remember { mutableStateOf<Int?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    // device songs only: church charts are edited elsewhere, and a device song never reaches the network
    val importChart = if (song.isOnDevice) rememberChartImport(model, song) { note = it } else null
    // the beats of a device song come from a beat file only; the count is read when the About sheet opens
    val hasBeatFileRow = song.isOnDevice && song.hasStems
    LaunchedEffect(song.id, song.bpm, song.meter, showingFacts, beatRevision, chordsRevision) {
        if (hasBeatFileRow && showingFacts) {
            beatCount = withContext(Dispatchers.IO) { model.device.beats(song.id)?.grid?.beats?.size }
            chordsText = withContext(Dispatchers.IO) { model.device.chordsSummary(song.id) }
        }
    }
    val beatFile = if (hasBeatFileRow) rememberBeatFile(model, song, replaces = beatCount != null, note = { note = it }, saved = { beatRevision++ }) else null
    val chordsFile = if (hasBeatFileRow) rememberChordsFile(model, song, replaces = chordsText != null, note = { note = it }, saved = { chordsRevision++ }) else null
    val tablet = androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600
    val chart = remember(song.id) { ChartState(model, song, serviceShift, tablet) }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    if (song.hasStems) {
                        IconButton(onClick = {
                            // a service's key, unless a key is already saved for the song
                            model.player.open(song, key = if (model.player.prefs.key(song.id) != 0) null else serviceShift)
                            model.showingPlayer = true
                        }) { Icon(Icons.Filled.PlayArrow, contentDescription = "Play") }
                    }
                    ChartActions(model, chart) { note = it }
                    IconButton(onClick = { showingFacts = true }) { Icon(Icons.Outlined.Info, contentDescription = "About") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            note?.let { Note(it) { note = null } }
            ChartPane(model, chart, empty = if (!model.mayEdit(song)) null else ({
                Button(onClick = edit, Modifier.heightIn(min = 48.dp)) { Text("Write a Chart") }
                OutlinedButton(onClick = { addingChart = true }, Modifier.heightIn(min = 48.dp)) { Text("Add a Chart…") }
            }))
        }
    }
    if (showingFacts) {
        // opens fully: a device song has many rows and the ones below the fold would be easy to miss
        ModalBottomSheet(onDismissRequest = { showingFacts = false }, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            // a device song has many rows (beat and chords files, the chart, its info, delete): they scroll
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 24.dp)) {
                Text(song.title, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Start)
                song.artist?.let { Fact("Artist", it) }
                song.key?.let { Fact("Key", it) }
                song.bpm?.let { Fact("Tempo", "${formatBpm(it)} bpm") }
                song.meter?.let { Fact("Time Signature", dev.jssoriao.worshiphub.music.BeatGrid.meterLabel(it)) }
                if (hasBeatFileRow) {
                    ListItem(
                        supportingContent = { Text(beatsSummary(song, beatCount)) },
                        colors = sheetRowColors(),
                    ) { Text("Beat") }
                    ListItem(
                        onClick = {
                            showingFacts = false
                            beatFile?.pick?.invoke()
                        },
                        leadingContent = { Icon(Icons.Outlined.Timer, null) },
                    ) { Text(if (beatCount != null) "Replace Beat File…" else "Add Beat File…") }
                    if (beatCount != null) {
                        ListItem(
                            onClick = {
                                showingFacts = false
                                removingBeat = true
                            },
                            leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            colors = sheetRowColors(),
                        ) { Text("Remove Beat", color = MaterialTheme.colorScheme.error) }
                    }
                }
                if (hasBeatFileRow) {
                    ListItem(
                        supportingContent = { Text(chordsText ?: "None") },
                        colors = sheetRowColors(),
                    ) { Text("Chords") }
                    ListItem(
                        onClick = {
                            showingFacts = false
                            chordsFile?.pick?.invoke()
                        },
                        leadingContent = { Icon(Icons.Outlined.MusicNote, null) },
                    ) { Text(if (chordsText != null) "Replace Chords File…" else "Add Chords File…") }
                    if (chordsText != null) {
                        ListItem(
                            onClick = {
                                showingFacts = false
                                removingChords = true
                            },
                            leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            colors = sheetRowColors(),
                        ) { Text("Remove Chords", color = MaterialTheme.colorScheme.error) }
                    }
                }
                Fact("Stems", if (song.hasStems) "Yes" else "None yet")
                if (model.mayEdit(song)) {
                    val hasChart = chart.chart != null
                    ListItem(
                        onClick = {
                            showingFacts = false
                            edit()
                        },
                        leadingContent = { Icon(Icons.Outlined.EditNote, null) },
                    ) { Text(if (hasChart) "Edit Chart" else "Write a Chart") }
                    ListItem(
                        onClick = {
                            showingFacts = false
                            addingChart = true
                        },
                        leadingContent = { Icon(Icons.Outlined.UploadFile, null) },
                    ) { Text(if (hasChart) "Replace Chart…" else "Add a Chart…") }
                    if (hasChart) {
                        ListItem(
                            onClick = {
                                showingFacts = false
                                removingChart = true
                            },
                            leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            colors = sheetRowColors(),
                        ) { Text("Remove Chart", color = MaterialTheme.colorScheme.error) }
                    }
                    ListItem(
                        onClick = {
                            showingFacts = false
                            editing = true
                        },
                        leadingContent = { Icon(Icons.Outlined.Edit, null) },
                    ) { Text("Edit Song Info") }
                }
                if (song.isOnDevice) {
                    ListItem(
                        onClick = {
                            showingFacts = false
                            removing = true
                        },
                        leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        colors = sheetRowColors(),
                    ) { Text("Delete Song", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (removingBeat) {
        AlertDialog(
            onDismissRequest = { removingBeat = false },
            title = { Text("Remove the beat of \"${song.title}\"?") },
            text = { Text("The click goes quiet for this song. You can add a beat file again.") },
            confirmButton = {
                TextButton(onClick = {
                    removingBeat = false
                    scope.launch {
                        try {
                            model.clearBeats(song)
                            beatRevision++
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            note = e.shownMessage
                        }
                    }
                }) { Text("Remove Beat", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removingBeat = false }) { Text("Cancel") } },
        )
    }
    if (removingChords) {
        AlertDialog(
            onDismissRequest = { removingChords = false },
            title = { Text("Remove the chords of \"${song.title}\"?") },
            text = { Text("The page shows the chart, or nothing. You can add a chords file again.") },
            confirmButton = {
                TextButton(onClick = {
                    removingChords = false
                    scope.launch {
                        try {
                            model.removeChords(song)
                            chordsRevision++
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            note = e.shownMessage
                        }
                    }
                }) { Text("Remove Chords", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removingChords = false }) { Text("Cancel") } },
        )
    }
    if (addingChart) {
        ModalBottomSheet(onDismissRequest = { addingChart = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text(
                    if (chart.chart != null) "Replace Chart" else "Add a Chart",
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                ListItem(
                    onClick = {
                        addingChart = false
                        importChart?.file?.invoke()
                    },
                    leadingContent = { Icon(Icons.Outlined.UploadFile, null) },
                ) { Text("Choose a Chart File") }
                ListItem(
                    onClick = {
                        addingChart = false
                        importChart?.paste?.invoke()
                    },
                    leadingContent = { Icon(Icons.Outlined.ContentPaste, null) },
                ) { Text("Paste Lyrics & Chords") }
            }
        }
    }
    if (removingChart) {
        AlertDialog(
            onDismissRequest = { removingChart = false },
            title = { Text("Remove the chart of \"${song.title}\"?") },
            text = { Text("It will be deleted from this device and can't be recovered. You can write or add a chart again.") },
            confirmButton = {
                TextButton(onClick = {
                    removingChart = false
                    scope.launch {
                        try {
                            model.removeDeviceChart(song)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            note = e.shownMessage
                        }
                    }
                }) { Text("Remove Chart", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removingChart = false }) { Text("Cancel") } },
        )
    }
    if (editing) EditDetails(model, song, note = { note = it }) { editing = false }
    if (removing) ConfirmRemove(model, song) { removed ->
        removing = false
        if (removed) back()
    }
}

@Composable
private fun Fact(label: String, value: String) {
    ListItem(trailingContent = { Text(value, style = MaterialTheme.typography.bodyLarge) }, colors = sheetRowColors()) { Text(label) }
}
