package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.ui.BrandLockup
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import kotlinx.coroutines.launch

/** The screen for where the app is: starting, signed out, choosing a church, or the songs and services. */
@Composable
fun Root(model: AppModel, firstTab: String?) {
    when (model.phase) {
        AppModel.Phase.Starting -> Surface(Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
        }
        // nobody signed in: this device's songs; signing in to a church is in the account menu
        AppModel.Phase.SignedOut -> MainTabs(model, firstTab)
        AppModel.Phase.ChoosingChurch -> ChurchPicker(model, onDone = null)
        AppModel.Phase.Ready -> MainTabs(model, firstTab)
    }
}

/**
 * The churches the person is in; choosing one makes it the session's church. As the first screen it offers Sign Out; from
 * the account menu (`onDone`) it is a page with a way back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChurchPicker(model: AppModel, onDone: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Churches") },
                actions = {
                    if (onDone != null) {
                        TextButton(onClick = onDone) { Text("Done") }
                    } else {
                        TextButton(onClick = { scope.launch { model.signOut() } }) { Text("Sign Out") }
                    }
                },
            )
        },
    ) { padding ->
        if (model.churches.isEmpty()) {
            Empty("No Churches", "Ask a church admin to add you.", Modifier.padding(padding))
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding)) {
            item { BrandLockup(Modifier.fillMaxWidth().padding(vertical = 20.dp), markHeight = 72.dp, size = 32.sp) }
            items(model.churches, key = { it.id }) { church ->
                ListItem(
                    onClick = {
                        scope.launch {
                            model.requestChoose(church)
                            if (model.problem == null) onDone?.invoke()
                        }
                    },
                    trailingContent = {
                        if (church.id == model.activeChurch?.id) Icon(Icons.Filled.Check, contentDescription = "Current church", tint = WorshipHubTheme.colors.highlight)
                    },
                ) { Text(church.name) }
            }
            model.problem?.let { item { Problem(it, Modifier.padding(16.dp)) } }
        }
    }
}
