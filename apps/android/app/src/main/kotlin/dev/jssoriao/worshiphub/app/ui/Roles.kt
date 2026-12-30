package dev.jssoriao.worshiphub.app.ui

/**
 * Which token fills each Material colour role (plain ARGB, so the tests can check the pairs). [other] is the other
 * theme's tokens, used for the inverse colours. `Theme.kt` turns this into a Material colour scheme.
 */
data class Roles(
    val primary: Long, val onPrimary: Long, val primaryContainer: Long, val onPrimaryContainer: Long,
    val secondary: Long, val onSecondary: Long, val secondaryContainer: Long, val onSecondaryContainer: Long,
    val tertiary: Long, val onTertiary: Long, val tertiaryContainer: Long, val onTertiaryContainer: Long,
    val error: Long, val onError: Long, val errorContainer: Long, val onErrorContainer: Long,
    val background: Long, val onBackground: Long, val surface: Long, val onSurface: Long,
    val surfaceVariant: Long, val onSurfaceVariant: Long, val surfaceTint: Long,
    val surfaceDim: Long, val surfaceBright: Long,
    val surfaceContainerLowest: Long, val surfaceContainerLow: Long, val surfaceContainer: Long,
    val surfaceContainerHigh: Long, val surfaceContainerHighest: Long,
    val outline: Long, val outlineVariant: Long, val scrim: Long,
    val inverseSurface: Long, val inverseOnSurface: Long, val inversePrimary: Long,
) {
    companion object {
        fun of(t: Tokens, other: Tokens, dark: Boolean) = Roles(
            primary = t.brand, onPrimary = t.brandForeground,
            primaryContainer = t.accent, onPrimaryContainer = t.accentForeground,
            // the nav bar's pill and tonal chips sit on `accent`
            secondary = t.accent2, onSecondary = if (dark) t.brandForeground else t.card,
            secondaryContainer = t.accent, onSecondaryContainer = t.foreground,
            tertiary = t.highlight, onTertiary = t.background,
            tertiaryContainer = t.accent, onTertiaryContainer = t.foreground,
            error = t.destructive, onError = t.destructiveForeground,
            errorContainer = Contrast.blend(t.destructive, 0.16, t.background), onErrorContainer = t.destructive,
            background = t.background, onBackground = t.foreground, surface = t.background, onSurface = t.foreground,
            surfaceVariant = t.secondary, onSurfaceVariant = t.mutedForeground, surfaceTint = t.brand,
            surfaceDim = t.background, surfaceBright = t.card,
            surfaceContainerLowest = t.background, surfaceContainerLow = t.card, surfaceContainer = t.card,
            surfaceContainerHigh = t.secondary, surfaceContainerHighest = t.secondary,
            outline = t.mutedForeground, outlineVariant = Contrast.over(t.border, t.background), scrim = t.scrim,
            inverseSurface = t.foreground, inverseOnSurface = t.background, inversePrimary = other.highlight,
        )
    }
}
