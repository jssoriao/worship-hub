package dev.jssoriao.worshiphub.music

/**
 * Chord charts in ChordPro: chords in [brackets] inside the lyrics, `{directives}` for the title, key, sections and the
 * cue that ties a section to the stems. The same reading as the web app (apps/web/src/web/lib/chart.ts), checked against
 * contracts/golden/chords.json.
 *
 * Key changes: the first `{key: ...}` (before any chord, or while the chart has no key) is the chart's key. A later
 * `{key: A}` on its own line is a key change that starts at the next chord, which counts from the new key until the next.
 */
data class ChartSegment(
    val chord: String,
    val text: String,
    /** the key this chord counts from, from the first key change on */
    val key: String? = null,
    /** a key change starts at this chord */
    val change: Boolean? = null,
)

typealias ChartLine = List<ChartSegment>

data class ChartSection(
    val label: String,
    /** seconds into the song, when the section has a cue */
    val t: Double? = null,
    val lines: List<ChartLine> = emptyList(),
)

data class Chart(
    val title: String = "",
    val artist: String = "",
    val key: String = "",
    val sections: List<ChartSection> = emptyList(),
) {
    /** What a line has: chords and words, only chords, or only words. */
    enum class LineKind { ChordsAndWords, Chords, Words }

    /** The section playing at `t` seconds: the last whose cue is at or before it; null before the first. */
    fun activeSection(t: Double): Int? {
        var active: Int? = null
        var best = -1.0
        sections.forEachIndexed { i, s ->
            val cue = s.t
            if (cue != null && cue <= t + 0.05 && cue >= best) {
                best = cue
                active = i
            }
        }
        return active
    }

    companion object {
        private val BLOCK_NAMES = mapOf("sov" to "Verse", "soc" to "Chorus", "sob" to "Bridge", "sot" to "Tab", "sog" to "Grid")
        private val SHORT_STARTS = setOf("sov", "soc", "sob", "sot", "sog")
        private val SHORT_ENDS = setOf("eov", "eoc", "eob", "eot", "eog")
        private val DIRECTIVE = Regex("""\s*\{\s*([A-Za-z_]+)\s*(?::\s*(.*?))?\s*\}\s*""")
        private val BRACKET = Regex("""\[([^\]]*)\]""")
        private val TIME = Regex("""(?:(\d+):)?(\d+(?:\.\d+)?)""")
        private val TRAILING = Regex("""\s+$""")

        fun kind(line: ChartLine): LineKind {
            if (line.none { it.text.isNotBlank() }) return LineKind.Chords
            return if (line.any { it.chord.isNotEmpty() }) LineKind.ChordsAndWords else LineKind.Words
        }

        /** "1:23.5", "83.5" -> seconds; null when it is not a time. */
        fun time(value: String): Double? {
            val m = TIME.matchEntire(value.trim()) ?: return null
            val minutes = m.groups[1]?.value?.toDouble()?.times(60) ?: 0.0
            return minutes + (m.groupValues[2].toDoubleOrNull() ?: 0.0)
        }

        private fun parseLine(raw: String): MutableList<ChartSegment> {
            val line = mutableListOf<ChartSegment>()
            var last = 0
            var chord = ""
            for (m in BRACKET.findAll(raw)) {
                val text = raw.substring(last, m.range.first)
                if (text.isNotEmpty() || chord.isNotEmpty()) line.add(ChartSegment(chord, text))
                chord = m.groupValues[1].trim()
                last = m.range.last + 1
            }
            val tail = raw.substring(last)
            if (tail.isNotEmpty() || chord.isNotEmpty()) line.add(ChartSegment(chord, tail))
            return line
        }

        /**
         * A text with no chord in brackets and no `{directive}` is plain text (lyrics, or chords written above the words):
         * it is shown as it is, in a monospaced face, and never transposed. A bracket counts as a chord only when it reads
         * as a strict chord name, so `[Chorus]` does not.
         */
        fun isPlainText(source: String): Boolean {
            for (raw in source.split('\n')) {
                if (DIRECTIVE.matchEntire(raw.trim()) != null) return false
                for (m in BRACKET.findAll(raw)) if (Chords.looksLikeChord(m.groupValues[1])) return false
            }
            return true
        }
        fun parse(source: String): Chart {
            var title = ""
            var artist = ""
            var key = ""
            val sections = mutableListOf<ChartSection>()
            var inBlock = false
            // key changes: the key chords count from after the first change, and a change waiting for the next chord
            var changed: String? = null
            var pending: String? = null
            var seenChord = false
            // lines are collected per section and attached once at the end (copying the list per line is quadratic)
            val bodies = mutableListOf<MutableList<ChartLine>>()
            fun open(label: String) {
                sections.add(ChartSection(label))
                bodies.add(mutableListOf())
            }
            val text = source.removePrefix("\uFEFF")
            for (raw in text.split(Regex("\r?\n"))) {
                val line = TRAILING.replace(raw, "")
                if (line.trimStart(' ', '\t').startsWith("#")) continue
                val d = DIRECTIVE.matchEntire(line)
                if (d != null) {
                    val name = d.groupValues[1].lowercase()
                    val arg = d.groups[2]?.value ?: ""
                    when {
                        name == "title" || name == "t" -> title = arg
                        name == "artist" -> artist = arg
                        name == "key" -> {
                            if (!seenChord || key.isEmpty()) {
                                key = arg
                            } else {
                                val next = Key.of(arg)
                                if (next != null && Key.of(changed ?: key) != next) pending = next.name
                            }
                        }
                        name == "cue" -> {
                            val t = time(arg)
                            if (t != null) {
                                if (sections.isEmpty()) open("")
                                sections[sections.lastIndex] = sections.last().copy(t = t)
                            }
                        }
                        name.startsWith("start_of_") || name in SHORT_STARTS -> {
                            val kind = if (name.startsWith("start_of_")) name.removePrefix("start_of_") else (BLOCK_NAMES[name] ?: name)
                            open(arg.ifEmpty { kind.replaceFirstChar { it.uppercase() } })
                            inBlock = true
                        }
                        name.startsWith("end_of_") || name in SHORT_ENDS -> inBlock = false
                        (name == "comment" || name == "c") && !inBlock -> open(arg)
                    }
                    continue
                }
                if (line.isBlank()) continue
                if (sections.isEmpty()) open("")
                val parsed = parseLine(line)
                for (i in parsed.indices) {
                    if (parsed[i].chord.isEmpty()) continue
                    seenChord = true
                    pending?.let {
                        changed = it
                        parsed[i] = parsed[i].copy(change = true)
                        pending = null
                    }
                    changed?.let { parsed[i] = parsed[i].copy(key = it) }
                }
                bodies.last().add(parsed.toList())
            }
            return Chart(title, artist, key, sections.mapIndexed { i, s -> s.copy(lines = bodies[i]) })
        }
    }
}
