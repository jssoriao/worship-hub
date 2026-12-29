package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.jssoriao.worshiphub.app.AppModel

enum class Tab { Songs, Services }

/** Songs and Services in a bottom navigation bar; the open song docked above it on every screen. */
@Composable
fun MainTabs(model: AppModel, firstTab: String?) {
    var tab by rememberSaveable { mutableStateOf(if (firstTab == "services") Tab.Services else Tab.Songs) }
    val songsNav = rememberNavController()
    val servicesNav = rememberNavController()

    Scaffold(
        // each screen's top bar keeps clear of the status bar itself
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            Column {
                if (model.player.song != null) NowPlayingBar(model)
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == Tab.Songs,
                        onClick = { if (tab == Tab.Songs) songsNav.popBackStack("songs", inclusive = false) else tab = Tab.Songs },
                        icon = { Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null) },
                        label = { Text("Songs") },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Services,
                        onClick = { if (tab == Tab.Services) servicesNav.popBackStack("services", inclusive = false) else tab = Tab.Services },
                        icon = { Icon(Icons.Outlined.CalendarMonth, contentDescription = null) },
                        label = { Text("Services") },
                    )
                }
            }
        },
    ) { padding ->
        val inner = Modifier.padding(padding)
        when (tab) {
            Tab.Songs -> NavHost(songsNav, startDestination = "songs", modifier = inner) {
                composable("songs") { SongsScreen(model, open = { songsNav.navigate("song/${it.id}") }, openStorage = { songsNav.navigate("storage") }) }
                composable("storage") { StorageScreen(model, back = { songsNav.popBackStack() }) }
                composable("song/{id}") { entry -> SongRoute(model, entry.arguments?.getString("id"), null, songsNav) }
            }
            Tab.Services -> NavHost(servicesNav, startDestination = "services", modifier = inner) {
                composable("services") { ServicesScreen(model, open = { servicesNav.navigate("service/$it") }) }
                composable("service/{id}") { entry ->
                    ServiceScreen(model, entry.arguments?.getString("id") ?: "", back = { servicesNav.popBackStack() }) { song, shift ->
                        servicesNav.navigate("song/${song.id}?shift=${shift ?: ""}")
                    }
                }
                composable("song/{id}?shift={shift}") { entry ->
                    SongRoute(model, entry.arguments?.getString("id"), entry.arguments?.getString("shift")?.toIntOrNull(), servicesNav)
                }
            }
        }
    }

    if (model.showingPlayer && model.player.song != null) {
        PlayerSheet(model, showChart = {
            val song = model.player.song ?: return@PlayerSheet
            model.showingPlayer = false
            tab = Tab.Songs
            songsNav.navigate("song/${song.id}") { launchSingleTop = true }
        })
    }
}

@Composable
private fun SongRoute(model: AppModel, id: String?, serviceShift: Int?, nav: NavHostController) {
    val song = model.songs.firstOrNull { it.id == id }
    if (song == null) {
        Empty("Song Not Found")
        return
    }
    SongPage(model, song, serviceShift, back = { nav.popBackStack() })
}
