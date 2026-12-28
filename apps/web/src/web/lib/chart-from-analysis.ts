/**
 * A first ChordPro chart from a song's analysis: its sections, lyrics and chords. It is built once,
 * when an editor asks for it; after that the chart is its own text, edited on its own (rebuilding
 * replaces it). See chart.ts for the format.
 *
 *   {start_of_verse: Verse}
 *   {cue: 0:12.5}
 *   [D]Words of the [G]line
 *   {end_of_verse}
 *
 * - A chord goes in front of the word sung when it changes (a long word is split where it changes), or over the
 *   letter it was placed on by hand in the Lyrics view (Line.places).
 * - A line starts with the chord already playing only when it is not the last chord written (and in
 *   a section's first line), so a chord held across lines is written once.
 * - Quick chords (shorter than about three quarters of a beat) are left out unless asked for; a one-beat passing chord stays.
 * - Chords between sung lines become chord-only lines, a few per line.
 * - Every section gets a `{cue}` from where it starts, so the chart follows the stems. With a Lyrics layout, a heading tied to a
 *   section of the Chords view is cued at that section's start (not at its first row), so wrongly timed lyrics cannot move it.
 * - Chords are spelled for the key (G# becomes Ab in a song in Ab).
 * - Sections stay in the order of the recording, repeats written out.
 * - A key marker of the analysis (a new key starting at a chord) becomes a `{key: A}` line in front of that chord (a line
 *   is split there when the chord is not its first), and the chords from it on are spelled for the new key. The marked
 *   chord is never dropped as a quick chord or merged into a repeat.
 */
import { chordChanges, keyAt, keyMarkerAt, type ChordLevel, type SongAnalysis, type Word as SungWord } from './analysis'
/** A sung word with the chords placed on its letters by hand (chord start time, letter). */
type Word = SungWord & { places?: { t: number; c: number }[] }
import { keyName, parseKey, prefersFlats, respellChord } from './chords'
import { resolveRows } from './lyric-layout'
import { stripMarkup, wordText, type Row } from './lyric-rows'

export interface BuildOptions {
  title?: string
  artist?: string
  /** how much of each chord to write: "basic" (triads), "simple" or "complex" */
  level?: ChordLevel
  /** lines with more words are split at their longest pause */
  maxWords?: number
  /** keep chords shorter than about three quarters of a beat (detector noise, mostly); left out by default */
  quickChords?: boolean
}

/** a chord this much before a word (in seconds) is played for that word */
const LEAD = 0.25
/** chords per chord-only line */
const PER_LINE = 4
/** a chord lasting less than this many beats is a quick chord (a one-beat passing chord is not: detected beats are not exact) */
const QUICK_BEATS = 0.75

type Change = { t: number; name: string; end?: number; key?: string }
type Section = { t: number; label: string }

