/**
 * The rows of the Lyrics view when someone has laid them out by hand (`SongAnalysis.layout`), read so that it never breaks:
 * chords are tied to the layout by their start time, so a chord added, moved or removed in the Chords view later finds
 * its place by timing and nothing else moves. Sections are treated the same: a heading that stands for a Chords-view
 * section shows its current name and goes when it goes, and a section the layout does not have yet gets its heading
 * where its timing puts it.
 */
import type { ChordLevel, LayoutRow, SongAnalysis } from './analysis'
import { buildRows, LEAD, lyricChanges, type Row, type Token } from './lyric-rows'
/** A chord start in the layout and one in the song are the same chord when they are this close (seconds; the file stores ms). */
const SAME = 0.002
/** How far a heading starts before the section it opens still counts as inside it, as in the default build. */
const SECTION_SLACK = 0.5
type Found = { t: number; name: string }
type Item =
  /** `section`: the start of the Chords-view section it stands for; `s`: what the layout stored (see LayoutRow) */
  | { kind: 'h'; label: string; s?: number | false; section?: number; drop?: boolean }
  /** `t0`: where the row stands in time (its first stored start); `starts`: the stored starts; `found`: the changes that are on it */
  | { kind: 'c'; t0: number; starts: number[]; found: Found[] }
  | { kind: 'l'; index: number; tokens: Token[]; spots: { t: number; w: number; c: number }[] }
/** The index in `a.sections` of the section holding time `t` (the first when `t` is before them all). */
export function sectionIndexAt(a: SongAnalysis, t: number): number {
  let found = 0
  a.sections.forEach((s, i) => {
    if (s.t <= t + SECTION_SLACK) found = i
  })
  return found
}
/** The first heading goes to the top: a chord before the first section (a pickup) is read under it. */
function headingFirst(rows: Row[]): Row[] {
  const i = rows.findIndex((r) => r.kind === 'section')
  if (i <= 0) return rows
  return [rows[i], ...rows.slice(0, i), ...rows.slice(i + 1)]
}
/** The rows of the Lyrics view: the layout when the song has one, else what the timing makes. */
export function resolveRows(a: SongAnalysis, level: ChordLevel): Row[] {
  if (!a.layout?.length) return headingFirst(buildRows(a, level))
  const changes = lyricChanges(a, level)
  const items = itemsOf(a, a.layout)
  linkSections(a, items)
  const placed = new Set<number>()
  // 1. every chord that is in the layout, by its start time
  changes.forEach((c, n) => {
    for (const it of items) {
      if (it.kind === 'c') {
        if (!it.starts.some((x) => Math.abs(x - c.t) < SAME)) continue
        it.found.push(c)
      } else if (it.kind === 'l') {
        const spot = it.spots.find((x) => Math.abs(x.t - c.t) < SAME && it.tokens[x.w])
        if (!spot) continue
        const tk = it.tokens[spot.w]
        tk.chords.push({ name: c.name, at: Math.min(spot.c, Math.max(0, tk.w.length - 1)), t: c.t, placed: true })
      } else continue
      placed.add(n)
      return
    }
  })
  // 2. the others (added or moved in the Chords view): where their timing puts them
  changes.forEach((c, n) => {
    if (!placed.has(n)) byTiming(a, items, c)
  })
  const out: Row[] = []
  for (const it of items) {
    if (it.kind === 'c') {
      if (it.found.length === 0) continue
      const order = [...it.found].sort((x, y) => x.t - y.t)
      out.push({ kind: 'chords', t: order[0].t, chords: order.map((x) => x.name), starts: order.map((x) => x.t) })
    } else if (it.kind === 'l') {
      for (const tk of it.tokens) tk.chords.sort((x, y) => x.at - y.at || x.t - y.t)
      const line = a.lines[it.index]
      out.push({ kind: 'line', index: it.index, t: line.t, end: line.end, tokens: it.tokens })
    } else if (!it.drop) out.push({ kind: 'section', label: it.label, t: NaN, ...(it.section !== undefined ? { section: it.section } : {}) })
  }
  // a heading is as old as the row under it (the last one, the row above it)
  for (let i = 0; i < out.length; i++) {
    const r = out[i]
    if (r.kind !== 'section') continue
    const next = out.slice(i + 1).find((x) => x.kind !== 'section')
    const before = out.slice(0, i).reverse().find((x) => x.kind !== 'section')
    r.t = next?.t ?? before?.t ?? 0
  }
  return headingFirst(out)
}
/** The layout's rows as items, with the lines the layout does not mention put in by time. */
function itemsOf(a: SongAnalysis, layout: LayoutRow[]): Item[] {
  const items: Item[] = []
  const used = new Set<number>()
  for (const r of layout) {
    if (r.k === 'h') items.push({ kind: 'h', label: r.label, ...(r.s !== undefined ? { s: r.s } : {}) })
    else if (r.k === 'c') {
      if (r.starts.length > 0) items.push({ kind: 'c', t0: Math.min(...r.starts), starts: [...r.starts], found: [] })
    }
    else {
      const line = a.lines[r.line]
      if (!line || line.words.length === 0 || used.has(r.line)) continue
      used.add(r.line)
      items.push({ kind: 'l', index: r.line, tokens: tokensOf(a, r.line), spots: r.spots })
    }
  }
  a.lines.forEach((l, index) => {
    if (used.has(index) || l.words.length === 0) return
    insertByTime(a, items, l.t, { kind: 'l', index, tokens: tokensOf(a, index), spots: [] })
  })
  return items
}
const sameLabel = (x: string, y: string) => x.trim().toLowerCase() === y.trim().toLowerCase()
/**
 * Ties the layout's headings to the song's sections: by the start stored with them; for a layout saved before that, by
 * name in time order. A heading whose section is gone (deleted, or moved in the Chords view) is dropped; a section with
 * no heading yet gets one where its timing puts it (a moved one so finds its new place).
 */
