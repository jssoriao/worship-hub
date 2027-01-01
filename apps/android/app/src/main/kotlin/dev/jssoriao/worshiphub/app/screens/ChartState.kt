package dev.jssoriao.worshiphub.app.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.app.PlayerModel
import dev.jssoriao.worshiphub.kit.ApiError
import dev.jssoriao.worshiphub.kit.isUnreachable
import dev.jssoriao.worshiphub.kit.Song
import dev.jssoriao.worshiphub.kit.isOnDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.jssoriao.worshiphub.kit.shownMessage
import dev.jssoriao.worshiphub.music.Analysis
import dev.jssoriao.worshiphub.music.Chart
import dev.jssoriao.worshiphub.music.ChordDisplay
import dev.jssoriao.worshiphub.music.Key
import dev.jssoriao.worshiphub.music.SheetBlock
import dev.jssoriao.worshiphub.music.Sheets
import dev.jssoriao.worshiphub.music.rows

/**
 * A song's chart and how it is shown: the files it is drawn from, the key it is played in (shared with the player),
 * letters or numbers, text size, Follow, Scroll or Pages. One per song page.
 */
class ChartState(private val model: AppModel, val song: Song, serviceShift: Int?, tablet: Boolean, val preview: Boolean = false) {
    private val prefs = model.player.prefs
    private val player: PlayerModel get() = model.player

    var chart by mutableStateOf<Chart?>(null)
        private set
    var analysis by mutableStateOf<Analysis?>(null)
        private set
    /** The chart's text when it is plain text (no chords, no directives): shown as is, in a monospaced face, never transposed. */
    var plainText by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(!preview)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    var numbers by mutableStateOf(prefs.numbers)
        private set
    var scale by mutableStateOf(prefs.scale)
        private set
    var follow by mutableStateOf(prefs.follow)
        private set

    /** Pages by default on tablets, Scroll on phones */
    var pages by mutableStateOf(prefs.pages ?: tablet)
        private set

    /** the key when the song is not open in the player: its saved key, else the service's */
    private var localKey by mutableStateOf(prefs.key(song.id).takeIf { it != 0 } ?: serviceShift ?: 0)

    /** a section picked at the side while not following: the scrolling chart goes there */
    var goTo by mutableStateOf<Int?>(null)

    /** this song is the one open in the player and ready */
    val isOpen: Boolean get() = player.song?.id == song.id && player.phase == PlayerModel.Phase.Ready

    /** the key it is shown in: the player's while this song is open in it, so the two always agree */
    val shownKey: Int get() = if (player.song?.id == song.id) player.key else localKey

    /** A preview shows this text's chart, nothing is loaded or saved (the editor's Preview, and a chart file before it is saved). */
    fun showText(text: String) {
        setChart(text.takeIf { it.isNotBlank() })
        analysis = null
    }
    private fun setChart(text: String?) {
        val plain = text != null && Chart.isPlainText(text)
        plainText = if (plain) text else null
        chart = if (text == null || plain) null else Chart.parse(text)
    }

    /** The file the chart is drawn from: the analysis once marked ready, else the ChordPro chart, else whatever the analysis has. */
    val source: Any?
        get() {
            val a = analysis
            val c = chart
            return when {
                a != null && a.chartReady -> a
                c != null -> c
                a != null && (a.hasLyrics || a.chords.isNotEmpty()) -> a
                else -> null
            }
        }

    val chartKey: String
        get() = when (val s = source) {
            is Analysis -> s.key
            is Chart -> s.key.ifEmpty { song.key ?: "" }
            else -> song.key ?: ""
        }

    val display: ChordDisplay get() = ChordDisplay(chartKey, shownKey, numbers = numbers)

    /** The analysis as the sheet shows it: moved to the key it is played in, as numbers when asked. */
    fun shownAnalysis(): Analysis? {
        val a = source as? Analysis ?: return null
        val moved = a.transposed(shownKey)
        return if (numbers && Key.of(a.key) != null) moved.numbered() else moved
    }

    /** The sheet's blocks; built when what it is drawn from changes, never on a playhead tick. */
    fun build(shown: Analysis?): List<SheetBlock> = when (val s = source) {
        is Chart -> Sheets.blocks(s)
        is Analysis -> Sheets.blocks((shown ?: s).rows(Analysis.Level.Simple))
        else -> emptyList()
    }

    /** "G" or "A (+2)" */
    val keyText: String
        get() {
            val name = display.sounding?.name ?: "Key"
            return if (shownKey == 0) name else "$name (${if (shownKey > 0) "+" else ""}$shownKey)"
        }

    fun moveKey(by: Int) {
        val next = (shownKey + by).coerceIn(-6, 6)
        localKey = next
        if (player.song?.id == song.id) player.changeKey(next) else prefs.setKey(song.id, next)
    }

    fun showNumbers(on: Boolean) {
        numbers = on
        prefs.numbers = on
    }

    fun showPages(on: Boolean) {
        pages = on
        prefs.pages = on
    }

    fun toggleFollow() {
        follow = !follow
        prefs.follow = follow
    }

    fun resize(by: Float) {
        scale = (scale * by).coerceIn(MIN_SCALE, MAX_SCALE)
        prefs.scale = scale
    }

    fun normalSize() {
        scale = 1f
        prefs.scale = 1f
    }

    /** A pinch ended at `factor` of the size it started at. */
    fun pinched(factor: Float) = resize(factor)

    /** A section, a line or a row of chords was tapped: the song plays from there (while it is open). */
    fun playFrom(t: Double) {
        if (isOpen) player.seek(t)
    }

    /** The saved copies at once, then the server's answers (nothing new: 304, nothing downloaded). */
    suspend fun load() {
        if (preview) return
        problem = null
        if (song.isOnDevice) {
            // only on this device: its chart (if it has one) is here, nothing to ask a server
            setChart(withContext(Dispatchers.IO) { model.device.chart(song.id) }?.takeIf { it.isNotBlank() })
            // a song that only has a chords file shows its chords until a chart is written (a written chart wins, see [source])
            analysis = withContext(Dispatchers.IO) { model.device.analysisText(song.id) }?.let { Analysis.parse(it) }
            loading = false
            return
        }
        val saved = model.saved
        saved.file(song.id, "analysis.json")?.let { analysis = Analysis.parse(it.decodeToString()) }
        saved.file(song.id, "chart.pro")?.let { setChart(it.decodeToString().takeIf { t -> t.isNotBlank() }) }
        loading = source == null
        var failure: Exception? = null
        try {
            analysis = model.refreshChurchFile(song.id, "analysis.json")?.let { Analysis.parse(it.decodeToString()) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failure = e
        }
        try {
            setChart(model.refreshChurchFile(song.id, "chart.pro")?.decodeToString()?.takeIf { it.isNotBlank() })
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failure = e
        }
        loading = false
        // offline with a saved chart: show it, quietly
        if (failure != null && !(failure.isUnreachable && source != null)) problem = failure.shownMessage
    }


    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 2.5f
    }
}
