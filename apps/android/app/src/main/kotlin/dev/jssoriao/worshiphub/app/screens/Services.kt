package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.ServiceText
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.isUnreachable
import dev.jssoriao.worshiphub.kit.Service
import kotlinx.serialization.builtins.ListSerializer
import dev.jssoriao.worshiphub.kit.ServiceEditRules
import dev.jssoriao.worshiphub.kit.ServiceItem
import dev.jssoriao.worshiphub.kit.ServiceSummary
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.WorshipHub
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.Chords
import kotlinx.coroutines.launch

/** The church's services: what is coming, then what has been. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServicesScreen(model: AppModel, open: (String) -> Unit, openStorage: () -> Unit) {
    // the screen's state belongs to one church: another church starts from nothing (never the last church's list)
    key(model.account?.activeChurchId) { ServicesContent(model, open, openStorage) }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServicesContent(model: AppModel, open: (String) -> Unit, openStorage: () -> Unit) {
    var services by remember { mutableStateOf<List<ServiceSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    // a saved list that is empty is still a saved copy (shown as "No Services Yet" with the offline note)
    var hasSavedCopy by remember { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun load() {
        loading = true
        if (!hasSavedCopy) model.savedValue(SUMMARIES, "services")?.let { services = it; hasSavedCopy = true }
        try {
            services = model.fresh(SUMMARIES, "services") { model.api.services() }
            hasSavedCopy = true
            problem = null
            model.reachedServer()
        } catch (_: AppModel.Superseded) {
            // the person moved to another library meanwhile: this answer is not theirs to see
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is ApiError.SignedOut) model.sessionEnded()
            if (e.isUnreachable) model.couldNotReachServer()
            // offline with a saved list: show it, quietly
            problem = if (e.isUnreachable && hasSavedCopy) null else e.shownMessage
        }
        loading = false
    }
    LaunchedEffect(Unit) { load() }
    val today = WorshipHub.today()
    val upcoming = services.filter { it.date >= today }.sortedWith(compareBy({ it.date }, { it.time ?: "" }))
    val past = services.filter { it.date < today }

    Scaffold(contentWindowInsets = WindowInsets(0), topBar = {
        TopAppBar(
            title = { Text(if (model.showingDevice) "On This Device" else model.activeChurch?.name ?: "Services", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            actions = {
                if (model.canPlanServices) {
                    IconButton(onClick = { adding = true }, enabled = !model.offline) { Icon(Icons.Filled.Add, contentDescription = "Add Service") }
                }
                AccountMenu(model, openStorage = openStorage)
            },
        )
    }) { padding ->
        PullToRefreshBox(
            isRefreshing = loading && services.isNotEmpty(),
            onRefresh = { scope.launch { load() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "offline") { OfflineNote(model) }
                item(key = "plan-note") { PlanNote(model) }
                group("Coming Up", upcoming, open)
                group("Earlier", past, open)
            }
            if (services.isEmpty()) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
                    problem != null -> CantLoad("Services", problem!!) { scope.launch { load() } }
                    else -> Empty("No Services Yet", icon = Icons.Outlined.CalendarMonth)
                }
            }
        }
    }
    if (adding && model.canPlanServices) {
        ServiceDetailsSheet(model, null, dismiss = { adding = false }) { made ->
            // the write kept the new list: show it, and open the new service to add its lines
            model.savedValue(SUMMARIES, "services")?.let { services = it; hasSavedCopy = true }
            open(made.id)
        }
    }
}

private fun LazyListScope.group(title: String, services: List<ServiceSummary>, open: (String) -> Unit) {
    if (services.isEmpty()) return
    item(key = "h-$title") { SectionTitle(title) }
    items(services, key = { it.id }) { s ->
        ListItem(
            onClick = { open(s.id) },
            supportingContent = { Text("${ServiceText.whenText(s.date, s.time)} · ${ServiceText.songs(s.songs)}") },
        ) { Text(ServiceText.name(s.title, s.date)) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = WorshipHubTheme.colors.highlight,
    )
}

/** One service: its order (songs in the key it plays them), and who serves. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceScreen(model: AppModel, serviceId: String, back: () -> Unit, openSong: (Song, Int?) -> Unit) {
    var service by remember { mutableStateOf<Service?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    // the service on screen came from the server just now (not a saved copy): only then can its lines be edited
    var fresh by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun load() {
        loading = true
        val name = "service/$serviceId"
        val church = model.scopes.capture()
        if (service == null) service = model.savedValue(Service.serializer(), name)
        try {
            val found = model.api.service(serviceId)
            if (found != null) {
                model.keep(church, Service.serializer(), name, found)
                service = found
                fresh = true
                problem = null
            } else if (model.scopes.isCurrent(church)) {
                service = null
                model.saved.remove(model.savedKey(name, church.churchId))
                problem = "This service was deleted."
            }
        } catch (_: AppModel.Superseded) {
            // the person moved to another library meanwhile
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is ApiError.SignedOut) model.sessionEnded()
            problem = if (e.isUnreachable && service != null) null else e.shownMessage
        }
        loading = false
    }
    LaunchedEffect(serviceId) { load() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(service?.let { ServiceText.name(it.title, it.date) } ?: "Service", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    if (model.canPlanServices && service != null) {
                        Box {
                            TextButton(onClick = { menu = true }, enabled = !model.offline, modifier = Modifier.heightIn(min = 48.dp)) { Text("Edit") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("Details") }, onClick = { menu = false; editing = "details" })
                                DropdownMenuItem(
                                    text = { Text("Order and Who Serves") },
                                    enabled = fresh && service?.let { ServiceEditRules.lines(it) } != null,
                                    onClick = { menu = false; editing = "lines" },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = loading && service != null,
            onRefresh = { scope.launch { load() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            val s = service
            if (s == null) {
                if (problem != null) CantLoad("the Service", problem!!) { scope.launch { load() } }
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
                return@PullToRefreshBox
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "plan-note") { PlanNote(model) }
                item { ListItem(supportingContent = s.notes?.takeIf { it.isNotEmpty() }?.let { { Text(it) } }) { Text(ServiceText.whenText(s.date, s.time)) } }
                item { SectionTitle("Order") }
                items(s.order, key = { it.id }) { item -> OrderLine(model, item, openSong) }
                if (s.assignments.isNotEmpty()) {
                    item { SectionTitle("Who Serves") }
                    items(s.assignments, key = { it.id }) { item ->
                        ListItem(
                            trailingContent = { Text(if (item.people.isEmpty()) "Nobody yet" else item.people.joinToString(", "), style = MaterialTheme.typography.bodyMedium) },
                        ) { Text(item.title) }
                    }
                }
            }
        }
    }
    val current = service
    if (current != null && model.canPlanServices) {
        when (editing) {
            "details" -> ServiceDetailsSheet(model, current, dismiss = { editing = null }) { service = it }
            "lines" -> if (fresh && ServiceEditRules.lines(current) != null) {
                ServiceLinesSheet(model, current, dismiss = { editing = null }) { service = it }
            }
        }
    }
}

@Composable
private fun OrderLine(model: AppModel, item: ServiceItem, openSong: (Song, Int?) -> Unit) {
    val notes: (@Composable () -> Unit)? = if (item.notes.isNullOrEmpty() && item.links.isEmpty()) null else {
        {
            Column {
                item.notes?.takeIf { it.isNotEmpty() }?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                if (item.links.isNotEmpty()) Links(item.links)
            }
        }
    }
    when (item.kind) {
        ServiceItem.Kind.Header -> Text(
            item.title.uppercase(),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ServiceItem.Kind.Song -> {
            val song = model.songs.firstOrNull { it.id == item.songId }.takeIf { !item.archived }
            val key = item.key ?: item.songKey
            val trailing: (@Composable () -> Unit)? = key?.let { { Text(it, fontFamily = FontFamily.Monospace) } }
            if (song != null) {
                ListItem(onClick = { openSong(song, Chords.serviceShift(item.songKey, item.key)) }, supportingContent = notes, trailingContent = trailing) {
                    Text(item.title)
                }
            } else {
                ListItem(supportingContent = notes, trailingContent = trailing) { Text(item.title, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        ServiceItem.Kind.Item, ServiceItem.Kind.Assignment -> ListItem(supportingContent = notes) { Text(item.title) }
    }
}

/** A line's links (a video, the lyrics): each opens in the browser. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Links(links: List<ServiceItem.Link>) {
    val uri = LocalUriHandler.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (link in links) {
            // only web addresses open; anything else is shown, not followed
            val web = link.url.startsWith("https://") || link.url.startsWith("http://")
            AssistChip(
                onClick = {
                    // no browser on the phone: nothing happens
                    if (web) dev.jssoriao.worshiphub.app.audio.quietly { uri.openUri(link.url) }
                },
                enabled = web,
                label = { Text(link.label.ifBlank { link.url.removePrefix("https://").removePrefix("http://").substringBefore('/') }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
    }
}

private val SUMMARIES = ListSerializer(ServiceSummary.serializer())
