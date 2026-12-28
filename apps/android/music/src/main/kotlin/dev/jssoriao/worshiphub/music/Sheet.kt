package dev.jssoriao.worshiphub.music

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * The rows of a song's sheet drawn from its analysis: section headings, rows of chords where nothing is sung, and the sung
 * lines with their chords over letters. A port of the web's `lyric-rows.ts` and `lyric-layout.ts` (checked against
 * contracts/golden/chords.json): the layout an editor made when there is one, else what the timing makes.
 */

/** `at`: the letter it sits over (UTF-16 offset, as the web counts; Kotlin strings count the same). `t`: when it starts (its id). */
data class TokenChord(val name: String, val at: Int, val t: Double, val placed: Boolean)

/** A piece of a word with the chords over its first letter. */
data class Segment(val from: Int, val text: String, val chords: List<TokenChord>)

/** A sung word and the chords over it. */
data class Token(val w: String, val t: Double, val end: Double, val chords: List<TokenChord>, val doubt: Boolean) {
    /** The word cut where its chords sit: "Pagpapala" with a chord on letter 3 -> "Pag" (no chord), "papala" (the chord). */
    val segments: List<Segment>
        get() {
            fun slice(from: Int, to: Int): String {
                val a = min(max(0, from), w.length)
                val b = min(max(a, to), w.length)
                return w.substring(a, b)
            }
            val starts = chords.map { it.at }.toSortedSet().toList()
            val out = mutableListOf<Segment>()
            if (starts.isEmpty() || starts[0] > 0) out.add(Segment(0, slice(0, starts.firstOrNull() ?: w.length), emptyList()))
            starts.forEachIndexed { i, at ->
                out.add(Segment(at, slice(at, if (i + 1 < starts.size) starts[i + 1] else w.length), chords.filter { it.at == at }))
            }
            return out
        }
}

sealed interface SheetRow {
    val t: Double

    /** `section`: the start of the Chords-view section the heading stands for (null: a heading of the layout only) */
    data class Section(val label: String, override val t: Double, val section: Double?) : SheetRow

    /** `starts`: the start of the chord change behind each name */
    data class Chords(override val t: Double, val chords: List<String>, val starts: List<Double>) : SheetRow

    data class Line(val index: Int, override val t: Double, val end: Double, val tokens: List<Token>) : SheetRow
}

/** a chord this much before a word (seconds) still belongs to it */
private const val LEAD = 0.25

/** a chord start in the layout and one in the song are the same chord when this close */
private const val SAME = 0.002

/** how far a heading starts before the section it opens still counts as inside it */
private const val SECTION_SLACK = 0.5

private data class Change(val t: Double, val name: String)

/** The chord changes the sheet shows at a level: the same name again is not a change, unless a new key starts there. */
private fun Analysis.lyricChanges(level: Analysis.Level): List<Change> {
    val changes = mutableListOf<Change>()
    for (c in chords) {
        val name = Analysis.name(c, level)
        if (name.isEmpty()) continue
        val last = changes.lastOrNull()
        if (last != null && last.name == name && keyMarker(c.t) == null) continue
        changes.add(Change(c.t, name))
    }
    return changes
}

/** The index in `sections` of the section holding time `t` (the first when before them all). */
fun Analysis.sectionIndex(t: Double): Int {
    var found = 0
    sections.forEachIndexed { i, s -> if (s.t <= t + SECTION_SLACK) found = i }
    return found
}

/** The sheet's rows: the layout when the song has one, else what the timing makes. */
fun Analysis.rows(level: Analysis.Level): List<SheetRow> {
    val layout = layout
    return headingFirst(if (layout.isNullOrEmpty()) buildRows(level) else resolve(layout, level))
}

/** The first heading goes to the top: a chord before the first section (a pickup) is read under it. */
private fun headingFirst(rows: List<SheetRow>): List<SheetRow> {
    val i = rows.indexOfFirst { it is SheetRow.Section }
    if (i <= 0) return rows
    return listOf(rows[i]) + rows.subList(0, i) + rows.subList(i + 1, rows.size)
}

private fun Analysis.tokensOf(index: Int): MutableList<Token> =
    lines[index].words.map { Token(it.w, it.t, it.end, emptyList(), it.doubt != null) }.toMutableList()

/** Which word a chord starting at `t` goes over: the one sounding then, or the next one. */
private fun wordFor(t: Double, tokens: List<Token>): Int {
    val k = tokens.indices.firstOrNull { i ->
        val next = if (i + 1 < tokens.size) tokens[i + 1].t else Double.POSITIVE_INFINITY
        t < next - LEAD && t >= tokens[i].t - LEAD
    }
    return k ?: if (t < tokens[0].t) 0 else tokens.size - 1
}

private fun sortChords(tokens: MutableList<Token>) {
    for (i in tokens.indices) {
        tokens[i] = tokens[i].copy(chords = tokens[i].chords.sortedWith(compareBy({ it.at }, { it.t })))
    }
}

private fun MutableList<Token>.addChord(k: Int, chord: TokenChord) {
    this[k] = this[k].copy(chords = this[k].chords + chord)
}

// Built from the timing