export function chartFromAnalysis(a: SongAnalysis, opts: BuildOptions = {}): string {
  const level = opts.level ?? 'simple'
  const maxWords = Math.max(4, opts.maxWords ?? 10)
  const key = parseKey(a.key)
  // a chord is spelled for the key in force where it starts (a key marker moves it)
  const spell = (name: string, t: number) => {
    const k = parseKey(keyAt(a, t)) ?? key
    return k ? respellChord(name, prefersFlats(k)) : name
  }
  const spelled: Change[] = []
  for (const c of chordChanges(a, level)) {
    const name = spell(c.name, c.t)
    const marker = keyMarkerAt(a, c.t)
    const last = spelled[spelled.length - 1]
    if (last?.name !== name || marker) spelled.push({ t: c.t, name, end: c.end, ...(marker ? { key: marker.key } : {}) })
    else last.end = c.end
  }
  // a chord placed by hand in the Lyrics view is wanted on the sheet, however short it is
  const placed = a.lines.flatMap((l) => (l.places ?? []).map((p) => p.t))
  // a chord that starts a key carries the key in its name until the text is written (see placeKeys)
  const changes = (opts.quickChords ? spelled : withoutQuick(spelled, (QUICK_BEATS * 60) / (a.bpm > 0 ? a.bpm : 100), placed)).map((c) => (c.key ? { ...c, name: `${KEY_OPEN}${c.key}${KEY_CLOSE}${c.name}` } : c))
  const lines = a.lines
    .map((l) => l.words.map((w, k): Word => ({ ...w, w: clean(w.w), places: (l.places ?? []).filter((p) => p.w === k).map((p) => ({ t: p.t, c: p.c })) })).filter((w) => w.w !== ''))
    .filter((words) => words.length > 0)
    .flatMap((words) => split(words, maxWords))
    .sort((x, y) => x[0].t - y[0].t)
  const sections: Section[] = [...a.sections].sort((x, y) => x.t - y.t)
  if (sections.length === 0) sections.push({ t: 0, label: 'Song' })

  const out: string[] = []
  if (opts.title?.trim()) out.push(`{title: ${oneLine(opts.title)}}`)
  if (opts.artist?.trim()) out.push(`{artist: ${oneLine(opts.artist)}}`)
  const keyText = key ? keyName(key) : a.key.trim()
  if (keyText) out.push(`{key: ${keyText}}`)

  // a song whose Lyrics view was laid out by hand: the chart is that layout
  if (a.layout?.length) {
    layoutBlocks(resolveRows(a, level), (n, t) => withKey(a, spell(n, t), t), out)
    return placeKeys(out, key ? keyName(key) : '').join('\n') + '\n'
  }
  // each line and chord belongs to the last section starting at or before it (the first one gets
  // what comes before it); a chord counts from slightly earlier, as it is played for the next word
  const sectionOf = (t: number) => {
    let i = 0
    while (i + 1 < sections.length && sections[i + 1].t <= t + 1e-3) i++
    return i
  }
  let ci = 0
  let li = 0
  sections.forEach((section, si) => {
    const sectionLines: Word[][] = []
    while (li < lines.length && sectionOf(lines[li][0].t) <= si) sectionLines.push(lines[li++])
    const sectionChords: Change[] = []
    while (ci < changes.length && sectionOf(changes[ci].t + LEAD) <= si) sectionChords.push(changes[ci++])

    const body = sectionBody(sectionLines, sectionChords, (t) => changes[lastAt(changes, t + 0.05)]?.name ?? '')
    const kind = blockKind(section.label, sectionLines.length > 0)
    if (out.length > 0) out.push('')
    out.push(kind ? `{start_of_${kind}: ${oneLine(section.label)}}` : `{comment: ${oneLine(section.label)}}`)
    out.push(`{cue: ${cueTime(section.t)}}`)
    out.push(...body)
    if (kind) out.push(`{end_of_${kind}}`)
  })
  return placeKeys(out, key ? keyName(key) : '').join('\n') + '\n'
}
// marks a chord name as the start of a key until the text is written (characters no chart or word can hold)
const KEY_OPEN = '\u0001'
const KEY_CLOSE = '\u0002'
/** A chord name as written for the layout's rows: with its key when a key marker starts at `t`. */
function withKey(a: SongAnalysis, spelled: string, t: number): string {
  const marker = keyMarkerAt(a, t)
  return marker ? `${KEY_OPEN}${marker.key}${KEY_CLOSE}${spelled}` : spelled
}
/**
 * Turns the key marks in the written lines into `{key: A}` lines in front of their chord (splitting a line there when
 * the chord is not first on it). A mark for the key already in force is dropped (a chord held over a line is written
 * again and carries its mark again).
 */
function placeKeys(lines: string[], first: string): string[] {
  const out: string[] = []
  let running = first
  for (const line of lines) {
    let rest = line
    for (let m = markIn(rest); m; m = markIn(rest)) {
      const head = rest.slice(0, m.index)
      const tail = '[' + rest.slice(m.index + m[0].length)
      if (m[1] === running) {
        rest = head + tail
        continue
      }
      running = m[1]
      if (head.trim()) out.push(head.trimEnd())
      out.push(`{key: ${m[1]}}`)
      rest = tail
    }
    out.push(rest)
  }
  return out
}
const markIn = (s: string) => new RegExp(`\\[${KEY_OPEN}([^${KEY_CLOSE}]*)${KEY_CLOSE}`).exec(s)

