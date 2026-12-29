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
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.formatBpm
import dev.jssoriao.worshiphub.kit.Song
import kotlinx.coroutines.launch

/** The church's songs, with search and pull to refresh. A tap opens the song's page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongsScreen(model: AppModel, open: (Song) -> Unit, openStorage: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var choosingChurch by rememberSaveable { mutableStateOf(false) }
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
                title = { Text(model.activeChurch?.name ?: "Songs", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = { AccountMenu(model, switchChurch = { choosingChurch = true }, openStorage = openStorage) },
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
                    SongRow(song, playing = model.player.song?.id == song.id, onClick = { open(song) })
                }
            }
            when {
                model.songs.isEmpty() && model.loadingSongs -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                model.songs.isEmpty() && model.problem != null -> CantLoad("Songs", model.problem!!) { scope.launch { model.loadSongs() } }
                model.songs.isEmpty() -> Empty("No Songs Yet", icon = Icons.Outlined.MusicNote)
                shown.isEmpty() -> Empty("No Results", "Nothing matches “$words”.", icon = Icons.Outlined.Search)
            }
        }
    }
}

/** The email, Switch Church (when there are several), Storage, Sign Out. */
@Composable
private fun AccountMenu(model: AppModel, switchChurch: () -> Unit, openStorage: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.AccountCircle, contentDescription = "Account") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            model.account?.let {
                Text(it.email, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
            }
            if (model.churches.size > 1) {
                DropdownMenuItem(text = { Text("Switch Church") }, leadingIcon = { Icon(Icons.Outlined.Church, null) }, onClick = {
                    open = false
                    switchChurch()
                })
            }
            DropdownMenuItem(text = { Text("Storage") }, leadingIcon = { Icon(Icons.Outlined.SdStorage, null) }, onClick = {
                open = false
                openStorage()
            })
            DropdownMenuItem(
                text = { Text("Sign Out", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Logout, null, tint = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    scope.launch { model.signOut() }
                },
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
            if (playing) Icon(Icons.Filled.GraphicEq, contentDescription = "Open in the player", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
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
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    ListItem(trailingContent = { Text(value, style = MaterialTheme.typography.bodyLarge) }) { Text(label) }
}
