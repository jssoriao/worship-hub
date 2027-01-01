package dev.jssoriao.worshiphub.app

import dev.jssoriao.worshiphub.kit.ChurchMenu
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import dev.jssoriao.worshiphub.app.ui.ThemeMode
import dev.jssoriao.worshiphub.kit.PendingStore
import dev.jssoriao.worshiphub.kit.SongPrefsRules
import dev.jssoriao.worshiphub.kit.UsableNetwork

/**
 * What this device remembers per song, so the chart and the player agree: the key it is played in (semitones from the
 * recording) and the tempo. And for every chart: Numbers or Letters, Follow, Pages, the text size.
 */
class SongPrefs(context: Context) {
    private val store: SharedPreferences = context.getSharedPreferences("songs", Context.MODE_PRIVATE)

    fun key(songId: String): Int = store.getInt("key.$songId", 0)
    fun setKey(songId: String, semitones: Int) = store.edit { if (semitones == 0) remove("key.$songId") else putInt("key.$songId", semitones) }

    fun tempo(songId: String): Double = store.getFloat("tempo.$songId", 1f).toDouble().takeIf { it > 0 } ?: 1.0
    fun setTempo(songId: String, rate: Double) = store.edit { if (Math.abs(rate - 1) < 1e-6) remove("tempo.$songId") else putFloat("tempo.$songId", rate.toFloat()) }

    var numbers: Boolean
        get() = store.getBoolean("chart.numbers", false)
        set(value) = store.edit { putBoolean("chart.numbers", value) }

    /** Charts follow the song while it plays (on unless turned off). */
    var follow: Boolean
        get() = store.getBoolean("chart.follow", true)
        set(value) = store.edit { putBoolean("chart.follow", value) }

    /** Charts as pages to swipe (tablets unless changed) or one long scroll (phones unless changed); null: not chosen. */
    var pages: Boolean?
        get() = if (store.contains("chart.pages")) store.getBoolean("chart.pages", false) else null
        set(value) = store.edit { if (value == null) remove("chart.pages") else putBoolean("chart.pages", value) }

    /** text size of charts, 1 = normal */
    var scale: Float
        get() = store.getFloat("chart.scale", 1f)
        set(value) = store.edit { putFloat("chart.scale", value) }

    /** Sign-out: what belongs to churches goes; device songs' settings and the chart display settings stay (see [SongPrefsRules]). */
    fun forgetChurch() = store.edit { store.all.keys.filterNot(SongPrefsRules::keepOnSignOut).forEach { remove(it) } }

    /** A song removed from this device: its saved key and tempo go. */
    fun forgetSong(songId: String) = store.edit {
        remove("key.$songId")
        remove("tempo.$songId")
    }
}

/** How stems download: the quality and whether mobile data may be used. */
class OfflinePrefs(context: Context) {
    private val store = context.getSharedPreferences("offline", Context.MODE_PRIVATE)

    enum class Quality(val id: String, val label: String) {
        Auto("auto", "Auto"), Standard("standard", "Standard"), Saver("saver", "Data Saver"), Original("original", "Original")
    }

    var quality: Quality
        get() = Quality.entries.firstOrNull { it.id == store.getString("quality", null) } ?: Quality.Auto
        set(value) = store.edit { putString("quality", value.id) }

    var stemsOnMobileData: Boolean
        get() = store.getBoolean("mobileData", false)
        set(value) = store.edit { putBoolean("mobileData", value) }

    fun forget() = store.edit { clear() }
}

/**
 * The theme setting (Dark, Light, System). A device setting like the web's: sign-out does not clear it, so there is no
 * `forget`.
 */
class ThemePrefs(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var mode: ThemeMode
        get() = ThemeMode.parse(store.getString("theme", null))
        // written at once: a debug launch may restart the process right after
        set(value) = store.edit(commit = true) { putString("theme", value.id) }
}
/**
 * The church the person chose while the server could not be told (its id). Apart from the saved answers, so the cleanup of a
 * church's data cannot drop it by key prefix; sign-out and a lapse clear it.
 */
class PendingPrefs(context: Context) : PendingStore {
    private val store = context.getSharedPreferences("pending", Context.MODE_PRIVATE)
    override fun read(): String? = store.getString("church", null)
    override fun write(churchId: String?) = store.edit(commit = true) { if (churchId == null) remove("church") else putString("church", churchId) }
}
/**
 * The library the person chose last, remembered across launches: true for On This Device. Only a person's own choice is
 * written here; an automatic fallback to the device (no network, no saved church) is not. Sign-out clears it.
 */
class LibraryPrefs(context: Context) {
    private val store = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    var onDevice: Boolean
        get() = store.getBoolean("onDevice", false)
        set(value) = store.edit { putBoolean("onDevice", value) }
    /** The churches opened last, newest first; forgotten with the rest at sign-out. */
    var recentChurches: List<String>
        get() = store.getString("recent", "").orEmpty().split(',').filter { it.isNotEmpty() }
        set(value) = store.edit { putString("recent", value.joinToString(",")) }
    fun opened(churchId: String) { recentChurches = ChurchMenu.remember(recentChurches, churchId) }
    fun forget() = store.edit { clear() }
}
/** The network now: whether there is one and whether it costs (mobile data, a hotspot, Data Saver). */
class Connection(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    val online: Boolean
        get() = manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    val metered: Boolean get() = manager.isActiveNetworkMetered
    private fun usable(c: NetworkCapabilities?) =
        c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    /**
     * Calls `onBecameUsable` when the default network turns usable (it reaches the internet and the system has checked that it
     * does): the network came back, or a captive portal was cleared. Close the result to stop.
     */
    fun watch(onBecameUsable: () -> Unit): AutoCloseable {
        var was = usable(manager.getNetworkCapabilities(manager.activeNetwork))
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val now = usable(capabilities)
                val fire = UsableNetwork.becameUsable(was, now)
                was = now
                if (fire) onBecameUsable()
            }
            override fun onLost(network: Network) {
                was = false
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            return AutoCloseable {}
        }
        return AutoCloseable { runCatching { manager.unregisterNetworkCallback(callback) } }
    }
}
