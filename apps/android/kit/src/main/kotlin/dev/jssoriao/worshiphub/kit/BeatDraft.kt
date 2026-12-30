package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatGrid
import dev.jssoriao.worshiphub.music.TapTempo

/**
 * The beats being set in the Beats sheet. The song's saved beats are never touched by it: Save writes what [build] gives,
 * Cancel goes back to [saved]. Typing a tempo, tapping a tempo or choosing the first beat makes a steady grid; Tap Along
 * keeps every tap it records (at least [MIN_TAP_ALONG] are needed) and Save builds the grid from them. Changing the
 * tempo, the first beat or the bar drops the taps.
 */
data class BeatDraft(
    val saved: DeviceLibrary.Beats?,
    val durationMs: Long,
    val bpmText: String,
    val meter: Int,
    val firstMs: Long,
    /** playhead times (ms) recorded by Tap Along */
    val taps: List<Long> = emptyList(),
    /** Tap Tempo presses, on the clock (ms) */
    val tempoTaps: List<Long> = emptyList(),
    val tapping: Boolean = false,
    /** the grid after a nudge: it replaces what the tempo, bar and first beat would build, until one of them is changed */
    val nudged: BeatGrid.Grid? = null,
) {
    /** What the draft would write, or why it cannot be written. */
    sealed interface Built {
        data class Ok(val beats: DeviceLibrary.Beats) : Built
        data class No(val why: String?) : Built
    }

    fun typeBpm(text: String) = copy(bpmText = text.filter { it.isDigit() || it == '.' }.take(6), taps = emptyList(), nudged = null)

    fun withMeter(value: Int) = copy(meter = value, taps = emptyList(), nudged = null)

    fun withFirst(ms: Long) = copy(firstMs = ms.coerceAtLeast(0), taps = emptyList(), nudged = null)

    /** Moves every beat by `deltaMs` (negative = earlier); beats that would fall before 0 are dropped. No change when nothing would be left. */
    fun nudge(deltaMs: Long): BeatDraft {
        val base = (build() as? Built.Ok)?.beats ?: return this
        val moved = BeatGrid.nudge(base.grid, deltaMs, durationMs) ?: return this
        return copy(nudged = moved, taps = emptyList(), tapping = false, firstMs = moved.beats.first())
    }

    /** One press of Tap Tempo at `nowMs`: from the third tap the tempo is filled in. */
    fun tapTempo(nowMs: Long): BeatDraft {
        val presses = (tempoTaps + nowMs).takeLast(32)
        val bpm = TapTempo.bpm(presses) ?: return copy(tempoTaps = presses)
        return copy(tempoTaps = presses, bpmText = formatTempo(bpm), taps = emptyList(), nudged = null)
    }

    fun startTapAlong() = copy(tapping = true)

    fun stopTapAlong() = copy(tapping = false)

    /** A tap while Tap Along is on, at the playhead (ms). */
    fun tapAlong(positionMs: Long) = if (tapping) copy(taps = taps + positionMs) else this

    fun clearTaps() = copy(taps = emptyList())

    /** The typed tempo when it is a number inside the bounds. */
    val bpm: Double? get() = bpmText.toDoubleOrNull()?.takeIf { it in BeatGrid.MIN_BPM..BeatGrid.MAX_BPM }

    fun build(): Built {
        // untouched: the saved beats stay as they are (a tap along's timing is kept), whatever the typed numbers would rebuild
        saved?.let { s -> if (taps.isEmpty() && nudged == null && !changesSaved(s)) return Built.Ok(s) }
        if (nudged != null && taps.isEmpty()) {
            val bpm = bpm ?: saved?.bpm ?: return Built.No("Tempo: ${BeatGrid.MIN_BPM.toInt()} to ${BeatGrid.MAX_BPM.toInt()} bpm.")
            return Built.Ok(DeviceLibrary.Beats(bpm, meter, nudged))
        }
        if (taps.isNotEmpty()) {
            if (taps.size < MIN_TAP_ALONG) return Built.No("Tap at least $MIN_TAP_ALONG times.")
            return try {
                val grid = BeatGrid.fromTaps(taps, meter, durationMs)
                val bpm = grid.bpm()?.coerceIn(BeatGrid.MIN_BPM, BeatGrid.MAX_BPM) ?: return Built.No("Tap at least twice.")
                Built.Ok(DeviceLibrary.Beats(bpm, meter, grid))
            } catch (e: IllegalArgumentException) {
                Built.No(e.message)
            }
        }
        val bpm = bpm ?: return Built.No(if (bpmText.isBlank()) null else "Tempo: ${BeatGrid.MIN_BPM.toInt()} to ${BeatGrid.MAX_BPM.toInt()} bpm.")
        return try {
            Built.Ok(DeviceLibrary.Beats(bpm, meter, BeatGrid.steady(bpm, meter, firstMs, durationMs)))
        } catch (e: IllegalArgumentException) {
            Built.No(e.message)
        }
    }

    /** The grid the click plays while editing; null while the draft cannot be built (then the saved grid plays). */
    val preview: BeatGrid.Grid? get() = (build() as? Built.Ok)?.beats?.grid

    private fun changesSaved(s: DeviceLibrary.Beats) = bpm != s.bpm || meter != s.meter || firstMs != (s.grid.beats.firstOrNull() ?: 0L)

    /** Something differs from what is saved (or there is something to save). */
    val dirty: Boolean
        get() {
            if (taps.isNotEmpty() || nudged != null) return true
            val s = saved ?: return bpmText.isNotBlank()
            return changesSaved(s)
        }

    /** What Cancel puts back. */
    fun cancel(): DeviceLibrary.Beats? = saved

    companion object {
        const val MIN_TAP_ALONG = 8

        fun start(saved: DeviceLibrary.Beats?, durationMs: Long) = BeatDraft(
            saved, durationMs,
            bpmText = saved?.let { formatTempo(it.bpm) }.orEmpty(),
            meter = saved?.meter ?: 4,
            firstMs = saved?.grid?.beats?.firstOrNull() ?: 0L,
        )

        /** Cancel pauses only what the sheet itself started. */
        fun pauseOnCancel(wasPlaying: Boolean, playingNow: Boolean) = !wasPlaying && playingNow

        private fun formatTempo(bpm: Double) = if (bpm == Math.floor(bpm)) bpm.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, bpm)
    }
}
