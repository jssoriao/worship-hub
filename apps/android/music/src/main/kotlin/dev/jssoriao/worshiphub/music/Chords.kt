package dev.jssoriao.worshiphub.music

/**
 * Chord names: transposing, and Nashville numbers counted from a key. The same rules as the web app
 * (apps/web/src/web/lib/chords.ts); contracts/golden/chords.json holds what the web answers, and the tests check this
 * against it.
 *
 *     Chords.transpose("E/G#", 2, flats = false) -> "F#/A#"
 *     Chords.number("E/G#", Key.of("A")!!)        -> "5/7"
 */
data class Key(val tonic: Int, val minor: Boolean) {
    /** Whether the key is written with flats. */
    val flat: Boolean
        get() {
            val mode = if (minor) "m" else ""
            return (Chords.SHARPS[tonic] + mode) in Chords.FLAT_KEYS || (Chords.FLATS[tonic] + mode) in Chords.FLAT_KEYS
        }

    /** The key's usual name: "Ab", "F#m", "Bb". */
    val name: String get() = (if (flat) Chords.FLATS else Chords.SHARPS)[tonic] + if (minor) "m" else ""

    /** The key `semitones` up (or down). */
    fun shifted(semitones: Int): Key = make(tonic + semitones, minor)

    /** The shortest move to `other`'s tonic, -5 to +6 semitones (the mode is ignored). */
    fun semitonesTo(other: Key): Int {
        val up = Chords.mod12(other.tonic - tonic)
        return if (up > 6) up - 12 else up
    }

    companion object {
        private val PATTERN = Regex("""\s*([A-Ga-g])([#b]?)\s*([mM](?:[iI][nN](?:[oO][rR])?)?|[mM][aA][jJ](?:[oO][rR])?)?\s*""")

        fun make(tonic: Int, minor: Boolean) = Key(Chords.mod12(tonic), minor)

        /** "A", "Ab", "F#m", "Bm", "D major", "B minor"; null when it is not a key. */
        fun of(raw: String): Key? {
            val text = raw.replace("♯", "#").replace("♭", "b")
            val m = PATTERN.matchEntire(text) ?: return null
            val mode = m.groupValues[3].lowercase()
            return make(Chords.pitch(m.groupValues[1].uppercase(), m.groupValues[2]), mode.startsWith("m") && !mode.startsWith("maj"))
        }
    }
}

