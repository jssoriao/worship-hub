package dev.jssoriao.worshiphub.audio

/**
 * The mix rules, with no audio in them (the same rules as the web app's apps/web/src/web/lib/mix.ts and the iOS app's
 * Mix.swift). The player turns the result into volumes, and the screen uses it to show what can be heard.
 *
 * A folder can hold one combined stem (the "parent", drums.mp3 in drums/) next to the parts it was split into (kick, snare,
 * ...). The parent is the parts added together, so they never play at the same time:
 * - Parts untouched (none muted, changed in volume or soloed): the parent plays alone.
 * - Any part muted, changed or soloed: the parent goes silent and the parts that can be heard play.
 * - Parent muted: the whole group is silent. The parent's volume scales whichever plays.
 *
 * Parts are not in the first download; if one is needed before it has arrived, the parent keeps playing until it does.
 * Mute always wins, and any solo silences everything that is not soloed.
 */
data class MixState(val muted: Boolean = false, val solo: Boolean = false, /** 0..1 */ val volume: Float = 1f)

/** What the mix rules need to know of a stem. `mix`: the combined stem of its group. */
data class StemLayout(val group: String, val mix: Boolean)

data class Family(val parent: Int, val children: List<Int>)

/** `gains`: the volume of every stem (0 = silent). `need`: parts to download before the mix sounds as asked. `warm`: worth fetching next. */
data class MixResult(val gains: List<Float>, val need: List<Int>, val warm: List<Int>)

object Mix {
    /** Groups with a combined stem and at least one part. Anything else is single stems. */
    fun families(layout: List<StemLayout>): List<Family> {
        val parents = mutableListOf<Pair<String, Int>>()
        layout.forEachIndexed { i, l -> if (l.mix && l.group.isNotEmpty() && parents.none { it.first == l.group }) parents.add(l.group to i) }
        return parents.mapNotNull { (group, parent) ->
            val children = layout.indices.filter { layout[it].group == group && it != parent }
            if (children.isEmpty()) null else Family(parent, children)
        }
    }

    /** Parts are left out of the first download so the song opens fast; they follow right after. */
    fun lazyFlags(layout: List<StemLayout>): List<Boolean> {
        val lazy = MutableList(layout.size) { false }
        for (f in families(layout)) for (c in f.children) lazy[c] = true
        return lazy
    }

    /** `loaded[i]`: stem i can play. */
    fun compute(layout: List<StemLayout>, mix: List<MixState>, loaded: List<Boolean>): MixResult {
        val gains = MutableList(layout.size) { 0f }
        val need = mutableListOf<Int>()
        val warm = mutableListOf<Int>()
        fun state(i: Int) = mix.getOrNull(i)
        fun isLoaded(i: Int) = loaded.getOrNull(i) == true
        val anySolo = mix.any { it.solo }
        val fams = families(layout)
        val grouped = fams.flatMap { listOf(it.parent) + it.children }.toSet()
        for (i in layout.indices) {
            if (i in grouped) continue
            val m = state(i) ?: continue
            if (!m.muted && (!anySolo || m.solo)) gains[i] = m.volume
        }
        for (family in fams) {
            val parent = state(family.parent) ?: continue
            val soloed = family.children.filter { state(it)?.solo == true }
            val groupSolo = parent.solo || soloed.isNotEmpty()
            if (parent.muted || (anySolo && !groupSolo)) continue
            val untouched = soloed.isEmpty() && family.children.all { c -> state(c)?.let { !it.muted && it.volume == 1f } ?: true }
            if (untouched) {
                gains[family.parent] = parent.volume
                continue
            }
            // only parts that can be heard are worth downloading
            val wanted = (soloed.ifEmpty { family.children }).filter { c -> state(c)?.let { !it.muted && it.volume > 0 } ?: false }
            val missing = wanted.filter { !isLoaded(it) }
            if (missing.isNotEmpty()) {
                need.addAll(missing.filter { it !in need })
                // the combined stem keeps going until the parts have arrived
                gains[family.parent] = parent.volume
                continue
            }
            for (c in wanted) gains[c] = (state(c)?.volume ?: 0f) * parent.volume
            // the person is working in this group: its other parts are likely next
            for (c in family.children) if (!isLoaded(c) && c !in wanted && c !in warm) warm.add(c)
        }
        return MixResult(gains, need, warm)
    }
}

/** Key and tempo: ranges, steps and how they read. */
object KeyTempo {
    val KEYS = -6..6
    const val SLOWEST = 0.7
    const val FASTEST = 1.3

    /**
     * One step faster (+1) or slower (-1) from `tempo`: a whole BPM when the song's tempo is known, else 5 %, as on the web.
     * Lands on exactly 1 when it reaches the recording's tempo.
     */
    fun step(tempo: Double, dir: Int, bpm: Double?): Double {
        val b = bpm ?: 0.0
        val next = if (b > 0) (Math.round(b * tempo) + dir) / b else (Math.round(tempo * 20) + dir) / 20.0
        val clamped = next.coerceIn(SLOWEST, FASTEST)
        return if (Math.abs(clamped - 1) < 1e-6 || (b > 0 && Math.round(b * clamped) == Math.round(b))) 1.0 else clamped
    }

    /** "72 bpm", "79 bpm (110 %)", or "110 %" when the song's tempo is not known. */
    fun tempoLabel(tempo: Double, bpm: Double?): String {
        val percent = Math.round(tempo * 100).toInt()
        if (bpm == null || bpm <= 0) return "$percent %"
        val now = Math.round(bpm * tempo)
        return if (percent == 100) "$now bpm" else "$now bpm ($percent %)"
    }

    /** "1:05" */
    fun clock(seconds: Double): String {
        val s = maxOf(0, seconds.toInt())
        return "%d:%02d".format(s / 60, s % 60)
    }
}