internal fun Analysis.buildRows(level: Analysis.Level): List<SheetRow> {
    val changes = lyricChanges(level)
    val rows = mutableListOf<SheetRow>()
    var ci = 0
    var si = 0
    fun sectionsUpTo(t: Double) {
        while (si < sections.size && sections[si].t <= t + 0.5) {
            val s = sections[si]
            si += 1
            rows.add(SheetRow.Section(s.label, s.t, s.t))
        }
    }
    val barStarts = Analysis.bars(beats).map { it[0].t }
    val per = barsPerLine ?: 2
    fun barOf(t: Double) = Analysis.index(t + LEAD, barStarts)
    fun chordsUntil(t: Double) {
        var group = mutableListOf<String>()
        var starts = mutableListOf<Double>()
        var groupT = 0.0
        var firstBar = 0
        while (ci < changes.size && changes[ci].t < t - LEAD) {
            val c = changes[ci]
            if (si < sections.size && sections[si].t <= c.t + 0.5) {
                if (group.isNotEmpty()) rows.add(SheetRow.Chords(groupT, group, starts))
                group = mutableListOf()
                starts = mutableListOf()
                sectionsUpTo(c.t)
            }
            if (group.isNotEmpty() && barStarts.isNotEmpty() && floor((barOf(c.t) - firstBar).toDouble() / per).toInt() > 0) {
                rows.add(SheetRow.Chords(groupT, group, starts))
                group = mutableListOf()
                starts = mutableListOf()
            }
            if (group.isEmpty()) {
                groupT = c.t
                firstBar = barOf(c.t)
            }
            group.add(c.name)
            starts.add(c.t)
            ci += 1
        }
        if (group.isNotEmpty()) rows.add(SheetRow.Chords(groupT, group, starts))
    }
    lines.forEachIndexed { index, line ->
        if (line.words.isEmpty()) return@forEachIndexed
        chordsUntil(line.t)
        sectionsUpTo(line.t)
        val tokens = tokensOf(index)
        val sectionNext = if (si < sections.size) sections[si].t else Double.POSITIVE_INFINITY
        while (ci < changes.size && changes[ci].t < line.end && changes[ci].t < sectionNext - 0.05) {
            val c = changes[ci]
            ci += 1
            val place = line.places?.firstOrNull { abs(it.t - c.t) < 0.002 }
            if (place != null && place.w in tokens.indices) {
                val length = tokens[place.w].w.length
                tokens.addChord(place.w, TokenChord(c.name, min(place.c, max(0, length - 1)), c.t, true))
                continue
            }
            tokens.addChord(wordFor(c.t, tokens), TokenChord(c.name, 0, c.t, false))
        }
        sortChords(tokens)
        rows.add(SheetRow.Line(index, line.t, line.end, tokens))
    }
    chordsUntil(Double.POSITIVE_INFINITY)
    sectionsUpTo(Double.POSITIVE_INFINITY)
    return rows
}

// The layout an editor made

private class Item private constructor(val kind: Kind) {
    enum class Kind { Heading, Chords, Line }

    // a heading
    var label = ""

    /** what the layout stored: null = not tied yet, [Analysis.OwnHeading] = its own heading, a time = the section it stands for */
    var stored: Analysis.HeadingLink? = null
    var section: Double? = null
    var drop = false

    // a chord row
    var t0 = 0.0
    var starts: List<Double> = emptyList()
    val found = mutableListOf<Change>()

    // a line
    var index = 0
    var tokens = mutableListOf<Token>()
    var spots: List<Analysis.Place> = emptyList()

    companion object {
        fun heading(label: String, stored: Analysis.HeadingLink?, section: Double? = null) = Item(Kind.Heading).also {
            it.label = label
            it.stored = stored
            it.section = section
        }

        fun chords(starts: List<Double>, found: List<Change> = emptyList()) = Item(Kind.Chords).also {
            it.starts = starts
            it.t0 = starts.minOrNull() ?: 0.0
            it.found.addAll(found)
        }

        fun line(index: Int, tokens: MutableList<Token>, spots: List<Analysis.Place>) = Item(Kind.Line).also {
            it.index = index
            it.tokens = tokens
            it.spots = spots
        }
    }
}

private fun Analysis.timeOf(item: Item): Double = when (item.kind) {
    Item.Kind.Chords -> item.t0
    Item.Kind.Line -> lines[item.index].t
    Item.Kind.Heading -> Double.NEGATIVE_INFINITY
}

/** Puts an item with a time among the rows: after the last row before it, ahead of the headings that open the row after it. */
private fun Analysis.insert(item: Item, t: Double, items: MutableList<Item>) {
    val next = items.indexOfFirst { timeOf(it) > t }
    if (next < 0) {
        items.add(item)
        return
    }
    var at = next
    while (at > 0 && items[at - 1].kind == Item.Kind.Heading) at -= 1
    items.add(at, item)
}

