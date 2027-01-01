package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import kotlinx.coroutines.launch

enum class Tab { Songs, Services }

/** The active item: the brand as readable text and icon (`highlight`) on the pill (`secondaryContainer`). */
@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = WorshipHubTheme.colors.highlight,
    selectedTextColor = WorshipHubTheme.colors.highlight,
)

/**
 * Songs and Services in a bottom navigation bar; the open song docked above it on every screen. This device's songs have
 * no services (they belong to a church), so then there is only the song list and no bar.
 */
@Composable
fun MainTabs(model: AppModel, firstTab: String?) {
    var tab by rememberSaveable { mutableStateOf(if (firstTab == "services") Tab.Services else Tab.Songs) }
    val songsNav = rememberNavController()
    val servicesNav = rememberNavController()
    val device = model.showingDevice
    // the other library's pages are not this one's: a church switch pops them too
    val scope = rememberCoroutineScope()
    val seen = remember { arrayOf<Any?>(device to model.account?.activeChurchId) }
    LaunchedEffect(device, model.account?.activeChurchId, model.editing) {
        // an open editor keeps its screen (a session that ended must not throw the text away); the pages go when it closes
        if (model.editing) return@LaunchedEffect
        val now = device to model.account?.activeChurchId
        if (seen[0] == now) return@LaunchedEffect
        seen[0] = now
        if (device && tab != Tab.Songs) tab = Tab.Songs
        songsNav.popBackStack("songs", inclusive = false)
        servicesNav.popBackStack("services", inclusive = false)
    }

    Scaffold(
        // each screen's top bar keeps clear of the status bar itself
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            // with no navigation bar, the dock keeps clear of the system's own bar
            Column(if (device) Modifier.navigationBarsPadding() else Modifier) {
                if (model.player.song != null && !model.editing) NowPlayingBar(model)
                if (!device && !model.editing) NavigationBar {
                    NavigationBarItem(
                        selected = tab == Tab.Songs,
                        onClick = { if (tab == Tab.Songs) songsNav.popBackStack("songs", inclusive = false) else tab = Tab.Songs },
                        icon = { Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null) },
                        label = { Text("Songs") },
                        colors = navColors(),
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Services,
                        onClick = { if (tab == Tab.Services) servicesNav.popBackStack("services", inclusive = false) else tab = Tab.Services },
                        icon = { Icon(Icons.Outlined.CalendarMonth, contentDescription = null) },
                        label = { Text("Services") },
                        colors = navColors(),
                    )
                }
            }
        },
    ) { padding ->
        val inner = Modifier.padding(padding)
        when (if (device && !model.editing) Tab.Songs else tab) {
            Tab.Songs -> NavHost(songsNav, startDestination = "songs", modifier = inner) {
                composable("songs") { SongsScreen(model, open = { songsNav.navigate("song/${it.id}") }, openStorage = { songsNav.navigate("storage") }) }
                composable("storage") { StorageScreen(model, back = { songsNav.popBackStack() }) }
                composable("song/{id}") { entry -> SongRoute(model, entry.arguments?.getString("id"), null, songsNav) }
                composable("edit/{id}") { entry -> EditorRoute(model, entry.arguments?.getString("id"), songsNav) }
            }
            Tab.Services -> NavHost(servicesNav, startDestination = "services", modifier = inner) {
                composable("services") { ServicesScreen(model, open = { servicesNav.navigate("service/$it") }, openStorage = { servicesNav.navigate("storage") }) }
                composable("storage") { StorageScreen(model, back = { servicesNav.popBackStack() }) }
                composable("service/{id}") { entry ->
                    ServiceScreen(model, entry.arguments?.getString("id") ?: "", back = { servicesNav.popBackStack() }) { song, shift ->
                        servicesNav.navigate("song/${song.id}?shift=${shift ?: ""}")
                    }
                }
                composable("song/{id}?shift={shift}") { entry ->
                    SongRoute(model, entry.arguments?.getString("id"), entry.arguments?.getString("shift")?.toIntOrNull(), servicesNav)
                }
                composable("edit/{id}") { entry -> EditorRoute(model, entry.arguments?.getString("id"), servicesNav) }
            }
        }
    }

    if (model.showingPlayer && model.player.song != null && !model.editing) {
        PlayerSheet(model, showChart = {
            val song = model.player.song ?: return@PlayerSheet
            scope.launch {
                model.requestEditorExit {
                    model.showingPlayer = false
                    tab = Tab.Songs
                    songsNav.navigate("song/${song.id}") { launchSingleTop = true }
                }
            }
        })
    }

    // the import sheet and the name question are the app's, not one screen's: a shared zip can arrive anywhere
    StemImporter(model, model.importState)
    model.switchQuestion?.let { title ->
        AlertDialog(
            onDismissRequest = { model.cancelSwitch() },
            title = { Text(if (title.isEmpty()) "Stop playing?" else "Stop playing “$title”?") },
            // the switch is taken in this button's own action and run on the model's scope: neither the dialog leaving nor its dismissal can cancel it
            confirmButton = { TextButton(onClick = { model.takePendingSwitch()?.let { model.run(it) } }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { model.cancelSwitch() }) { Text("Cancel") } },
        )
    }
    if (model.showingSignIn) SignInScreen(model, cancel = {
        model.showingSignIn = false
        model.problem = null
    })
}

@Composable
private fun SongRoute(model: AppModel, id: String?, serviceShift: Int?, nav: NavHostController) {
    val song = model.songs.firstOrNull { it.id == id }
    if (song == null) {
        Empty("Song Not Found")
        return
    }
    SongPage(model, song, serviceShift, back = { nav.popBackStack() }, edit = { nav.navigate("edit/${song.id}") })
}

/** The chart editor. Keeps the song it was opened for: if the session ends or the list changes under it, the text stays. */
@Composable
private fun EditorRoute(model: AppModel, id: String?, nav: NavHostController) {
    val kept = remember(id) { arrayOfNulls<dev.jssoriao.worshiphub.kit.Song>(1) }
    model.songs.firstOrNull { it.id == id }?.let { kept[0] = it }
    val song = kept[0]
    if (song == null) {
        Empty("Song Not Found")
        return
    }
    if (!model.mayEdit(song)) {
        Empty("Can't Edit This Song", "Songs of a church are read-only in the app.")
        return
    }
    ChartEditor(model, song, close = { nav.popBackStack() })
}
