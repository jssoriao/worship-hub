package dev.jssoriao.worshiphub.app

import android.content.Intent
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.jssoriao.worshiphub.app.screens.Root
import dev.jssoriao.worshiphub.app.ui.LocalThemeSetting
import dev.jssoriao.worshiphub.app.ui.ThemeSetting
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import dev.jssoriao.worshiphub.app.ui.applySystemBars
import dev.jssoriao.worshiphub.app.ui.resolvesDark
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var themeSetting: ThemeSetting
    private val model get() = (application as WorshipHubApp).model

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DebugLaunch.read(this, intent)) return restart()
        val setting = ThemeSetting(ThemePrefs(this)).also { themeSetting = it }
        setContent {
            val dark = setting.mode.resolvesDark()
            DisposableEffect(dark) {
                applySystemBars(dark)
                onDispose {}
            }
            CompositionLocalProvider(LocalThemeSetting provides setting) {
                WorshipHubTheme(setting.mode) { Root(model, DebugLaunch.tab(this@MainActivity)) }
            }
        }
        lifecycleScope.launch {
            model.start()
            // back on the screen: check what changed
            repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refresh() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (DebugLaunch.read(this, intent)) return restart()
        themeSetting.choose(ThemePrefs(this).mode) // a debug launch may have set the theme
        lifecycleScope.launch { model.start() }
    }

    /** A debug launch changed the API address: start over so every part uses it. */
    private fun restart() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Process.killProcess(Process.myPid())
    }
}