/** The rows of the Lyrics view as blocks of the chart: a heading, its cue, and a line for each row. */
function layoutBlocks(rows: Row[], spell: (name: string, t: number) => string, out: string[]) {
  const groups: { label: string; t: number; rows: Row[] }[] = []
  for (const r of rows) {
    // the cue of a heading that stands for a Chords-view section is where that section starts (on its bars), never the
    // first row under it: lyric lines can be timed wrongly (typed, never tapped); a heading of the Lyrics view only, with
    // no section, starts with its first row
    if (r.kind === 'section') groups.push({ label: r.label, t: r.section ?? r.t, rows: [] })
    else {
      if (groups.length === 0) groups.push({ label: 'Song', t: r.t, rows: [] })
      groups[groups.length - 1].rows.push(r)
    }
  }
  for (const g of groups) {
    const kind = blockKind(g.label, g.rows.some((r) => r.kind === 'line'))
    if (out.length > 0) out.push('')
    out.push(kind ? `{start_of_${kind}: ${oneLine(g.label)}}` : `{comment: ${oneLine(g.label)}}`)
    out.push(`{cue: ${cueTime(g.t)}}`)
    for (const r of g.rows) {
      if (r.kind === 'chords') out.push(r.chords.map((n, i) => `[${stripMarkup(spell(n, r.starts[i]))}]`).join(' '))
      else if (r.kind === 'line') out.push(r.tokens.map((tk) => wordText(tk, spell)).filter((w) => w !== '').join(' '))
    }
    if (kind) out.push(`{end_of_${kind}}`)
  }
}
/** A section's lines: chord-only lines for what is played between sung lines, then each sung line. */
function sectionBody(lines: Word[][], chords: Change[], sounding: (t: number) => string): string[] {
  const out: string[] = []
  const chordLines = (names: string[]) => {
    for (let i = 0; i < names.length; i += PER_LINE) out.push(names.slice(i, i + PER_LINE).map((n) => `[${n}]`).join(' '))
  }
  let ci = 0
  // the last chord written in this section ("" before the first)
  let last = ''
  for (const words of lines) {
    const start = words[0].t
    const end = words[words.length - 1].end
    const gap: string[] = []
    while (ci < chords.length && chords[ci].t + LEAD < start) gap.push(chords[ci++].name)
    // a lone chord before the line is the one it starts on, and is written on its first word
    if (gap.length > 1 || (gap.length === 1 && gap[0] !== sounding(start))) {
      chordLines(gap)
      last = gap[gap.length - 1]
    }
    const mine: Change[] = []
    while (ci < chords.length && chords[ci].t < end) mine.push(chords[ci++])
    const playing = sounding(start)
    const restate = playing !== last ? playing : ''
    out.push(sungLine(words, mine, restate))
    last = mine.length > 0 ? mine[mine.length - 1].name : restate || last
  }
  chordLines(chords.slice(ci).map((c) => c.name))
  return out
}

/**
 * Leaves out chords shorter than `min` seconds (to the next change); the chord before one goes on
 * through it, and joins the next when that is the same chord (A, quick G, A -> A).
 */
function withoutQuick(changes: Change[], min: number, keep: number[] = []): Change[] {
  const out: Change[] = []
  changes.forEach((c, i) => {
    const next = changes[i + 1]
    if (c.key || keep.some((t) => Math.abs(t - c.t) < 0.002)) {
      out.push(c)
      return
    }
    // quick when the next chord comes soon, or when it stops soon (a chord before the first beat, then no chord, say)
    if ((next && next.t - c.t < min) || (c.end !== undefined && c.end > c.t && c.end - c.t < min)) return
    if (out[out.length - 1]?.name !== c.name) out.push(c)
  })
  return out
}

