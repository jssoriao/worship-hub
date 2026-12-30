package dev.jssoriao.worshiphub.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The web tokens that Material's colour roles have no slot for. Read them as `WorshipHubTheme.colors`; everything else
 * comes from `MaterialTheme.colorScheme`. Screens never hold a colour literal.
 */
class WorshipHubColors(
    val dark: Boolean,
    /** the brand as text, a chord, an active icon or a focus line: readable on the page in both themes (gold fails as text on Light) */
    val highlight: Color,
    val ring: Color,
    val brand: Color,
    val brand2: Color,
    val success: Color,
    val warning: Color,
    val solo: Color,
    val soloForeground: Color,
    val accent: Color,
    val mutedForeground: Color,
    val glass: Color,
    val glassEdge: Color,
    val border: Color,
    val track: Color,
    val markTop: Color,
    val markBottom: Color,
    val markStar: Color,
    val markGlow: Color,
    /** the sheet of a chart on a tablet in Pages mode: paper on Light, night on Dark */
    val sheet: Color,
    val sheetForeground: Color,
    val sheetMuted: Color,
    val sheetLine: Color,
    val sheetChord: Color,
) {
    companion object {
        fun of(t: Tokens, dark: Boolean): WorshipHubColors {
            fun c(v: Long) = Color(v)
            return WorshipHubColors(
                dark = dark, highlight = c(t.highlight), ring = c(t.ring), brand = c(t.brand), brand2 = c(t.brand2),
                success = c(t.success), warning = c(t.warning), solo = c(t.solo), soloForeground = c(t.soloForeground),
                accent = c(t.accent), mutedForeground = c(t.mutedForeground), glass = c(t.glass), glassEdge = c(t.glassEdge),
                border = c(t.border), track = c(t.track),
                markTop = c(t.markTop), markBottom = c(t.markBottom), markStar = c(t.markStar), markGlow = c(t.markGlow),
                sheet = c(if (dark) t.night else t.paper), sheetForeground = c(if (dark) t.nightForeground else t.paperForeground),
                sheetMuted = c(if (dark) t.nightMuted else t.paperMuted), sheetLine = c(if (dark) t.nightLine else t.paperLine),
                sheetChord = c(if (dark) t.nightChord else t.highlight),
            )
        }
    }
}
internal val LocalWorshipHubColors = staticCompositionLocalOf { WorshipHubColors.of(Palette.dark, dark = true) }
