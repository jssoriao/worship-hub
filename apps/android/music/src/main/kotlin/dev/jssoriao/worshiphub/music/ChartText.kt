package dev.jssoriao.worshiphub.music

import java.util.Locale

/**
 * What the chart editor puts into ChordPro text: a cue for the playhead, a key change, a section heading, each on its own
 * line at the cursor. Offsets are UTF-16 indexes, as `TextFieldValue` uses them.
 */
object ChartText {
    /** An inserted piece of text and where the cursor goes. */
    data class Edit(val text: String, val cursor: Int)

    /** Shown for a song with no chart yet: the same text as the web's and iOS's template, blank lines and final line break included. */
    val template: String = listOf(
        "{title: }",
        "{artist: }",
        "{key: }",
        "",
        "{comment: Intro}",
        "[C] [G] [Am] [F]",
        "",
        "{start_of_verse: Verse 1}",
        "[C]Lyrics with [G]chords in brackets",
        "{end_of_verse}",
        "",
        "{start_of_chorus: Chorus}",
        "[F]Lyrics with [C]chords in brackets",
        "{end_of_chorus}",
        "",
    ).joinToString("\n")

    /** The sections the editor offers, in the order a song usually has them. */
    val sectionNames = listOf("Intro", "Verse", "Pre-Chorus", "Chorus", "Bridge", "Tag", "Instrumental", "Outro")

    /** Every key a key change can go to: the twelve majors, then the twelve minors. */
    val keys: List<String> = listOf(false, true).flatMap { minor -> (0 until 12).map { Key(it, minor).name } }

    /** `{cue: 1:05.3}` for a playhead at 65.3 s (rounded to a tenth first, so 59.96 s is 1:00.0, never 0:60.0). */
    fun cue(seconds: Double): String {
        val tenths = Math.round(maxOf(0.0, seconds) * 10)
        val minutes = tenths / 600
        val rest = (tenths % 600) / 10.0
        return "{cue: $minutes:${String.format(Locale.ROOT, "%04.1f", rest)}}"
    }

    fun keyChange(key: String) = "{key: $key}"

    private val VERSE = Regex("""\{(?:comment|c|start_of_verse|sov)\s*:\s*verse\b""", RegexOption.IGNORE_CASE)

    /** `{comment: Verse 2}` when the text already has a Verse 1; only verses are numbered, the rest go by name. */
    fun heading(name: String, text: String): String =
        if (name == "Verse") "{comment: Verse ${VERSE.findAll(text).count() + 1}}" else "{comment: $name}"

    /**
     * Puts `line` on its own line over the selection `start..end`: a line break before it unless the cursor is at the start
     * of a line, and one after it. The cursor goes after the inserted line.
     */
    fun insertLine(line: String, text: String, start: Int, end: Int): Edit {
        val (a, b) = bounds(text, start, end)
        val lead = if (a == 0 || text[a - 1] == '\n') "" else "\n"
        val insert = "$lead$line\n"
        return Edit(text.substring(0, a) + insert + text.substring(b), a + insert.length)
    }

    /** `[]` at the cursor with the cursor between the brackets, or the selection wrapped: `[G]`. */
    fun insertChord(text: String, start: Int, end: Int): Edit {
        val (a, b) = bounds(text, start, end)
        val selected = text.substring(a, b)
        val cursor = a + 1 + selected.length + if (selected.isEmpty()) 0 else 1
        return Edit(text.substring(0, a) + "[" + selected + "]" + text.substring(b), cursor)
    }

    private fun bounds(text: String, start: Int, end: Int): Pair<Int, Int> {
        val a = minOf(start, end).coerceIn(0, text.length)
        val b = maxOf(start, end).coerceIn(0, text.length)
        return a to b
    }
}