object Chords {
    internal val SHARPS = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    internal val FLATS = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    private val LETTERS = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)

    /** keys written with flats (major, and minor with an "m"); the rest use sharps */
    internal val FLAT_KEYS = setOf("F", "Bb", "Eb", "Ab", "Db", "Gb", "Dm", "Gm", "Cm", "Fm", "Bbm", "Ebm")
    private val DEGREES = listOf("1", "b2", "2", "b3", "3", "4", "#4", "5", "b6", "6", "b7", "7")
    private val STEPS = mapOf("1" to 0, "2" to 2, "3" to 4, "4" to 5, "5" to 7, "6" to 9, "7" to 11)
    private val CHORD = Regex("""([A-G])([#b]?)([^/]*)(?:/([A-G])([#b]?))?""")
    private val NUMBER = Regex("""([b#]?)([1-7])([^/]*)(?:/([b#]?)([1-7]))?""")

    private val CHORD_NAME = Regex("""^[A-G][#b♯♭]?(?:maj|min|dim|aug|sus|add|omit|no|alt|m|M|\+|-|°|ø|Δ|\d+|[#b♯♭]\d+|\(|\)|,|/\d+)*(?:/[A-G][#b♯♭]?)?$""")
    private val NUMBER_NAME = Regex("""^[1-7][#b♯♭]?(?:maj|min|dim|aug|sus|add|m|M|\+|-|°|ø|Δ|\d+|\(|\)|,|/[1-7][#b♯♭]?)*$""")
    /** Whether `text` (what stood in brackets) reads as a chord name, strictly: `Cmaj7`, `G/B`, `5m`; `Chorus` and `Verse 1` do not. */
    fun looksLikeChord(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= 24 && (CHORD_NAME.matches(t) || NUMBER_NAME.matches(t))
    }
    internal fun mod12(n: Int) = ((n % 12) + 12) % 12

    internal fun pitch(letter: String, accidental: String) =
        mod12((LETTERS[letter] ?: 0) + if (accidental == "#") 1 else if (accidental == "b") -1 else 0)

    /** root letter and accidental, the rest of the name (quality, extensions), and a bass note after "/" */
    private class Parts(val letter: String, val accidental: String, val rest: String, val bass: Pair<String, String>?)

    private fun parts(chord: String): Parts? {
        val m = CHORD.matchEntire(chord.trim()) ?: return null
        val g = m.groups
        return Parts(g[1]!!.value, g[2]!!.value, g[3]!!.value, g[4]?.let { it.value to (g[5]?.value ?: "") })
    }

    /** Whether chords in `key` are spelled with flats (no key: keep what the chord used). */
    fun prefersFlats(key: Key?, chord: String = ""): Boolean = key?.flat ?: Regex("^[A-G]b").containsMatchIn(chord)

    /** Moves a chord by `semitones`. Text that is not a chord ("N.C.", "x2") stays as it is. */
    fun transpose(chord: String, semitones: Int, flats: Boolean): String {
        if (semitones % 12 == 0) return chord
        val p = parts(chord) ?: return chord
        val names = if (flats) FLATS else SHARPS
        val root = names[mod12(pitch(p.letter, p.accidental) + semitones)]
        val bass = p.bass?.let { "/" + names[mod12(pitch(it.first, it.second) + semitones)] } ?: ""
        return root + p.rest + bass
    }

    /** The same chord spelled with sharps or flats: "G#m7/D#" -> "Abm7/Eb". */
    fun respell(chord: String, flats: Boolean): String {
        val p = parts(chord) ?: return chord
        val names = if (flats) FLATS else SHARPS
        // a natural note is spelled the same either way
        fun name(letter: String, accidental: String) = if (accidental.isEmpty()) letter else names[pitch(letter, accidental)]
        return name(p.letter, p.accidental) + p.rest + (p.bass?.let { "/" + name(it.first, it.second) } ?: "")
    }

    /** A chord as a Nashville number in `key` (degrees of the major scale; a minor key counts from its relative major). */
    fun number(chord: String, key: Key): String {
        val p = parts(chord) ?: return chord
        val one = if (key.minor) mod12(key.tonic + 3) else key.tonic
        fun degree(letter: String, accidental: String) = DEGREES[mod12(pitch(letter, accidental) - one)]
        return degree(p.letter, p.accidental) + p.rest + (p.bass?.let { "/" + degree(it.first, it.second) } ?: "")
    }

    /**
     * A Nashville number back to a chord in `key`: "6m7" in A is F#m7, "5/7" is E/G#, "b7" in C is Bb. A flat degree is
     * spelled with flats, a sharp one with sharps, else as the key is written. null when the text is not a number.
     */
    fun chordFromNumber(text: String, key: Key): String? {
        val cleaned = text.trim().replaceFirst("♭", "b").replaceFirst("♯", "#")
        val m = NUMBER.matchEntire(cleaned) ?: return null
        val g = m.groups
        val one = if (key.minor) mod12(key.tonic + 3) else key.tonic
        fun note(accidental: String, digit: String): String {
            val pc = mod12(one + (STEPS[digit] ?: 0) + if (accidental == "#") 1 else if (accidental == "b") -1 else 0)
            return (if (accidental == "b") FLATS else if (accidental == "#") SHARPS else if (key.flat) FLATS else SHARPS)[pc]
        }
        val bass = g[5]?.let { "/" + note(g[4]?.value ?: "", it.value) } ?: ""
        return note(g[1]!!.value, g[2]!!.value) + g[3]!!.value + bass
    }

    /**
     * How many semitones a service plays a song away from its recording: the shortest move between the two keys, null
     * when either is missing or not a key.
     */
    fun serviceShift(songKey: String?, serviceKey: String?): Int? {
        val from = songKey?.let(Key::of) ?: return null
        if (serviceKey == null || serviceKey.isBlank()) return null
        val to = Key.of(serviceKey) ?: return null
        return from.semitonesTo(to)
    }
}

/** What a chart shows for its chords and key, given the key move, the capo and Numbers or Letters (the web's chordDisplay). */
class ChordDisplay(chartKey: String, private val transpose: Int, private val capo: Int = 0, private val numbers: Boolean) {
    val original: Key? = Key.of(chartKey)

    /** the key it sounds in */
    val sounding: Key? = original?.shifted(transpose)

    /** the shapes played, with the capo */
    val shapes: Key? = sounding?.shifted(-capo)

    /** Numbers need a key to count from. */
    val canNumber: Boolean get() = original != null

    /** One chord as the settings show it. `key`: the key it counts from after a key change (the chart's own when null). */
    fun show(chord: String, key: String? = null): String {
        val from = key?.let(Key::of) ?: original
        val spelled = if (from != null && from != original) from.shifted(transpose).shifted(-capo) else shapes
        fun one(part: String): String {
            if (numbers && from != null) return Chords.number(part, from)
            // a number typed in the text is a chord in the key it counts from; then it moves like any other
            val named = from?.let { Chords.chordFromNumber(part, it) } ?: part
            return Chords.transpose(named, transpose - capo, Chords.prefersFlats(spelled, named))
        }
        // "5-G" is two chords one dash apart; text that is neither stays as typed
        return chord.split("-").joinToString("-") { one(it) }
    }

    /** A key change's new key as it sounds now (moved with the chart). */
    fun tag(key: String): String = Key.of(key)?.shifted(transpose)?.name ?: key
}