/**
 * "[D]Words of the [G]line". A chord placed by hand goes on its letter; the others on the word sung when they start.
 * `sounding` (the chord playing, when it needs writing) goes on the first word when no change falls there.
 */
function sungLine(words: Word[], chords: Change[], sounding: string): string {
  type Spot = { name: string; t: number; pos?: number }
  const at = words.map((): Spot[] => [])
  for (const c of chords) {
    const j = words.findIndex((w) => w.places?.some((p) => Math.abs(p.t - c.t) < 0.002))
    if (j >= 0) at[j].push({ name: c.name, t: c.t, pos: words[j].places!.find((p) => Math.abs(p.t - c.t) < 0.002)!.c })
    else at[wordFor(words, c.t)].push({ name: c.name, t: c.t })
  }
  if (at[0].length === 0 && sounding) at[0].push({ t: words[0].t, name: sounding })
  return words
    .map((w, i) => {
      const text = w.w
      // the first chord by timing goes in front of the word; later changes inside a held word where they fall in it
      // (or after a one-letter word)
      let timed = 0
      const spots = at[i]
        .map((c) => {
          if (c.pos !== undefined) return { ...c, pos: Math.min(c.pos, text.length) }
          if (timed++ === 0) return { ...c, pos: 0 }
          const share = w.end > w.t ? (c.t - w.t) / (w.end - w.t) : 1
          return { ...c, pos: text.length < 2 ? text.length : Math.min(text.length - 1, Math.max(1, Math.round(share * text.length))) }
        })
        .sort((x, y) => x.pos - y.pos || x.t - y.t)
      let out = ''
      let from = 0
      for (const c of spots) {
        out += `${text.slice(from, c.pos)}[${c.name}]`
        from = c.pos
      }
      return out + text.slice(from)
    })
    .join(' ')
}

/** The word a chord change is played on: the one starting nearest to it, at most LEAD after it (the first word for a change at or before the line starts). */
function wordFor(words: Word[], t: number): number {
  if (t <= words[0].t + 0.05) return 0
  const j = Math.max(0, lastAt(words, t + LEAD))
  return j > 0 && Math.abs(words[j - 1].t - t) < Math.abs(words[j].t - t) ? j - 1 : j
}

/** Splits a long line at its longest pause, keeping at least 3 words on each side, until every part fits. */
function split(words: Word[], max: number): Word[][] {
  if (words.length <= max) return [words]
  let best = 3
  let bestGap = -Infinity
  for (let i = 3; i <= words.length - 3; i++) {
    // pauses near the middle win ties, so the halves come out even
    const gap = words[i].t - words[i - 1].end - Math.abs(i - words.length / 2) * 1e-3
    if (gap > bestGap) {
      bestGap = gap
      best = i
    }
  }
  return [...split(words.slice(0, best), max), ...split(words.slice(best), max)]
}

/** ChordPro block for a section label; null for an instrumental part, written as a comment. */
function blockKind(label: string, sung: boolean): string | null {
  if (/^pre/i.test(label)) return 'verse'
  if (/chorus/i.test(label)) return 'chorus'
  if (/bridge/i.test(label)) return 'bridge'
  if (/verse/i.test(label)) return 'verse'
  return sung ? 'verse' : null
}

/** Index of the last item starting at or before `t` (-1 before the first). */
function lastAt<T extends { t: number }>(items: T[], t: number): number {
  let i = -1
  while (i + 1 < items.length && items[i + 1].t <= t + 1e-3) i++
  return i
}

/** "1:05.3", as "Mark cue" writes it. */
function cueTime(t: number): string {
  const s = Math.max(0, Math.round(t * 10) / 10)
  const m = Math.floor(s / 60)
  return `${m}:${(s - m * 60).toFixed(1).padStart(4, '0')}`
}

/** Brackets and braces would be read as chords or directives. */
const clean = (w: string) => w.replace(/[[\]{}]/g, '').trim()
const oneLine = (s: string) => s.replace(/[{}\n\r]/g, ' ').trim()
