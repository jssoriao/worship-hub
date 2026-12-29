package dev.jssoriao.worshiphub.app

import android.content.Intent
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.jssoriao.worshiphub.app.screens.Root
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model get() = (application as WorshipHubApp).model

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DebugLaunch.read(this, intent)) return restart()
        enableEdgeToEdge()
        setContent { WorshipHubTheme { Root(model, DebugLaunch.tab(this)) } }
        lifecycleScope.launch {
            model.start()
            // back on the screen: check what changed
            repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refresh() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (DebugLaunch.read(this, intent)) restart() else lifecycleScope.launch { model.start() }
    }

    /** A debug launch changed the API address: start over so every part uses it. */
    private fun restart() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Process.killProcess(Process.myPid())
    }
}