private fun Analysis.itemsOf(layout: List<Analysis.LayoutRow>): MutableList<Item> {
    val items = mutableListOf<Item>()
    val used = mutableSetOf<Int>()
    for (r in layout) {
        when (r) {
            is Analysis.LayoutRow.Heading -> items.add(Item.heading(r.label, r.section))
            is Analysis.LayoutRow.Chords -> if (r.starts.isNotEmpty()) items.add(Item.chords(r.starts))
            is Analysis.LayoutRow.Line -> {
                if (r.index !in lines.indices || lines[r.index].words.isEmpty() || r.index in used) continue
                used.add(r.index)
                items.add(Item.line(r.index, tokensOf(r.index), r.spots))
            }
        }
    }
    lines.forEachIndexed { index, line ->
        if (index !in used && line.words.isNotEmpty()) insert(Item.line(index, tokensOf(index), emptyList()), line.t, items)
    }
    return items
}

private fun Analysis.linkSections(items: MutableList<Item>) {
    val secs = sections.withIndex().sortedWith(compareBy({ it.value.t }, { it.index })).map { it.value }
    val linked = mutableSetOf<Int>()
    val heads = items.filter { it.kind == Item.Kind.Heading }
    for (h in heads) {
        val at = (h.stored as? Analysis.TiedTo)?.t ?: continue
        val i = secs.indices.firstOrNull { it !in linked && abs(secs[it].t - at) < SAME }
        if (i == null) {
            h.drop = true
            continue
        }
        linked.add(i)
        h.section = secs[i].t
        h.label = secs[i].label
    }
    fun same(x: String, y: String) = x.trim().lowercase() == y.trim().lowercase()
    var from = 0
    for (h in heads) {
        if (h.stored != null) continue
        val i = secs.indices.firstOrNull { it >= from && it !in linked && same(secs[it].label, h.label) } ?: continue
        linked.add(i)
        from = i + 1
        h.section = secs[i].t
        h.label = secs[i].label
    }
    secs.forEachIndexed { k, x ->
        if (k !in linked) insert(Item.heading(x.label, null, x.t), x.t - SECTION_SLACK, items)
    }
}

private fun Analysis.byTiming(c: Change, items: MutableList<Item>) {
    for (it in items) {
        if (it.kind != Item.Kind.Line) continue
        val line = lines[it.index]
        if (c.t < line.t - LEAD || c.t >= line.end) continue
        it.tokens.addChord(wordFor(c.t, it.tokens), TokenChord(c.name, 0, c.t, false))
        return
    }
    var into: Item? = null
    for (i in items.indices) {
        val it = items[i]
        if (it.kind != Item.Kind.Chords || c.t < it.t0 - SAME) continue
        val after = items.subList(i + 1, items.size).firstOrNull { x -> x.kind != Item.Kind.Heading }
        val until = when (after?.kind) {
            null, Item.Kind.Heading -> Double.POSITIVE_INFINITY
            Item.Kind.Chords -> after.t0
            Item.Kind.Line -> lines[after.index].t - LEAD
        }
        if (c.t < until) into = it
    }
    if (into != null) into.found.add(c) else insert(Item.chords(listOf(c.t), listOf(c)), c.t, items)
}

private fun Analysis.resolve(layout: List<Analysis.LayoutRow>, level: Analysis.Level): List<SheetRow> {
    val changes = lyricChanges(level)
    val items = itemsOf(layout)
    linkSections(items)
    val placed = mutableSetOf<Int>()
    changes.forEachIndexed { n, c ->
        for (it in items) {
            if (it.kind == Item.Kind.Chords) {
                if (it.starts.none { s -> abs(s - c.t) < SAME }) continue
                it.found.add(c)
            } else if (it.kind == Item.Kind.Line) {
                val spot = it.spots.firstOrNull { s -> abs(s.t - c.t) < SAME && s.w in it.tokens.indices } ?: continue
                val length = it.tokens[spot.w].w.length
                it.tokens.addChord(spot.w, TokenChord(c.name, min(spot.c, max(0, length - 1)), c.t, true))
            } else {
                continue
            }
            placed.add(n)
            break
        }
    }
    changes.forEachIndexed { n, c -> if (n !in placed) byTiming(c, items) }
    val out = mutableListOf<SheetRow>()
    for (it in items) {
        when (it.kind) {
            Item.Kind.Chords -> {
                if (it.found.isEmpty()) continue
                val order = it.found.sortedBy { c -> c.t }
                out.add(SheetRow.Chords(order[0].t, order.map { c -> c.name }, order.map { c -> c.t }))
            }
            Item.Kind.Line -> {
                val tokens = it.tokens.toMutableList()
                sortChords(tokens)
                val line = lines[it.index]
                out.add(SheetRow.Line(it.index, line.t, line.end, tokens))
            }
            Item.Kind.Heading -> if (!it.drop) out.add(SheetRow.Section(it.label, Double.NaN, it.section))
        }
    }
    // a heading is as old as the row under it (the last one: the row above it)
    for (i in out.indices) {
        val row = out[i] as? SheetRow.Section ?: continue
        val next = out.subList(i + 1, out.size).firstOrNull { it !is SheetRow.Section }
        val before = out.subList(0, i).lastOrNull { it !is SheetRow.Section }
        out[i] = row.copy(t = next?.t ?: before?.t ?: 0.0)
    }
    return out
}
