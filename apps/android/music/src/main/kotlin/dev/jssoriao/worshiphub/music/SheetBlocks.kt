package dev.jssoriao.worshiphub.music

/**
 * What a chart screen draws, whichever file it comes from: sections ("blocks"), each with its rows. A song whose analysis
 * is marked ready for charts is drawn from `analysis.json`; else from `chart.pro` (its sections' times are their cues).
 */
data class SheetBlock(
    val id: Int,
    val label: String,
    /** where the section starts in the song (null: not known, a chart section with no cue) */
    val t: Double?,
    /** its first words, to tell repeated sections apart */
    val preview: String,
    val rows: List<SheetItem>,
)

sealed interface SheetItem {
    data class ChartRow(val line: ChartLine) : SheetItem

    /** a row of chords or a sung line of the analysis */
    data class AnalysisRow(val row: SheetRow) : SheetItem
}

/** One row of one block: what pages are made of (a heading travels with its block's first row). */
data class UnitId(val block: Int, val row: Int)

object Sheets {
    /** The blocks of a `chart.pro` chart. */
    fun blocks(chart: Chart): List<SheetBlock> = chart.sections.mapIndexed { i, s ->
        val words = s.lines.asSequence().map { line -> line.joinToString("") { it.text } }.firstOrNull { it.isNotBlank() } ?: ""
        SheetBlock(i, s.label, s.t, words.trim(), s.lines.map { SheetItem.ChartRow(it) })
    }

    /** The blocks of an analysis sheet: each heading opens one; rows before the first heading make a block with no name. */
    fun blocks(rows: List<SheetRow>): List<SheetBlock> {
        val out = mutableListOf<SheetBlock>()
        var label = ""
        var t: Double? = null
        var items = mutableListOf<SheetItem>()
        var started = false
        fun close() {
            if (!started && items.isEmpty()) return
            val preview = items.firstNotNullOfOrNull { item -> ((item as? SheetItem.AnalysisRow)?.row as? SheetRow.Line)?.tokens?.joinToString(" ") { it.w } } ?: ""
            out.add(SheetBlock(out.size, label, t, preview, items))
        }
        for (row in rows) {
            if (row is SheetRow.Section) {
                close()
                label = row.label
                t = row.section ?: row.t
                items = mutableListOf()
                started = true
            } else {
                items.add(SheetItem.AnalysisRow(row))
            }
        }
        close()
        return out
    }

    /** What is being played at `t`: the block (by its start) and the sung line (analysis sheets). */
    fun now(blocks: List<SheetBlock>, t: Double): Pair<Int?, UnitId?> {
        var block: Int? = null
        var line: UnitId? = null
        for (b in blocks) {
            val start = b.t
            if (start != null && start <= t + 0.05) block = b.id
            b.rows.forEachIndexed { r, item ->
                val row = (item as? SheetItem.AnalysisRow)?.row
                if (row is SheetRow.Line && row.t <= t + 1e-3) line = UnitId(b.id, r)
            }
        }
        return block to line
    }

    private val BRACKETS = Regex("""\([^)]*\)?|\[[^\]]*]?""")

    /**
     * The short name in the strip at the side: "Verse 1" -> "V1", "Pre-Chorus" -> "PC", "Chorus" -> "C", "Bridge 2" ->
     * "B2"; what is in brackets ("Bridge (2x)") and marks are left out.
     */
    fun short(label: String): String {
        val plain = label.replace(BRACKETS, " ")
        val parts = plain.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val text = parts.joinToString("") { p -> if (p.all { it.isDigit() }) p else p.take(1).uppercase() }
        return if (text.isEmpty()) label.take(1) else text.take(3)
    }
}
