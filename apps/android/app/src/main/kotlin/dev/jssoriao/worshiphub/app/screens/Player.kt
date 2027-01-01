package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.app.PlayerModel
import dev.jssoriao.worshiphub.audio.KeyTempo
import dev.jssoriao.worshiphub.audio.MixState
import kotlinx.coroutines.launch
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme

/**
 * The open song, docked above the tab bar: its name, its key and tempo (or the download), back 5 s and play / pause. A tap
 * opens the full player.
 */
@Composable
fun NowPlayingBar(model: AppModel) {
    val player = model.player
    val song = player.song ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "Open the player") { model.showingPlayer = true }.padding(vertical = 8.dp)) {
                Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(player.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            when (player.phase) {
                PlayerModel.Phase.Ready -> {
                    IconButton(onClick = { player.skip(-5.0) }) { Icon(Icons.Outlined.Replay5, contentDescription = "Back 5 seconds") }
                    IconButton(onClick = { player.togglePlay() }) {
                        Icon(if (player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (player.isPlaying) "Pause" else "Play")
                    }
                }
                is PlayerModel.Phase.Loading -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = fillColor()) }
                else -> {}
            }
        }
    }
}

/**
 * The full player, a sheet over any screen: the open song's transport and its stems, with key, tempo and click within reach
 * of the thumb. Its toolbar: close, the name, Chart (to the song's page) and More. The system Back closes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheet(model: AppModel, showChart: () -> Unit) {
    val player = model.player
    val song = player.song ?: return
    val state = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    fun hide() = scope.launch { state.hide() }.invokeOnCompletion { model.showingPlayer = false }

    ModalBottomSheet(onDismissRequest = { model.showingPlayer = false }, sheetState = state, dragHandle = null) {
        Column(Modifier.fillMaxHeight(0.94f).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { hide() }) { Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Close") }
                Text(song.title, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                IconButton(onClick = showChart) { Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = "Chart") }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text("Back to the Original Key and Tempo") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Undo, null) }, onClick = {
                            more = false
                            player.resetKeyAndTempo()
                        })
                        DropdownMenuItem(text = { Text("Reset the Mix") }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = {
                            more = false
                            player.resetMix()
                        })
                        if (!song.isOnDevice) {
                            DropdownMenuItem(text = { Text("Refresh Song") }, enabled = !model.offline, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = {
                                more = false
                                scope.launch { note = model.refreshSong(song) }
                            })
                        }
                        DropdownMenuItem(
                            text = { Text("Close the Song", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Outlined.Close, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                more = false
                                model.showingPlayer = false
                                player.dismiss()
                            },
                        )
                    }
                }
            }
            note?.let { Note(it) { note = null } }
            when (val phase = player.phase) {
                PlayerModel.Phase.Idle, is PlayerModel.Phase.Loading -> Loading(phase)
                is PlayerModel.Phase.AskingMobileData -> AskMobileData(player, phase.bytes)
                is PlayerModel.Phase.Failed -> Empty(if (phase.notDownloaded) "Not Downloaded" else "Can't Open the Song", phase.message, retry = {
                    player.close()
                    player.open(song)
                })
                PlayerModel.Phase.Ready -> {
                    Transport(player)
                    LazyColumn(Modifier.weight(1f)) {
                        itemsIndexed(player.stems, key = { _, s -> s.id }) { i, _ -> StemControl(player, i) }
                    }
                    Settings(player)
                }
            }
        }
    }
}

/** A short note under the toolbar ("Updated", "You're offline."); a tap hides it. */
@Composable
fun Note(text: String, dismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).clickable(onClick = dismiss),
    ) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Loading(phase: PlayerModel.Phase) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        if (phase is PlayerModel.Phase.Loading && phase.of > 0) {
            LinearProgressIndicator(progress = { phase.done.toFloat() / phase.of }, modifier = Modifier.width(240.dp), color = fillColor())
            Text("Downloading stems ${phase.done} of ${phase.of}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            CircularProgressIndicator(color = fillColor())
        }
    }
}

@Composable
private fun AskMobileData(player: PlayerModel, bytes: Long?) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.SignalCellularAlt, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Download on Mobile Data?", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        bytes?.let { Text("About ${sizeText(it)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Button(onClick = { player.answerMobileData(true) }, modifier = Modifier.widthIn(min = 200.dp)) { Text("Download") }
        OutlinedButton(onClick = { player.answerMobileData(true, always = true) }, modifier = Modifier.widthIn(min = 200.dp)) { Text("Always Download") }
        TextButton(onClick = { player.answerMobileData(false) }) { Text("Not Now") }
    }
}

