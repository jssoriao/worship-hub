package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.ChartText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Title (required), artist and key of a device song. The key comes from a bottom sheet of the 24 keys, or None. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditDetails(model: AppModel, song: Song, note: (String) -> Unit, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(song.title) }
    var artist by remember { mutableStateOf(song.artist.orEmpty()) }
    var key by remember { mutableStateOf(song.key) }
    var pickingKey by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Edit Details") },
        text = {
            Column {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
                ListItem(onClick = { pickingKey = true }, trailingContent = { Text(key ?: "None", color = MaterialTheme.colorScheme.primary) }) { Text("Key") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = {
                    done()
                    scope.launch {
                        try {
                            model.updateDeviceFacts(song, title, artist.ifBlank { null }, key)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            note(e.shownMessage)
                        }
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
    if (pickingKey) {
        ModalBottomSheet(onDismissRequest = { pickingKey = false }) {
            LazyColumn(Modifier.padding(bottom = 24.dp)) {
                item {
                    ListItem(
                        onClick = {
                            key = null
                            pickingKey = false
                        },
                        trailingContent = { if (key == null) Icon(Icons.Filled.Check, contentDescription = "Chosen") },
                    ) { Text("None") }
                }
                items(ChartText.keys) { name ->
                    ListItem(
                        onClick = {
                            key = name
                            pickingKey = false
                        },
                        trailingContent = { if (key == name) Icon(Icons.Filled.Check, contentDescription = "Chosen") },
                    ) { Text(name) }
                }
            }
        }
    }
}
