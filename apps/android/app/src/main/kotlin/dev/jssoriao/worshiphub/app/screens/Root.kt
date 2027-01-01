package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Church
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.ui.BrandLockup

/** The screen for where the app is: starting, signed out, choosing a church, or the songs and services. */
@Composable
fun Root(model: AppModel, firstTab: String?) {
    // alerts (a removal, a lapse, a session the server ended) show on whatever screen is up
    model.notice?.let { notice ->
        AlertDialog(
            onDismissRequest = model::dismissNotice,
            title = { Text(notice.title) },
            text = { Text(notice.text) },
            confirmButton = { TextButton(onClick = model::dismissNotice) { Text("OK") } },
        )
    }
    if (model.confirmingSignOut) {
        AlertDialog(
            onDismissRequest = model::cancelSignOut,
            title = { Text("Sign Out?") },
            text = { Text(SignOutText.message(model.signOutOffline)) },
            confirmButton = { TextButton(onClick = { model.run { model.confirmSignOut() } }) { Text("Sign Out") } },
            dismissButton = { TextButton(onClick = model::cancelSignOut) { Text("Cancel") } },
        )
    }
    when (model.phase) {
        AppModel.Phase.Starting -> Surface(Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
        }
        // nobody signed in: this device's songs; signing in to a church is in the account menu
        AppModel.Phase.SignedOut -> MainTabs(model, firstTab)
        AppModel.Phase.ChoosingChurch -> if (model.onDevice) MainTabs(model, firstTab) else ChurchPicker(model)
        AppModel.Phase.Ready -> MainTabs(model, firstTab)
    }
}

/**
 * The first screen of a signed-in person with no church chosen yet: On This Device, then the churches they are in, and Sign
 * Out. A choice runs on the model's own scope, because choosing flips the screen and this one leaves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChurchPicker(model: AppModel) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Libraries") },
                actions = { TextButton(onClick = { model.run { model.requestSignOut() } }) { Text("Sign Out") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { BrandLockup(Modifier.fillMaxWidth().padding(vertical = 20.dp), markHeight = 72.dp, size = 32.sp) }
            item {
                ListItem(
                    onClick = { model.run { model.requestOpenDevice() } },
                    leadingContent = { Icon(Icons.Outlined.PhoneAndroid, null) },
                ) { Text("On This Device") }
            }
            items(model.churches, key = { it.id }) { church ->
                ListItem(
                    onClick = { model.run { model.requestChoose(church) } },
                    leadingContent = { Icon(Icons.Outlined.Church, null) },
                    trailingContent = {
                        if (model.switchingTo == church.name) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    },
                ) {
                    Column {
                        Text(church.name)
                        if (model.offline && !model.hasSavedSongs(church.id)) {
                            Text("Nothing saved", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (model.churches.isEmpty()) item { Text("No churches yet. Ask a church admin to add you.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            model.problem?.let { item { Problem(it, Modifier.padding(16.dp)) } }
        }
    }
}

/** What Sign Out says before it acts. Offline, signing in again needs the internet. */
object SignOutText {
    fun message(offline: Boolean): String {
        val base = "Saved church songs are removed from this phone. Songs on This Device stay."
        return if (offline) "$base You're offline: signing in again needs the internet." else base
    }
}
