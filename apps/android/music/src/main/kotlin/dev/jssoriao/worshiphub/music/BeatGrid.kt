package dev.jssoriao.worshiphub.music

/** The beats of a song for the click and the bars: a tempo, a time signature and a grid (milliseconds). They come from a beat file ([BeatFile]) or a church song's manifest. */
object BeatGrid {
    const val MIN_BPM = 30.0
    const val MAX_BPM = 300.0

    /** Beats per bar. Songs that got beats from an earlier version of the app have 2 to 12: all inside this range. */
    const val MIN_METER = 1
    const val MAX_METER = 16
    const val MAX_BEATS = 20000

    /** The manifest's `music.beats` (ms) and `music.downbeats` (indices into beats). */
    data class Grid(val beats: List<Long>, val downbeats: List<Int>) {
        /** Throws when the grid is unusable: empty, too long, a beat before 0, times not strictly increasing, bad downbeat indices. */
        fun check() {
            require(beats.isNotEmpty()) { "There are no beats." }
            require(beats.size <= MAX_BEATS) { "Too many beats." }
            require(beats.first() >= 0) { "A beat is before the start." }
            require(beats.zipWithNext().all { (a, b) -> a < b }) { "The beats are not in order." }
            require(downbeats.all { it in beats.indices } && downbeats.zipWithNext().all { (a, b) -> a < b }) { "The bars don't fit the beats." }
        }
    }

    fun checkBounds(bpm: Double, meter: Int) {
        require(bpm in MIN_BPM..MAX_BPM) { "Tempo: ${MIN_BPM.toInt()} to ${MAX_BPM.toInt()} bpm." }
        require(meter in MIN_METER..MAX_METER) { "Beats per bar: $MIN_METER to $MAX_METER." }
    }

    /** The label of a bar of `beatsPerBar` beats: `6/8` and `12/8` count in eighths, the rest in quarters. */
    /** The beat in the bar of every beat (1 starts a bar); beats before the first bar start are the last beats of the bar before it. */
    fun barCounts(beats: List<Long>, downbeats: List<Int>, meter: Int): List<Int> {
        val bars = downbeats.toSet()
        val first = downbeats.minOrNull()
        if (first == null || meter <= 0) return beats.map { 1 }
        var n = 0
        return beats.indices.map { i ->
            if (i < first) {
                (meter - first % meter + i) % meter + 1
            } else {
                n = if (i in bars) 1 else n + 1
                n
            }
        }
    }

    fun meterLabel(beatsPerBar: Int) = when (beatsPerBar) {
        6 -> "6/8"
        12 -> "12/8"
        else -> "$beatsPerBar/4"
    }
}
