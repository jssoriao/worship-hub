package dev.jssoriao.worshiphub.app.ui

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

private const val TRANSPARENT = 0

/**
 * Edge to edge with the status and navigation bar icons for the theme (light icons on Dark, dark icons on Light), and the
 * window behind Compose in the page colour so nothing flashes white when the screen turns or opens.
 */
fun ComponentActivity.applySystemBars(dark: Boolean) {
    val style = if (dark) SystemBarStyle.dark(TRANSPARENT) else SystemBarStyle.light(TRANSPARENT, TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    window.setBackgroundDrawable(ColorDrawable((if (dark) Palette.dark else Palette.light).background.toInt()))
}
