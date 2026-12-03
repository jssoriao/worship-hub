/** The rows of the Lyrics view: section headings, rows of chords where nothing is sung, and the sung lines with their chords. */
import { barsOf, chordName, indexAt, placeOf, type ChordLevel, type SongAnalysis } from './analysis'

/** A chord over a word: its name, the letter it sits over, the time it starts (its id), and whether it was placed by hand. */
export type TokenChord = { name: string; at: number; t: number; placed: boolean }
export type Token = { w: string; t: number; end: number; chords: TokenChord[]; doubt?: boolean }
export type Row = { kind: 'section'; label: string; t: number } | { kind: 'chords'; t: number; chords: string[] } | { kind: 'line'; index: number; t: number; end: number; tokens: Token[] }

const LEAD = 0.25 // a chord this much before a word still belongs to it

/**
 * Builds the sheet: section headings, rows of chords where nothing is sung (intro, instrumentals),
 * and lyric lines with each chord over the word being sung when it starts, or over the letter it was placed on by hand
 * (Line.places).
 */
export function buildRows(a: SongAnalysis, level: ChordLevel): Row[] {
  const changes: { t: number; name: string }[] = []
  for (const c of a.chords) {
    const name = chordName(c, level)
    if (!name) continue
    if (changes.length && changes[changes.length - 1].name === name) continue
    changes.push({ t: c.t, name })
  }
  const lines = a.lines.map((l, index) => ({ ...l, index })).filter((l) => l.words.length > 0)
  const rows: Row[] = []
  let ci = 0
  let si = 0
  const sectionsUpTo = (t: number) => {
    while (si < a.sections.length && a.sections[si].t <= t + 0.5) {
      const s = a.sections[si++]
      rows.push({ kind: 'section', label: s.label, t: s.t })
    }
  }
  // the bars (their start times) and how many go on one row of chords
  const barStarts = barsOf(a.beats).map((b) => ({ t: b[0].t }))
  const per = a.barsPerLine ?? 2
  const barOf = (t: number) => indexAt(barStarts, t + LEAD)
  // chords before `t` that are not over a word: rows of `per` bars, counted from the bar the run starts in; a new
  // section starts a new run
  const chordsUntil = (t: number) => {
    let group: string[] = []
    let groupT = 0
    let firstBar = 0
    while (ci < changes.length && changes[ci].t < t - LEAD) {
      const c = changes[ci]
      // a section starting here gets its heading before the chords that follow it
      if (si < a.sections.length && a.sections[si].t <= c.t + 0.5) {
        if (group.length) rows.push({ kind: 'chords', t: groupT, chords: group })
        group = []
        sectionsUpTo(c.t)
      }
      // past this row's bars: the chord starts the next row
      if (group.length && barStarts.length && Math.floor((barOf(c.t) - firstBar) / per) > 0) {
        rows.push({ kind: 'chords', t: groupT, chords: group })
        group = []
      }
      if (group.length === 0) {
        groupT = c.t
        firstBar = barOf(c.t)
      }
      group.push(c.name)
      ci++
    }
    if (group.length) rows.push({ kind: 'chords', t: groupT, chords: group })
  }
  for (const line of lines) {
    chordsUntil(line.t)
    sectionsUpTo(line.t)
    const tokens: Token[] = line.words.map((w) => ({ w: w.w, t: w.t, end: w.end, chords: [], doubt: w.doubt !== undefined }))
    // a line holds the chords sung over it, but not those from where the next section starts: they go under its heading
    const sectionNext = a.sections[si]?.t ?? Infinity
    while (ci < changes.length && changes[ci].t < line.end && changes[ci].t < sectionNext - 0.05) {
      const c = changes[ci++]
      const placed = placeOf(line, c.t)
      if (placed && tokens[placed.w]) {
        tokens[placed.w].chords.push({ name: c.name, at: Math.min(placed.c, Math.max(0, tokens[placed.w].w.length - 1)), t: c.t, placed: true })
        continue
      }
      // the word sounding when the chord starts, or the next one
      let k = tokens.findIndex((tk, i) => c.t < (tokens[i + 1]?.t ?? Infinity) - LEAD && c.t >= tk.t - LEAD)
      if (k < 0) k = c.t < tokens[0].t ? 0 : tokens.length - 1
      tokens[k].chords.push({ name: c.name, at: 0, t: c.t, placed: false })
    }
    // in each word, by letter (chords on the same letter are shown together, "G Bm", as before)
    for (const tk of tokens) tk.chords.sort((x, y) => x.at - y.at || x.t - y.t)
    rows.push({ kind: 'line', index: line.index, t: line.t, end: line.end, tokens })
  }
  chordsUntil(Infinity)
  sectionsUpTo(Infinity)
  return rows
}

/** A piece of a word with the chords over its first letter (none for the letters before the first chord). */
export type Segment = { from: number; text: string; chords: TokenChord[] }
/** A word cut where its chords sit: "Pagpapala" with a chord on letter 3 -> "Pag" (no chord), "papala" (the chord). */
export function segmentsOf(tk: Token): Segment[] {
  const out: Segment[] = []
  const starts = [...new Set(tk.chords.map((c) => c.at))].sort((x, y) => x - y)
  if (starts.length === 0 || starts[0] > 0) out.push({ from: 0, text: tk.w.slice(0, starts[0] ?? tk.w.length), chords: [] })
  starts.forEach((at, i) => out.push({ from: at, text: tk.w.slice(at, starts[i + 1] ?? tk.w.length), chords: tk.chords.filter((c) => c.at === at) }))
  return out
}
/** The spot one letter before (-1) or after (+1) letter `c` of word `w`, going on into the next or previous word. */
export function stepPlace(tokens: Token[], w: number, c: number, by: -1 | 1): { w: number; c: number } {
  if (by > 0) return c + 1 < tokens[w].w.length ? { w, c: c + 1 } : w + 1 < tokens.length ? { w: w + 1, c: 0 } : { w, c }
  return c > 0 ? { w, c: c - 1 } : w > 0 ? { w: w - 1, c: Math.max(0, tokens[w - 1].w.length - 1) } : { w, c }
}
