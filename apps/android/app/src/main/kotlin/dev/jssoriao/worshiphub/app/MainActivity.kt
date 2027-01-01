package dev.jssoriao.worshiphub.app

import android.content.Intent
import android.net.Uri
import android.os.Build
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
        model.checkImpulse()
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
        val shared = sharedZip(intent)
        if (shared != null) setIntent(Intent())
        val arrived = model.claimShared(shared)
        lifecycleScope.launch {
            model.start()
            model.receiveShared(shared, arrived)
            // back on the screen: check what changed
            repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refresh() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (DebugLaunch.read(this, intent)) return restart()
        model.checkImpulse()
        themeSetting.choose(ThemePrefs(this).mode) // a debug launch may have set the theme
        val shared = sharedZip(intent)
        // handled once: a rotation or a return to the app must not import it again
        if (shared != null) setIntent(Intent())
        // the choice is taken now: a library tapped while the session check runs overtakes this share
        val arrived = model.claimShared(shared)
        lifecycleScope.launch {
            model.start()
            model.receiveShared(shared, arrived)
        }
    }

    /** The zip somebody opened or shared to the app (a content address), or null. The intent's own type and name are not trusted. */
    private fun sharedZip(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> sharedStream(intent)
        else -> null
    }

    /** The shared stream as a Uri; a wrong type or a malformed extra gives null instead of a crash. */
    private fun sharedStream(intent: Intent): Uri? = try {
        @Suppress("DEPRECATION")
        intent.extras?.get(Intent.EXTRA_STREAM) as? Uri
    } catch (_: Exception) {
        null
    }
    /** A debug launch changed the API address: start over so every part uses it. */
    private fun restart() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Process.killProcess(Process.myPid())
    }
}
