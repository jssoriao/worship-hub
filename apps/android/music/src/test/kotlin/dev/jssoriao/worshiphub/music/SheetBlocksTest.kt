package dev.jssoriao.worshiphub.music

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetBlocksTest {
    @Test
    fun shortNames() {
        assertEquals("V1", Sheets.short("Verse 1"))
        assertEquals("PC", Sheets.short("Pre-Chorus"))
        assertEquals("C", Sheets.short("Chorus"))
        assertEquals("B2", Sheets.short("Bridge 2"))
        // brackets and marks are left out: "Bridge (2x)" was "B(" on iOS before
        assertEquals("B", Sheets.short("Bridge (2x)"))
        assertEquals("C", Sheets.short("Chorus [x2]"))
        assertEquals("I", Sheets.short("Intro!"))
        assertEquals("?", Sheets.short("?"))
    }

    @Test
    fun aChordProChartsBlocks() {
        val chart = Chart.parse("{title: A}\n{comment: Intro}\n[G] [C]\n{start_of_verse: Verse 1}\n{cue: 0:12}\n[G]Light comes [C]over\n{end_of_verse}")
        val blocks = Sheets.blocks(chart)
        assertEquals(listOf("Intro", "Verse 1"), blocks.map { it.label })
        assertEquals(listOf(null, 12.0), blocks.map { it.t })
        assertEquals("Light comes over", blocks[1].preview)
        assertEquals(1 to null, Sheets.now(blocks, 13.0).let { it.first to it.second })
    }

    @Test
    fun anAnalysisSheetsBlocksAndTheSungLine() {
        val tokens = listOf(Token("Light", 4.0, 4.4, emptyList(), false), Token("comes", 4.6, 5.0, emptyList(), false))
        val rows = listOf(
            SheetRow.Chords(0.0, listOf("G"), listOf(0.0)),
            SheetRow.Section("Verse 1", 4.0, 3.9),
            SheetRow.Line(0, 4.0, 7.0, tokens),
            SheetRow.Section("Chorus", 8.0, 8.0),
            SheetRow.Line(1, 8.0, 10.0, tokens),
        )
        val blocks = Sheets.blocks(rows)
        // the rows before the first heading are a block with no name
        assertEquals(listOf("", "Verse 1", "Chorus"), blocks.map { it.label })
        assertEquals(listOf(null, 3.9, 8.0), blocks.map { it.t })
        assertEquals("Light comes", blocks[1].preview)
        assertEquals(1 to UnitId(1, 0), Sheets.now(blocks, 5.0))
        assertEquals(2 to UnitId(2, 0), Sheets.now(blocks, 9.0))
        assertEquals(null to null, Sheets.now(blocks, 0.0))
    }
}
