package dev.jssoriao.worshiphub.app.ui

/** The theme setting, the same words and order as the web: Dark (the default), Light, System. Kept on the device. */
enum class ThemeMode(val id: String, val label: String) {
    Dark("dark", "Dark"), Light("light", "Light"), System("system", "System");

    /** Dark or light for this setting and the system's current scheme. */
    fun isDark(systemIsDark: Boolean): Boolean = when (this) {
        Dark -> true
        Light -> false
        System -> systemIsDark
    }

    companion object {
        val default = Dark
        /** Anything unknown (or nothing saved) gives Dark, like the web's `parseMode`. */
        fun parse(value: String?): ThemeMode = entries.firstOrNull { it.id == value } ?: default
    }
}
