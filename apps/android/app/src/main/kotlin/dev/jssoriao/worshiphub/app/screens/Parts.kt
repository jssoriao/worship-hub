package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.remember
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** An empty screen: what is missing, and maybe why and a way to try again. */
@Composable
fun Empty(
    title: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    retry: (() -> Unit)? = null,
    retryLabel: String = "Try Again",
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon?.let { Icon(it, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        retry?.let { OutlinedButton(onClick = it) { Text(retryLabel) } }
    }
}

/** "Can't Load …" with the reason and Try Again. */
@Composable
fun CantLoad(what: String, problem: String, modifier: Modifier = Modifier, retry: () -> Unit) =
    Empty("Can't Load $what", problem, modifier, Icons.Outlined.WifiOff, retry)

/** A slider for a value that also changes from elsewhere (the playhead, a reset). `done`: the finger let go. */
@Composable
fun ValueSlider(
    value: Float,
    change: (Float) -> Unit,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    done: (() -> Unit)? = null,
) {
    val state = remember(range) { SliderState(value, 0, range) }
    state.value = value
    Slider(state, onValueChange = change, onValueChangeFinished = done, modifier = modifier)
}
