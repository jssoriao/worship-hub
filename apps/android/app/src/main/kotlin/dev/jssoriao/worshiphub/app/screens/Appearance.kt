package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.ui.LocalThemeSetting
import dev.jssoriao.worshiphub.app.ui.ThemeMode
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme

/** The theme picker: Dark, Light, System (the web's words and order) as radio rows in a bottom sheet. The app changes at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSheet(dismiss: () -> Unit) {
    val setting = LocalThemeSetting.current
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.padding(bottom = 24.dp).selectableGroup()) {
            Text("Appearance", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            for (mode in ThemeMode.entries) {
                val selected = setting.mode == mode
                ListItem(
                    selected = selected,
                    onClick = { setting.choose(mode) },
                    modifier = Modifier.heightIn(min = 56.dp),
                    colors = sheetRowColors(),
                    leadingContent = {
                        // the focus colour: the gold brand does not reach 3:1 against the Light page
                        RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = WorshipHubTheme.colors.ring))
                    },
                ) { Text(mode.label) }
            }
        }
    }
}