/** "140 MB" */
fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    else -> "${maxOf(1, bytes / 1_000)} KB"
}

/** The position slider, the times, back 5 s / play-pause / forward 5 s. Only this part follows the playhead. */
@Composable
private fun Transport(player: PlayerModel) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val position = dragging?.toDouble() ?: player.position
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        ValueSlider(
            value = position.toFloat().coerceIn(0f, maxOf(player.duration.toFloat(), 1f)),
            change = { dragging = it },
            range = 0f..maxOf(player.duration.toFloat(), 1f),
            modifier = Modifier.semantics { contentDescription = "Position" },
            // the song seeks once, when the finger lets go
            done = {
                dragging?.let { player.seek(it.toDouble()) }
                dragging = null
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(KeyTempo.clock(position), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f))
            Text("-" + KeyTempo.clock(maxOf(0.0, player.duration - position)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { player.skip(-5.0) }) { Icon(Icons.Outlined.Replay5, contentDescription = "Back 5 seconds") }
            FilledIconButton(onClick = { player.togglePlay() }, modifier = Modifier.size(64.dp)) {
                Icon(if (player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (player.isPlaying) "Pause" else "Play", Modifier.size(36.dp))
            }
            IconButton(onClick = { player.skip(5.0) }) { Icon(Icons.Outlined.Forward5, contentDescription = "Forward 5 seconds") }
        }
    }
}

/** One stem: its name, its volume, mute and solo. A part of a combined stem is set in under it. */
@Composable
private fun StemControl(player: PlayerModel, i: Int) {
    val stem = player.stems[i]
    val state = player.mix.getOrNull(i) ?: MixState()
    val heard = (player.gains.getOrNull(i) ?: 0f) > 0f
    val waiting = player.loaded.getOrNull(i) == false
    val isPart = !stem.mix && stem.group.isNotEmpty() && player.stems.any { it.mix && it.group == stem.group }
    Row(Modifier.fillMaxWidth().padding(start = if (isPart) 32.dp else 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(if (isPart) 96.dp else 112.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stem.name,
                Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (heard) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (waiting) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = fillColor())
        }
        ValueSlider(state.volume, { player.setVolume(i, it) }, Modifier.weight(1f).semantics { contentDescription = "${stem.name} volume" })
        // on: Mute is the destructive colour, Solo the solo colour (as on the web); off: the accent with muted text
        MixToggle("M", state.muted, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError, "Mute ${stem.name}") { player.toggleMute(i) }
        MixToggle("S", state.solo, WorshipHubTheme.colors.solo, WorshipHubTheme.colors.soloForeground, "Solo ${stem.name}") { player.toggleSolo(i) }
    }
}

@Composable
private fun MixToggle(letter: String, on: Boolean, fill: Color, onFill: Color, label: String, toggle: () -> Unit) {
    Box(
        Modifier.size(48.dp).padding(4.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) fill else WorshipHubTheme.colors.accent)
            .clickable(onClick = toggle)
            .semantics {
                contentDescription = label
                selected = on
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, fontWeight = FontWeight.Bold, color = if (on) onFill else WorshipHubTheme.colors.mutedForeground)
    }
}

/** Key, tempo and click, at the bottom within reach of the thumb. */
@Composable
private fun Settings(player: PlayerModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Stepper(player.keyLabel ?: "Key ${if (player.key > 0) "+" else ""}${player.key}", "Key", { player.stepKey(-1) }, { player.stepKey(1) })
            Box(Modifier.weight(1f))
            Stepper(player.tempoLabel, "Tempo", { player.stepTempo(-1) }, { player.stepTempo(1) })
            // the click needs beats: a song without them (church or device) has no click button
            if (player.hasBeats) {
                Box(Modifier.weight(1f))
                IconToggleButton(
                    checked = player.clickOn,
                    onCheckedChange = { player.toggleClick() },
                    modifier = Modifier.semantics { stateDescription = if (player.clickOn) "On" else "Off" },
                ) {
                    Icon(if (player.clickOn) Icons.Outlined.Timer else Icons.Outlined.TimerOff, contentDescription = "Click")
                }
            }
        }
    }
}

/** − value + : one step down or up. The value reads as one line, however long. */
@Composable
private fun Stepper(value: String, name: String, down: () -> Unit, up: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = down) { Icon(Icons.Outlined.Remove, contentDescription = "$name down") }
        Text(value, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.semantics { contentDescription = "$name $value" })
        IconButton(onClick = up) { Icon(Icons.Outlined.Add, contentDescription = "$name up") }
    }
}
