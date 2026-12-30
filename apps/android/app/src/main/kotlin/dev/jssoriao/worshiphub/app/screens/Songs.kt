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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Church
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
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
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.isOnDevice
import androidx.compose.foundation.background
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import kotlinx.coroutines.launch

/**
 * The songs of the library on screen: this device's (when nobody is signed in, or chosen) or the active church's, with
 * search and pull to refresh. A tap opens the song's page. On the device, stems are imported here and swiped away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongsScreen(model: AppModel, open: (Song) -> Unit, openStorage: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var choosingChurch by rememberSaveable { mutableStateOf(false) }
    val importer = remember { StemImport() }
    var removing by remember { mutableStateOf<Song?>(null) }
    val device = model.showingDevice
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val words = search.trim()
    val shown = if (words.isEmpty()) model.songs else model.songs.filter {
        it.title.contains(words, ignoreCase = true) || it.artist?.contains(words, ignoreCase = true) == true
    }

    if (choosingChurch) {
        ChurchPicker(model, onDone = { choosingChurch = false })
        androidx.activity.compose.BackHandler { choosingChurch = false }
        return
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
                    AccountMenu(model, switchChurch = { choosingChurch = true }, openStorage = openStorage)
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
                // a failed import, while there are songs (an empty list says it itself)
                if (device && model.songs.isNotEmpty()) model.problem?.let { item { Note(it) { model.problem = null } } }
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
                items(shown, key = { it.id }) { song ->
                    if (song.isOnDevice) {
                        RemovableRow(remove = { removing = song }) {
                            SongRow(song, playing = model.player.song?.id == song.id, onClick = { open(song) })
                        }
                    } else {
                        SongRow(song, playing = model.player.song?.id == song.id, onClick = { open(song) })
                    }
                }
            }
            when {
                model.songs.isEmpty() && device -> Empty(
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
    StemImporter(model, importer)
    removing?.let { song -> ConfirmRemove(model, song) { removing = null } }
}

/** "Remove … and its stems from this device?" */
@Composable
fun ConfirmRemove(model: AppModel, song: Song, done: (removed: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { done(false) },
        text = { Text("Remove “${song.title}” and its stems from this device?") },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { model.removeDeviceSong(song) }
                done(true)
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { done(false) }) { Text("Cancel") } },
    )
}

/** A row swiped from the end shows Remove; letting go asks first (the row springs back). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemovableRow(remove: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        onDismiss = {
            remove()
            scope.launch { state.reset() }
        },
        backgroundContent = {
            // only while swiping (it would show at the row's edges otherwise)
            if (state.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) { Icon(Icons.Outlined.Delete, contentDescription = "Remove", tint = MaterialTheme.colorScheme.onErrorContainer) }
        },
    ) { content() }
}

/**
 * Signed in: the email, the libraries (this device, then the person's churches, one at a time, never mixed), Storage,
 * Sign Out. Signed out: Sign In to a Church, Storage.
 */
@Composable
private fun AccountMenu(model: AppModel, switchChurch: () -> Unit, openStorage: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (appearance) AppearanceSheet { appearance = false }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.AccountCircle, contentDescription = "Account") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val account = model.account
            if (account != null) {
                Text(account.email, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                if (!model.onDevice) {
                    DropdownMenuItem(text = { Text("On This Device") }, leadingIcon = { Icon(Icons.Outlined.PhoneAndroid, null) }, onClick = {
                        open = false
                        scope.launch { model.openDevice() }
                    })
                }
                val church = model.activeChurch
                if (model.onDevice && church != null) {
                    DropdownMenuItem(text = { Text(church.name) }, leadingIcon = { Icon(Icons.Outlined.Church, null) }, onClick = {
                        open = false
                        scope.launch { model.choose(church) }
                    })
                }
                if (model.churches.size > 1 || (model.onDevice && church == null)) {
                    DropdownMenuItem(text = { Text("Switch Church") }, leadingIcon = { Icon(Icons.Outlined.Church, null) }, onClick = {
                        open = false
                        switchChurch()
                    })
                }
                HorizontalDivider()
            } else {
                DropdownMenuItem(text = { Text("Sign In to a Church") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Login, null) }, onClick = {
                    open = false
                    model.problem = null
                    model.showingSignIn = true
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
                        scope.launch { model.signOut() }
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

/** One song in the list: its title, then artist and key; a mark while it is the open song. Long titles wrap. */
@Composable
fun SongRow(song: Song, playing: Boolean, onClick: () -> Unit) {
    val facts = listOfNotNull(song.artist, song.key).joinToString(" · ")
    ListItem(onClick = onClick, supportingContent = if (facts.isEmpty()) null else ({ Text(facts) })) {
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
fun SongPage(model: AppModel, song: Song, serviceShift: Int?, back: () -> Unit) {
    var showingFacts by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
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
            ChartPane(model, chart)
        }
    }
    if (showingFacts) {
        ModalBottomSheet(onDismissRequest = { showingFacts = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text(song.title, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Start)
                song.artist?.let { Fact("Artist", it) }
                song.key?.let { Fact("Key", it) }
                song.bpm?.let { Fact("Tempo", "${formatBpm(it)} bpm") }
                song.meter?.let { Fact("Beats per Bar", "$it") }
                Fact("Stems", if (song.hasStems) "Yes" else "None yet")
                if (song.isOnDevice) {
                    ListItem(
                        onClick = {
                            showingFacts = false
                            removing = true
                        },
                        leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        colors = sheetRowColors(),
                    ) { Text("Remove from This Device", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (removing) ConfirmRemove(model, song) { removed ->
        removing = false
        if (removed) back()
    }
}

@Composable
private fun Fact(label: String, value: String) {
    ListItem(trailingContent = { Text(value, style = MaterialTheme.typography.bodyLarge) }, colors = sheetRowColors()) { Text(label) }
}
