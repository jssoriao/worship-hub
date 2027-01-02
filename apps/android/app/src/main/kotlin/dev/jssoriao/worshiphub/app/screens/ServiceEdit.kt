package dev.jssoriao.worshiphub.app.screens
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.ServiceText
import dev.jssoriao.worshiphub.kit.Service
import dev.jssoriao.worshiphub.kit.ServiceDetails
import dev.jssoriao.worshiphub.kit.ServiceEditRules
import dev.jssoriao.worshiphub.kit.ServiceItem
import dev.jssoriao.worshiphub.kit.ServiceLine
import dev.jssoriao.worshiphub.kit.ServiceLinePerson
import dev.jssoriao.worshiphub.kit.ServicePerson
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.kit.shownMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.LocalDate
/*
 * Planning services (editors and up): Add Service, Edit Details, and the order and who serves, edited in one draft and saved in one go.
 * The same rules and words as the iOS app (`ServiceEditRules`); the sheets live at screen level and keep their draft over a rotation.
 * A write runs on the app's own scope (`AppModel.writeService`), so it finishes even when the sheet is gone.
 */
/** The note next to a disabled edit control while the phone has no connection. */
@Composable
fun PlanNote(model: AppModel, modifier: Modifier = Modifier) {
    if (model.canPlanServices && model.offline) {
        Text(
            "You're offline.",
            modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
private val LINES = ListSerializer(ServiceLine.serializer())
private val LinesSaver = Saver<List<ServiceLine>, String>(save = { Json.encodeToString(LINES, it) }, restore = { Json.decodeFromString(LINES, it) })
private fun toDate(text: String): LocalDate = runCatching { LocalDate.parse(text) }.getOrDefault(LocalDate.now())
/** Add a service, or change a service's details (date, time, title, notes). `service` null adds one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceDetailsSheet(model: AppModel, service: Service?, dismiss: () -> Unit, saved: (Service) -> Unit) {
    val start = remember { service?.let(::ServiceDetails) ?: ServiceDetails(WorshipHub.today(), null, "", "") }
    var date by rememberSaveable { mutableStateOf(start.date) }
    var time by rememberSaveable { mutableStateOf(start.time) }
    var title by rememberSaveable { mutableStateOf(start.title) }
    var notes by rememberSaveable { mutableStateOf(start.notes) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val edited = ServiceDetails(date, time, title, notes)
    val dirty = service != null && !ServiceEditRules.patch(service, edited).isEmpty
    fun save() {
        if (saving) return
        ServiceEditRules.problem(edited)?.let { problem = it; return }
        problem = null
        val write = if (service != null) {
            val patch = ServiceEditRules.patch(service, edited)
            model.writeService { it.updateService(service.id, patch) }
        } else {
            model.writeService { it.createService(edited) }
        }
        saving = true
        scope.launch {
            try {
                val result = write.await()
                val found = result.service
                if (found == null) {
                    problem = "This service was deleted."
                } else {
                    dismiss()
                    if (result.current) saved(found)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.shownMessage
            } finally {
                saving = false
            }
        }
    }
    fun leave() {
        if (saving) return
        if (dirty) asking = true else dismiss()
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || (!dirty && !saving) })
    ModalBottomSheet(onDismissRequest = { leave() }, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { leave() }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                Text(
                    if (service == null) "Add Service" else "Edit Details",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                TextButton(onClick = { save() }, enabled = (service == null || dirty) && !saving && !model.offline, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (saving) "Saving…" else "Save")
                }
            }
            // offline the edit stays open, Save greyed, until the network is back
            PlanNote(model)
            OutlinedButton(onClick = { pickingDate = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Date: ${ServiceText.whenText(date, null)}") }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickingTime = true }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(time?.let { "Time: $it" } ?: "Add Time") }
                if (time != null) TextButton(onClick = { time = null }, Modifier.heightIn(min = 48.dp)) { Text("No Time") }
            }
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Title") }, singleLine = true)
            OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Notes") }, minLines = 2, maxLines = 6)
            problem?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    if (pickingDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = toDate(date).toEpochDay() * 86_400_000L)
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { date = LocalDate.ofEpochDay(Math.floorDiv(it, 86_400_000L)).toString() }
                    pickingDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
    if (pickingTime) {
        val parts = (time ?: "09:00").split(":")
        val state = rememberTimePickerState(parts.getOrNull(0)?.toIntOrNull() ?: 9, parts.getOrNull(1)?.toIntOrNull() ?: 0, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state) } },
            confirmButton = {
                TextButton(onClick = {
                    time = "%02d:%02d".format(state.hour, state.minute)
                    pickingTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("Cancel") } },
        )
    }
    if (asking) SaveQuestion(saving = saving, offline = model.offline, onSave = { asking = false; save() }, onDiscard = { asking = false; dismiss() }, onCancel = { asking = false })
}
/** "Save your changes?" Each button does its own thing in its own handler. */
@Composable
private fun SaveQuestion(saving: Boolean, offline: Boolean, onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Save your changes?") },
        text = if (offline) { { Text("You're offline.") } } else null,
        confirmButton = { TextButton(onClick = onSave, enabled = !saving && !offline) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDiscard, enabled = !saving) { Text("Don't Save") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
    )
}
/** The order of a service (songs, items, headers) and who serves, edited together and saved in one go. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServiceLinesSheet(model: AppModel, service: Service, dismiss: () -> Unit, saved: (Service) -> Unit) {
    val initial = remember(service) { ServiceEditRules.lines(service).orEmpty() }
    var lines by rememberSaveable(stateSaver = LinesSaver) { mutableStateOf(initial) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var newTitle by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf<List<ServicePerson>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val dirty = lines != initial
    // who can be picked: members of the church by name (online only; a typed name works without)
    LaunchedEffect(Unit) {
        people = try {
            model.api.servicePeople()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }
    fun save() {
        if (saving) return
        ServiceEditRules.problem(lines)?.let { problem = it; return }
        problem = null
        val draft = lines
        val write = model.writeService { it.saveServiceItems(service.id, draft) }
        saving = true
        scope.launch {
            try {
                val result = write.await()
                val found = result.service
                if (found == null) {
                    problem = "This service was deleted."
                } else {
                    dismiss()
                    if (result.current) saved(found)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                problem = e.shownMessage
            } finally {
                saving = false
            }
        }
    }
    fun leave() {
        if (saving) return
        if (dirty) asking = true else dismiss()
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || (!dirty && !saving) })
    ModalBottomSheet(onDismissRequest = { leave() }, sheetState = sheet) {
        Column(Modifier.fillMaxHeight(0.92f).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { leave() }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                Text("Edit Service", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(onClick = { save() }, enabled = dirty && !saving && !model.offline, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (saving) "Saving…" else "Save") }
            }
            PlanNote(model)
            problem?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f)) {
                item(key = "h-order") { SectionLabel("Order") }
                items(lines.filter { it.kind != ServiceItem.Kind.Assignment }, key = { it.id }) { line ->
                    LineRow(line, { editing = line.id }, { lines = ServiceEditRules.move(lines, line.id, -1) }, { lines = ServiceEditRules.move(lines, line.id, 1) })
                }
                item(key = "add-order") {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { menu = true }, Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) { Text("Add to Order") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Song") }, onClick = { menu = false; picking = true })
                            DropdownMenuItem(text = { Text("Item") }, onClick = { menu = false; newTitle = ""; adding = ServiceItem.Kind.Item.name })
                            DropdownMenuItem(text = { Text("Header") }, onClick = { menu = false; newTitle = ""; adding = ServiceItem.Kind.Header.name })
                        }
                    }
                }
                item(key = "h-serves") { SectionLabel("Who Serves") }
                items(lines.filter { it.kind == ServiceItem.Kind.Assignment }, key = { it.id }) { line ->
                    LineRow(line, { editing = line.id }, { lines = ServiceEditRules.move(lines, line.id, -1) }, { lines = ServiceEditRules.move(lines, line.id, 1) })
                }
                item(key = "add-serves") {
                    TextButton(
                        onClick = { newTitle = ""; adding = ServiceItem.Kind.Assignment.name },
                        Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp),
                    ) { Text("Add Assignment") }
                }
            }
        }
    }
    if (picking) {
        SongPickerSheet(model, used = lines.mapNotNull { it.songId }.toSet(), dismiss = { picking = false }) { song ->
            lines = ServiceEditRules.adding(ServiceEditRules.newLine(ServiceItem.Kind.Song, song = song), lines)
        }
    }
    adding?.let { kindName ->
        val kind = ServiceItem.Kind.valueOf(kindName)
        AlertDialog(
            onDismissRequest = { adding = null },
            title = { Text(if (kind == ServiceItem.Kind.Assignment) "New Assignment" else if (kind == ServiceItem.Kind.Header) "New Header" else "New Item") },
            text = { OutlinedTextField(newTitle, { newTitle = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val title = newTitle.trim()
                    adding = null
                    if (title.isNotEmpty()) {
                        val line = ServiceEditRules.newLine(kind, title = title)
                        lines = ServiceEditRules.adding(line, lines)
                        if (kind == ServiceItem.Kind.Assignment) editing = line.id
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { adding = null }) { Text("Cancel") } },
        )
    }
    editing?.let { id ->
        val line = lines.firstOrNull { it.id == id }
        if (line == null) editing = null
        else LineEditSheet(
            line = line,
            assignmentNames = lines.filter { it.kind == ServiceItem.Kind.Assignment }.map { it.title },
            people = people,
            change = { changed -> lines = lines.map { if (it.id == id) changed else it } },
            remove = { editing = null; lines = ServiceEditRules.remove(lines, id) },
            dismiss = { editing = null },
        )
    }
    if (asking) SaveQuestion(saving = saving, offline = model.offline, onSave = { asking = false; save() }, onDiscard = { asking = false; dismiss() }, onCancel = { asking = false })
}
@Composable
private fun SectionLabel(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
@Composable
private fun LineRow(line: ServiceLine, edit: () -> Unit, up: () -> Unit, down: () -> Unit) {
    val detail = when (line.kind) {
        ServiceItem.Kind.Song -> listOfNotNull(line.key.ifEmpty { line.songKey }, line.notes.ifEmpty { null }).joinToString(" · ")
        ServiceItem.Kind.Assignment -> if (line.people.isEmpty()) "Nobody yet" else line.people.joinToString(", ") { it.name }
        ServiceItem.Kind.Item -> line.notes
        ServiceItem.Kind.Header -> ""
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(onClick = edit).heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp), verticalArrangement = Arrangement.Center) {
            Text(
                line.title.ifEmpty { "Untitled" },
                style = if (line.kind == ServiceItem.Kind.Header) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
                fontWeight = if (line.kind == ServiceItem.Kind.Header) FontWeight.SemiBold else null,
                color = if (line.archived) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = up, Modifier.size(48.dp)) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move Up") }
        IconButton(onClick = down, Modifier.size(48.dp)) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move Down") }
    }
}
/** Pick a song of the church for the order. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongPickerSheet(model: AppModel, used: Set<String>, dismiss: () -> Unit, pick: (dev.jssoriao.worshiphub.kit.Song) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val text = search.trim()
    val songs = model.songs.filter { !it.isOnDevice }.filter { text.isEmpty() || it.title.contains(text, ignoreCase = true) || (it.artist ?: "").contains(text, ignoreCase = true) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f).navigationBarsPadding()) {
            Text("Add Song", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Search") }, singleLine = true)
            LazyColumn(Modifier.weight(1f)) {
                items(songs, key = { it.id }) { song ->
                    ListItem(
                        onClick = { pick(song); dismiss() },
                        supportingContent = song.artist?.let { { Text(it) } },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (song.id in used) Icon(Icons.Filled.Check, contentDescription = "Already in the order")
                                song.key?.let { Text(it, fontFamily = FontFamily.Monospace) }
                            }
                        },
                    ) { Text(song.title) }
                }
            }
        }
    }
}
/** One line: its name (a song's is the song's), key, notes, and for an assignment who serves. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LineEditSheet(
    line: ServiceLine,
    assignmentNames: List<String>,
    people: List<ServicePerson>,
    change: (ServiceLine) -> Unit,
    remove: () -> Unit,
    dismiss: () -> Unit,
) {
    var guest by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f).verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (line.kind) {
                        ServiceItem.Kind.Assignment -> "Assignment"
                        ServiceItem.Kind.Song -> "Song"
                        ServiceItem.Kind.Header -> "Header"
                        ServiceItem.Kind.Item -> "Item"
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = dismiss, Modifier.heightIn(min = 48.dp)) { Text("Done") }
            }
            if (line.kind != ServiceItem.Kind.Song || line.songId == null) {
                OutlinedTextField(line.title, { change(line.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            } else {
                Text(line.title, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
            }
            if (line.kind == ServiceItem.Kind.Song) {
                OutlinedTextField(
                    line.key,
                    { change(line.copy(key = it)) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(line.songKey?.let { "Key ($it)" } ?: "Key") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                )
            }
            if (line.kind != ServiceItem.Kind.Header) {
                OutlinedTextField(line.notes, { change(line.copy(notes = it)) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Notes") }, minLines = 1, maxLines = 6)
            }
            if (line.kind == ServiceItem.Kind.Assignment) {
                val suggestions = ServiceEditRules.suggestions(assignmentNames)
                if (suggestions.isNotEmpty()) {
                    Text("Places", Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in suggestions) AssistChip(onClick = { change(line.copy(title = name)) }, label = { Text(name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Text(
                    "People ${line.people.size} of ${ServiceEditRules.PEOPLE_MAX}",
                    Modifier.padding(top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                line.people.forEachIndexed { index, person ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(person.name, Modifier.weight(1f))
                        IconButton(onClick = { change(line.copy(people = line.people.filterIndexed { i, _ -> i != index })) }, Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = "Remove ${person.name}")
                        }
                    }
                }
                if (line.people.size < ServiceEditRules.PEOPLE_MAX) {
                    Box {
                        TextButton(onClick = { menu = true }, enabled = people.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Add Member") }
                        DropdownMenu(menu, { menu = false }) {
                            for (member in people.filter { m -> line.people.none { it.userId == m.id } }) {
                                DropdownMenuItem(
                                    text = { Text(member.name) },
                                    onClick = {
                                        menu = false
                                        change(line.copy(people = ServiceEditRules.adding(ServiceLinePerson(member.id, member.name), line.people)))
                                    },
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(guest, { guest = it }, Modifier.weight(1f), label = { Text("Someone else") }, singleLine = true)
                        Button(
                            onClick = {
                                change(line.copy(people = ServiceEditRules.adding(ServiceLinePerson(null, guest), line.people)))
                                guest = ""
                            },
                            enabled = guest.isNotBlank(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Add") }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp))
            TextButton(onClick = remove, Modifier.heightIn(min = 48.dp)) { Text("Remove", color = MaterialTheme.colorScheme.error) }
        }
    }
}
