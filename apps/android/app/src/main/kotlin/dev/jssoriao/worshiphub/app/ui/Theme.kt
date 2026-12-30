package dev.jssoriao.worshiphub.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

/** Whether [mode] draws dark now (System follows the phone). */
@Composable
fun ThemeMode.resolvesDark(): Boolean = isDark(isSystemInDarkTheme())

/**
 * Material 3 with the web's palette (navy and gold in Dark, parchment in Light; `Palette.kt`), tonal and mostly solid
 * surfaces. The wallpaper accent is not used on purpose: both themes are one shared brand. Church colours come later.
 */
@Composable
fun WorshipHubTheme(mode: ThemeMode = ThemeMode.default, content: @Composable () -> Unit) {
    val dark = mode.resolvesDark()
    val scheme = remember(dark) { schemeOf(dark) }
    val colors = remember(dark) { WorshipHubColors.of(if (dark) Palette.dark else Palette.light, dark) }
    CompositionLocalProvider(LocalWorshipHubColors provides colors) { MaterialTheme(colorScheme = scheme, content = content) }
}

/** The tokens that are not Material roles, as `WorshipHubTheme.colors`. */
object WorshipHubTheme {
    val colors: WorshipHubColors
        @Composable get() = LocalWorshipHubColors.current
}

internal fun rolesOf(dark: Boolean): Roles = if (dark) Roles.of(Palette.dark, Palette.light, true) else Roles.of(Palette.light, Palette.dark, false)

private fun schemeOf(dark: Boolean): ColorScheme {
    val r = rolesOf(dark)
    fun c(v: Long) = Color(v)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c(r.primary), onPrimary = c(r.onPrimary), primaryContainer = c(r.primaryContainer), onPrimaryContainer = c(r.onPrimaryContainer),
        inversePrimary = c(r.inversePrimary),
        secondary = c(r.secondary), onSecondary = c(r.onSecondary), secondaryContainer = c(r.secondaryContainer), onSecondaryContainer = c(r.onSecondaryContainer),
        tertiary = c(r.tertiary), onTertiary = c(r.onTertiary), tertiaryContainer = c(r.tertiaryContainer), onTertiaryContainer = c(r.onTertiaryContainer),
        background = c(r.background), onBackground = c(r.onBackground), surface = c(r.surface), onSurface = c(r.onSurface),
        surfaceVariant = c(r.surfaceVariant), onSurfaceVariant = c(r.onSurfaceVariant), surfaceTint = c(r.surfaceTint),
        inverseSurface = c(r.inverseSurface), inverseOnSurface = c(r.inverseOnSurface),
        error = c(r.error), onError = c(r.onError), errorContainer = c(r.errorContainer), onErrorContainer = c(r.onErrorContainer),
        outline = c(r.outline), outlineVariant = c(r.outlineVariant), scrim = c(r.scrim),
        surfaceBright = c(r.surfaceBright), surfaceDim = c(r.surfaceDim), surfaceContainer = c(r.surfaceContainer),
        surfaceContainerHigh = c(r.surfaceContainerHigh), surfaceContainerHighest = c(r.surfaceContainerHighest),
        surfaceContainerLow = c(r.surfaceContainerLow), surfaceContainerLowest = c(r.surfaceContainerLowest),
    )
}
