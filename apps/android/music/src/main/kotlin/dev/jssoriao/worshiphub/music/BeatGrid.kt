package dev.jssoriao.worshiphub.music

/** Beats for the click of a song that has none: a steady grid from a tempo, or one made from taps. Times are milliseconds. */
object BeatGrid {
    const val MIN_BPM = 30.0
    const val MAX_BPM = 300.0
    const val MIN_METER = 2
    const val MAX_METER = 12
    const val MAX_BEATS = 20000
    /** The beat spacing that 300 and 30 bpm allow. */
    const val MIN_STEP_MS = 200L
    const val MAX_STEP_MS = 2000L

    /** The manifest's `music.beats` (ms) and `music.downbeats` (indices into beats). */
    data class Grid(val beats: List<Long>, val downbeats: List<Int>) {
        /** The tempo the grid holds on average, 0.1 bpm steps; null with fewer than two beats. */
        fun bpm(): Double? {
            if (beats.size < 2) return null
            return roundTenth(60000.0 * (beats.size - 1) / (beats.last() - beats.first()))
        }
        /** Throws when the grid is unusable: empty, too long, a beat before 0, times not strictly increasing, bad downbeat indices. */
        fun check() {
            require(beats.isNotEmpty()) { "There are no beats." }
            require(beats.size <= MAX_BEATS) { "Too many beats." }
            require(beats.first() >= 0) { "A beat is before the start." }
            require(beats.zipWithNext().all { (a, b) -> a < b }) { "The beats are not in order." }
            require(downbeats.all { it in beats.indices } && downbeats.zipWithNext().all { (a, b) -> a < b }) { "The bars don't fit the beats." }
        }
    }

    /** Beat i is at `firstMs + round(i * 60000 / bpm)` (no drift), from the first beat up to the song's end. */
    fun steady(bpm: Double, meter: Int, firstMs: Long, durationMs: Long): Grid {
        checkBounds(bpm, meter)
        require(firstMs >= 0) { "The first beat can't be before the start." }
        require(firstMs < durationMs) { "The first beat is after the end of the song." }
        val beats = ArrayList<Long>()
        var i = 0
        while (true) {
            val t = firstMs + Math.round(i * 60000.0 / bpm)
            if (t >= durationMs) break
            require(beats.size < MAX_BEATS) { "Too many beats." }
            beats.add(t)
            i++
        }
        return Grid(beats, beats.indices.filter { it % meter == 0 })
    }

    /** The grid from taps at each beat: the first is a downbeat, then every `meter` taps; kept going to the end of the song. */
    fun fromTaps(tapsMs: List<Long>, meter: Int, durationMs: Long): Grid {
        require(meter in MIN_METER..MAX_METER) { "Beats per bar: $MIN_METER to $MAX_METER." }
        val taps = merged(tapsMs).filter { it in 0 until durationMs }
        require(taps.size >= 2) { "Tap at least twice." }
        val beats = ArrayList(taps)
        val step = median(taps.zipWithNext { a, b -> b - a }.takeLast(4))
        require(step > 0) { "Tap at least twice." }
        require(step >= MIN_STEP_MS && step <= MAX_STEP_MS) { "Tempo: ${MIN_BPM.toInt()} to ${MAX_BPM.toInt()} bpm." }
        var t = taps.last() + step
        while (t < durationMs) {
            require(beats.size < MAX_BEATS) { "Too many beats." }
            beats.add(t)
            t += step
        }
        require(beats.size <= MAX_BEATS) { "Too many beats." }
        return Grid(beats, beats.indices.filter { it % meter == 0 }).also { it.check() }
    }

    /** `{"bpm":92.5,"meter":4,"beats":[...],"downbeats":[...]}`, the shape of a published song's `music`. */
    fun toMusicJson(bpm: Double, meter: Int, grid: Grid): String {
        checkBounds(bpm, meter)
        grid.check()
        return "{\"bpm\":$bpm,\"meter\":$meter,\"beats\":[${grid.beats.joinToString(",")}],\"downbeats\":[${grid.downbeats.joinToString(",")}]}"
    }

    fun checkBounds(bpm: Double, meter: Int) {
        require(bpm in MIN_BPM..MAX_BPM) { "Tempo: ${MIN_BPM.toInt()} to ${MAX_BPM.toInt()} bpm." }
        require(meter in MIN_METER..MAX_METER) { "Beats per bar: $MIN_METER to $MAX_METER." }
    }

    /** Sorted, with a tap closer than 150 ms to the one before it dropped. */
    internal fun merged(tapsMs: List<Long>): List<Long> {
        val out = ArrayList<Long>()
        for (t in tapsMs.sorted()) if (out.isEmpty() || t - out.last() >= TapTempo.MIN_GAP_MS) out.add(t)
        return out
    }

    internal fun median(values: List<Long>): Long {
        val s = values.sorted()
        if (s.isEmpty()) return 0
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    internal fun roundTenth(v: Double) = Math.round(v * 10) / 10.0
}

/** Tempo from the person tapping along. */
object TapTempo {
    const val MIN_GAP_MS = 150L
    const val RESTART_GAP_MS = 2500L
    const val MIN_TAPS = 4

    /**
     * The tempo of the latest run of taps (a gap over 2.5 s starts over; taps closer than 150 ms count once): the median of
     * its last 8 intervals, 30 to 300, to 0.1. Null before 4 taps.
     */
    fun bpm(tapsMs: List<Long>): Double? {
        var run = ArrayList<Long>()
        for (t in tapsMs) {
            val last = run.lastOrNull()
            if (last != null && t - last < MIN_GAP_MS) continue
            if (last != null && t - last > RESTART_GAP_MS) run = ArrayList()
            run.add(t)
        }
        if (run.size < MIN_TAPS) return null
        val median = BeatGrid.median(run.zipWithNext { a, b -> b - a }.takeLast(8))
        if (median <= 0) return null
        return BeatGrid.roundTenth((60000.0 / median).coerceIn(BeatGrid.MIN_BPM, BeatGrid.MAX_BPM))
    }
}
