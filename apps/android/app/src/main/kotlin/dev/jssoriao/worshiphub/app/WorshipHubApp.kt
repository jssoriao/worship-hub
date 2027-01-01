package dev.jssoriao.worshiphub.app

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import dev.jssoriao.worshiphub.BuildConfig
import dev.jssoriao.worshiphub.app.ui.ThemeMode
import dev.jssoriao.worshiphub.kit.WorshipHub

/** Holds the one [AppModel] for the whole app. */
class WorshipHubApp : Application() {
    lateinit var model: AppModel
        private set

    override fun onCreate() {
        super.onCreate()
        val tokens = KeystoreTokenStore(this)
        model = AppModel(WorshipHub(DebugLaunch.apiUrl(this), tokens, pending = PendingPrefs(this)), this)
    }
}

/**
 * Testing against the local Worker, in the debug and minified builds only (release builds ignore all of this):
 *
 *     adb shell am start -n dev.jssoriao.worshiphub.debug/dev.jssoriao.worshiphub.app.MainActivity \
 *       --es apiUrl http://10.0.2.2:8787 --es token <set-auth-token from POST /api/auth/dev/sign-in> --es tab services
 *
 * `apiUrl` is remembered until another is given (`--es apiUrl ""` goes back to the live site); `token` signs in with that
 * session; `tab` (songs, services) picks the first tab. For this launch only: `practice <song id or "first">` opens that
 * song in the player (`sheet 0` keeps the sheet closed), `seek <seconds>` starts there, `autoplay 1` plays once it is ready,
 * `import <path>` imports a zip or a folder of stems (inside the app's own folders) as a device song.
 * `theme dark|light|system` sets the theme setting (kept, like choosing it in the account menu).
 */
object DebugLaunch {
    private const val PREFS = "debug"

    fun apiUrl(context: Context): String {
        if (!BuildConfig.DEV_TOOLS) return BuildConfig.API_URL
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("apiUrl", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.API_URL
    }

    /** Reads the extras; true when the API address changed (the app must start again to use it). */
    fun read(context: Context, intent: Intent?): Boolean {
        if (!BuildConfig.DEV_TOOLS || intent == null) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        intent.getStringExtra("tab")?.let { prefs.edit { putString("tab", it) } }
        practice = intent.getStringExtra("practice")
        sheet = intent.getStringExtra("sheet") != "0"
        seek = intent.getStringExtra("seek")?.toDoubleOrNull()
        autoplay = intent.getStringExtra("autoplay") == "1"
        intent.getStringExtra("theme")?.let { ThemePrefs(context).mode = ThemeMode.parse(it) }
        importPath = intent.getStringExtra("import")
        checkSeek = intent.getStringExtra("checkseek") == "1"
        impulsePath = intent.getStringExtra("impulse")
        intent.getStringExtra("token")?.takeIf { it.isNotBlank() }?.let { KeystoreTokenStore(context).save(it) }
        val url = intent.getStringExtra("apiUrl") ?: return false
        val before = prefs.getString("apiUrl", "")
        prefs.edit(commit = true) { putString("apiUrl", url.trimEnd('/')) }
        return before != url.trimEnd('/')
    }

    /** this launch's `practice`, `sheet`, `seek`, `autoplay` (taken once) */
    var practice: String? = null
    var sheet = true
    var seek: Double? = null
    var autoplay = false

    /** `import <path>`: imports that zip file or folder (a path the app can read) as a device song once the device list shows */
    var importPath: String? = null

    /** `impulse <folder>`: logs where the impulse in `impulse.wav` and `impulse.m4a` of that folder lands (the two must agree within 2 frames) */
    var impulsePath: String? = null
    /** `checkseek 1`: logs how exactly each stem seeks (a straight decode against a seeked one) */
    var checkSeek = false

    fun tab(context: Context): String? = if (BuildConfig.DEV_TOOLS) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tab", null) else null
}
