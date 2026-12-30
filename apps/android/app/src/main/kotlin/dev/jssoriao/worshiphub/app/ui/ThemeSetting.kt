package dev.jssoriao.worshiphub.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.jssoriao.worshiphub.app.ThemePrefs

/** The theme the person chose, as state: changing it redraws the whole app and is kept on the device. */
class ThemeSetting(private val prefs: ThemePrefs) {
    var mode by mutableStateOf(prefs.mode)
        private set

    fun choose(value: ThemeMode) {
        mode = value
        prefs.mode = value
    }
}

val LocalThemeSetting = staticCompositionLocalOf<ThemeSetting> { error("no ThemeSetting") }