function linkSections(a: SongAnalysis, items: Item[]) {
  const secs = [...a.sections].sort((x, y) => x.t - y.t)
  const linked = new Set<number>()
  const heads = items.filter((x): x is Extract<Item, { kind: 'h' }> => x.kind === 'h')
  for (const h of heads) {
    if (typeof h.s !== 'number') continue
    const at = h.s
    const i = secs.findIndex((x, k) => !linked.has(k) && Math.abs(x.t - at) < SAME)
    if (i < 0) {
      h.drop = true
      continue
    }
    linked.add(i)
    h.section = secs[i].t
    h.label = secs[i].label
  }
  let from = 0
  for (const h of heads) {
    if (h.s !== undefined) continue
    const i = secs.findIndex((x, k) => k >= from && !linked.has(k) && sameLabel(x.label, h.label))
    if (i < 0) continue
    linked.add(i)
    from = i + 1
    h.section = secs[i].t
    h.label = secs[i].label
  }
  secs.forEach((x, k) => {
    if (!linked.has(k)) insertByTime(a, items, x.t - SECTION_SLACK, { kind: 'h', label: x.label, section: x.t })
  })
}
const tokensOf = (a: SongAnalysis, index: number): Token[] => a.lines[index].words.map((w) => ({ w: w.w, t: w.t, end: w.end, chords: [], doubt: w.doubt !== undefined }))
/** Where an item with a time goes among the rows: after the last row before it, ahead of the headings that open the row after it. */
function insertByTime(a: SongAnalysis, items: Item[], t: number, item: Item) {
  const next = items.findIndex((x) => (x.kind === 'c' ? x.t0 : x.kind === 'l' ? a.lines[x.index].t : -Infinity) > t)
  if (next < 0) return void items.push(item)
  let at = next
  while (at > 0 && items[at - 1].kind === 'h') at--
  items.splice(at, 0, item)
}
/** Puts a chord that is not in the layout where its timing says: over the word sung then, in the chord row it falls in, or a new chord row. */
function byTiming(a: SongAnalysis, items: Item[], c: { t: number; name: string }) {
  for (const it of items) {
    if (it.kind !== 'l') continue
    const line = a.lines[it.index]
    if (c.t < line.t - LEAD || c.t >= line.end) continue
    const tokens = it.tokens
    // the word sounding when the chord starts, or the next one
    let k = tokens.findIndex((tk, i) => c.t < (tokens[i + 1]?.t ?? Infinity) - LEAD && c.t >= tk.t - LEAD)
    if (k < 0) k = c.t < tokens[0].t ? 0 : tokens.length - 1
    tokens[k].chords.push({ name: c.name, at: 0, t: c.t, placed: false })
    return
  }
  // the chord row it falls in: from its first start to the time of the row after it
  let into: Extract<Item, { kind: 'c' }> | undefined
  for (let i = 0; i < items.length; i++) {
    const it = items[i]
    if (it.kind !== 'c' || c.t < it.t0 - SAME) continue
    const after = items.slice(i + 1).find((x) => x.kind !== 'h')
    const until = !after ? Infinity : after.kind === 'c' ? after.t0 : after.kind === 'l' ? a.lines[after.index].t - LEAD : Infinity
    if (c.t < until) into = it
  }
  if (into) into.found.push(c)
  else insertByTime(a, items, c.t, { kind: 'c', t0: c.t, starts: [c.t], found: [c] })
}
