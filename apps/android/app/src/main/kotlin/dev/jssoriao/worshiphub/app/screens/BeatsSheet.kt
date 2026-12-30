package dev.jssoriao.worshiphub.app.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.PlayerModel
import dev.jssoriao.worshiphub.app.formatBpm
import dev.jssoriao.worshiphub.kit.BeatDraft
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.BeatGrid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** The saved beats as the About sheet shows them: "Off" or "92 bpm · 4/4". */
fun beatsSummary(song: Song): String {
    val bpm = song.bpm ?: return "Off"
    val meter = song.meter ?: return "${formatBpm(bpm)} bpm"
    return "${formatBpm(bpm)} bpm · ${BeatGrid.meterLabel(meter)}"
}

/**
 * Sets the click and bars of a device song: a tempo typed or tapped, where the first beat is, or Tap Along with the
 * song playing. Nothing is saved until Save; Cancel puts the saved click and beats back and pauses only what this sheet
 * started. Opens the song in the player (the dock, not the full player) so there is a playhead.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BeatsSheet(model: AppModel, song: Song, done: () -> Unit) {
    val player = model.player
    val scope = rememberCoroutineScope()
    val here = player.song?.id == song.id
    val ready = here && player.phase == PlayerModel.Phase.Ready
    var draft by remember { mutableStateOf<BeatDraft?>(null) }
    val wasPlaying = remember { here && player.isPlaying }
    val wasClick = remember { player.clickOn }
    var asking by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(song.id) { if (!here) player.open(song) }
    LaunchedEffect(ready) {
        if (ready && draft == null) {
            val beats = withContext(Dispatchers.IO) { model.device.beats(song.id) }
            draft = BeatDraft.start(beats, (player.duration * 1000).roundToLong())
        }
    }
    // Preview: the song plays with the draft's beats as the click; when it stops, the saved beats and the click are put back
    var previewing by remember { mutableStateOf(false) }
    var previewHeard by remember { mutableStateOf(false) }
    fun endPreview() {
        if (!previewing) return
        previewing = false
        previewHeard = false
        player.previewBeats(null)
        player.setClick(wasClick)
    }
    val preview = draft?.preview
    // the draft changes while previewing: the click follows it
    LaunchedEffect(preview, previewing) { if (previewing) player.previewBeats(preview) }
    LaunchedEffect(player.isPlaying, previewing) {
        if (previewing) {
            if (player.isPlaying) previewHeard = true else if (previewHeard) endPreview()
        }
    }
    fun cancel() {
        endPreview()
        if (BeatDraft.pauseOnCancel(wasPlaying, player.isPlaying)) player.pause()
        done()
    }
    fun finish(run: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                run()
                done()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                note = e.shownMessage
                asking = false
                busy = false
            }
        }
    }
    fun save() {
        endPreview()
        val built = (draft?.build() as? BeatDraft.Built.Ok)?.beats ?: return
        finish { model.saveBeats(song, built.bpm, built.meter, built.grid) }
    }

    ModalBottomSheet(sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), onDismissRequest = { if (!busy) { if (draft?.dirty == true) asking = true else cancel() } }) {
        val d = draft
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Beats", style = MaterialTheme.typography.titleLarge)
            if (d == null) {
                Text(if (here && player.phase is PlayerModel.Phase.Loading) "Loading…" else "Opening the song…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = ::cancel, Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                return@Column
            }
            val needsReset = player.key != 0 || player.tempo != 1.0
            Transport(player)
            if (needsReset) {
                Text("Key or tempo is changed.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(onClick = { player.resetKeyAndTempo() }, Modifier.heightIn(min = 48.dp)) { Text("Reset Key and Tempo") }
            }
            OutlinedTextField(
                value = d.bpmText,
                onValueChange = { draft = d.typeBpm(it) },
                label = { Text("Tempo (bpm)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            // the tap tools measure the song as recorded: key and tempo must be as it is
            TapPad("Tap Tempo", enabled = !needsReset, Modifier.fillMaxWidth().heightIn(min = 64.dp)) { nanos -> draft = d.tapTempo(nanos / 1_000_000) }
            Text("Time Signature", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (m in (BeatGrid.METERS + d.meter).distinct().sorted()) {
                    val on = m == d.meter
                    val pick = { draft = d.withMeter(m) }
                    val label = BeatGrid.meterLabel(m)
                    val mod = Modifier.widthIn(min = 72.dp).heightIn(min = 48.dp).semantics {
                        selected = on
                        contentDescription = "$label time signature"
                    }
                    if (on) Button(onClick = pick, modifier = mod) { Text(label) }
                    else OutlinedButton(onClick = pick, modifier = mod) { Text(label) }
                }
            }
            Text("First Beat  ${clock(d.nudged?.beats?.firstOrNull() ?: d.firstMs)}", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { draft = d.withFirst((player.playhead() * 1000).roundToLong()) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Use Playhead") }
                OutlinedButton(onClick = { draft = d.withFirst(0) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Song Start") }
            }
            // nudge: every beat moves; one that would fall before the start is dropped
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { draft = d.nudge(-NUDGE_MS) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Earlier") }
                OutlinedButton(onClick = { draft = d.nudge(NUDGE_MS) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Later") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Tap Along", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Switch(
                    checked = d.tapping,
                    enabled = !needsReset,
                    onCheckedChange = {
                        draft = if (it) d.startTapAlong() else d.stopTapAlong()
                        if (it && !player.isPlaying) player.play()
                    },
                )
            }
            if (d.tapping || d.taps.isNotEmpty()) {
                if (d.tapping) {
                    // the position that was heard when the finger came down: output latency taken off
                    TapPad("Tap", enabled = !needsReset, Modifier.fillMaxWidth().heightIn(min = 72.dp)) { nanos ->
                        draft = d.tapAlong((player.heardPlayhead(nanos) * 1000).roundToLong())
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (d.taps.size >= BeatDraft.MIN_TAP_ALONG) "${d.taps.size} taps" else "${d.taps.size} of ${BeatDraft.MIN_TAP_ALONG} taps",
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = { draft = d.clearTaps() }, Modifier.heightIn(min = 48.dp), enabled = d.taps.isNotEmpty()) { Text("Clear Taps") }
                }
            }
            val built = d.build()
            (built as? BeatDraft.Built.No)?.why?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            note?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(
                onClick = {
                    if (previewing) {
                        endPreview()
                        player.pause()
                    } else {
                        previewing = true
                        previewHeard = false
                        player.previewBeats(preview)
                        player.setClick(true)
                        if (!player.isPlaying) player.play()
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !busy && !needsReset && built is BeatDraft.Built.Ok,
            ) { Text(if (previewing) "Stop Preview" else "Preview") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = ::cancel, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !busy) { Text("Cancel") }
                Button(onClick = ::save, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !busy && built is BeatDraft.Built.Ok && d.dirty) { Text("Save") }
            }
            if (d.saved != null) {
                TextButton(onClick = { clearing = true }, Modifier.heightIn(min = 48.dp), enabled = !busy) {
                    Text("Clear Beats", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Save your changes?") },
            text = (draft?.build() as? BeatDraft.Built.No)?.why?.let { { Text("$it Save isn't possible yet.") } },
            confirmButton = { TextButton(onClick = ::save, enabled = !busy && draft?.build() is BeatDraft.Built.Ok) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        asking = false
                        cancel()
                    }) { Text("Don't Save") }
                    TextButton(onClick = { asking = false }) { Text("Cancel") }
                }
            },
        )
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Clear Beats?") },
            text = { Text("The click and bars of ${song.title} go away.") },
            confirmButton = {
                TextButton(onClick = {
                    clearing = false
                    finish { model.clearBeats(song) }
                }) { Text("Clear Beats") }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        )
    }
}

/** Play or pause, back 5 s, the time, and the click. */
@Composable
private fun Transport(player: PlayerModel) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = { player.togglePlay() }) {
            Icon(if (player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (player.isPlaying) "Pause" else "Play")
        }
        IconButton(onClick = { player.skip(-5.0) }) { Icon(Icons.Outlined.Replay5, contentDescription = "Back 5 Seconds") }
        Text(clock((player.position * 1000).roundToLong()), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = { player.toggleClick() }) {
            Icon(if (player.clickOn) Icons.Outlined.Timer else Icons.Outlined.TimerOff, contentDescription = if (player.clickOn) "Click On" else "Click Off")
        }
    }
}

private fun clock(ms: Long): String {
    val tenths = ms / 100
    return "%d:%02d.%d".format(tenths / 600, tenths / 10 % 60, tenths % 10)
}
private const val NUDGE_MS = 10L
/**
 * A big button that reports when the finger came down, on the `System.nanoTime` clock (the touch event's own time, not the
 * time the click was handled), so the tap can be placed where the sound was heard. A click from accessibility gives "now".
 */
@Composable
private fun TapPad(label: String, enabled: Boolean, modifier: Modifier, onTap: (nanos: Long) -> Unit) {
    val colors = ButtonDefaults.buttonColors()
    val latest by androidx.compose.runtime.rememberUpdatedState(onTap)
    Box(
        modifier
            .clip(ButtonDefaults.shape)
            .background(if (enabled) colors.containerColor else colors.disabledContainerColor)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
                onClick(label) {
                    if (enabled) latest(System.nanoTime())
                    enabled
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown()
                        // pointer times are `uptimeMillis` (CLOCK_MONOTONIC), the same clock as `System.nanoTime` on Android
                        latest(down.uptimeMillis * 1_000_000)
                        waitForUpOrCancellation()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (enabled) colors.contentColor else colors.disabledContentColor, style = MaterialTheme.typography.labelLarge) }
}
