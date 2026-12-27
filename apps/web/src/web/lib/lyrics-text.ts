/**
 * The Lyrics view as ChordPro text, and back. The text holds words, line breaks, headings and where each chord bracket
 * sits; it never holds timing. Saving it keeps the timing of the words that stay, and never changes the song's chords or
 * sections: a bracket must stand for the chord change it sits at, in time order, and each Chords-view section must have
 * its heading (its name), in time order, or the text is refused. Other headings are the Lyrics view's own.
 *
 * A key change is a `{key: A}` line right above the row (or line) whose first chord it starts at, as in a chart; a change
 * in the middle of a row is `{key: A}` right before its bracket. The chords after it count from that key. Saving the text
 * sets, moves or removes the key markers (`SongAnalysis.keys`) to match. A `{key: X}` for the key already in force is
 * not a change: it adds nothing (a marker that was already there stays, so saving unchanged text changes nothing).
 */
import { keyMarkerAt, type KeyMarker, type LayoutRow, type Line, type SongAnalysis, type Word } from './analysis'
import { matchWords, spreadWords } from './analysis-edit'
import { keyName, parseKey } from './chords'
import { stripMarkup, wordText, type Row } from './lyric-rows'
/** The most text, and the most rows, that are read. */
const MAX_TEXT = 200_000
const MAX_ROWS = 2000
/** A word with no timed neighbour after it is taken to last this long (seconds). */
const NEW_WORD_SECONDS = 0.5
export interface TextError {
  /** 1-based line of the text */
  line: number
  message: string
}
export type ApplyResult = { ok: true; analysis: SongAnalysis } | { ok: false; errors: TextError[] }
const oneLine = (s: string) => stripMarkup(s).replace(/\s+/g, ' ').trim() || 'Section'
/**
 * The text of the rows: a heading as `{comment: X}` (a blank line before all but the first), a row of chords as brackets, a
 * sung line as words. With the song (`a`), each key marker is a `{key: X}` line above the row it starts in, or in front of
 * its bracket when it is not the row's first chord.
 */
export function lyricsToText(rows: Row[], a?: SongAnalysis): string {
  const out: string[] = []
  const marker = (t: number): KeyMarker | undefined => (a ? keyMarkerAt(a, t) : undefined)
  const directive = (m: KeyMarker) => `{key: ${m.key}}`
  for (const r of rows) {
    if (r.kind === 'section') {
      if (out.length > 0) out.push('')
      out.push(`{comment: ${oneLine(r.label)}}`)
    } else if (r.kind === 'chords') {
      const head = marker(r.starts[0])
      if (head) out.push(directive(head))
      out.push(
        r.chords
          .map((n, i) => {
            const m = i > 0 ? marker(r.starts[i]) : undefined
            return `${m ? directive(m) : ''}[${stripMarkup(n)}]`
          })
          .join(' '),
      )
    } else {
      const first = r.tokens.find((tk) => tk.chords.length > 0)?.chords[0]
      const head = first ? marker(first.t) : undefined
      if (head) out.push(directive(head))
      const before = (t: number) => {
        const m = t === first?.t ? undefined : marker(t)
        return m ? directive(m) : ''
      }
      out.push(r.tokens.map((tk) => wordText(tk, undefined, before)).join(' '))
    }
  }
  return out.join('\n')
}
/** A bracket in the text: the chord, and the key that starts at it (a `{key}` before it) */
type Mention = { name: string; key?: string }
type SungWord = { w: string; spots: (Mention & { c: number })[] }
type Parsed =
  | { kind: 'h'; label: string; line: number }
  | { kind: 'k'; key: string; line: number }
  | { kind: 'c'; names: Mention[]; line: number }
  | { kind: 'l'; words: SungWord[]; line: number }
type Tok = { t: 'letter'; ch: string } | { t: 'space' } | ({ t: 'chord' } & Mention)
/** The key a `{key: X}` names, in its usual spelling; null when it is not one. */
const keyOf = (text: string): string | null => {
  const k = parseKey(text.trim())
  return k ? keyName(k) : null
}
const HEADINGS = new Set(['comment', 'c', 'start_of_verse', 'start_of_chorus', 'start_of_bridge'])
const IGNORED = new Set(['end_of_verse', 'end_of_chorus', 'end_of_bridge', 'cue'])
/** A row of text as words, spaces and brackets; the problem when it has an unbalanced or empty bracket. */
function tokenise(row: string): Tok[] | string {
  const out: Tok[] = []
  let key: string | undefined
  for (let i = 0; i < row.length; i++) {
    const ch = row[i]
    if (ch === '[') {
      const close = row.indexOf(']', i + 1)
      const open = row.indexOf('[', i + 1)
      if (close < 0) return 'unbalanced [: it needs a ] after it'
      if (open >= 0 && open < close) return 'a [ inside a bracket'
      const name = row.slice(i + 1, close).trim()
      if (!name) return 'empty bracket []'
      out.push({ t: 'chord', name, ...(key ? { key } : {}) })
      key = undefined
      i = close
    } else if (ch === '{') {
      const close = row.indexOf('}', i + 1)
      const m = close < 0 ? null : /^\s*key\s*:(.*)$/i.exec(row.slice(i + 1, close))
      if (!m) return 'braces { } are for headings and key changes, on a row of their own'
      const named = keyOf(m[1])
      if (!named) return `{key: ${m[1].trim()}} is not a key (like A, Bb or F#m)`
      if (row[close + 1] !== '[' || key) return 'a {key} in a row must be right in front of the chord it starts at'
      key = named
      i = close
    } else if (ch === ']') return 'unbalanced ]: it needs a [ before it'
    else if (ch === '}') return 'braces { } are for headings and key changes, on a row of their own'
    else if (/\s/.test(ch)) out.push({ t: 'space' })
    else out.push({ t: 'letter', ch })
  }
  return out
}
/**
 * A bracket in the middle of a word sits before the letter after it. At the start of a word it sits before that word;
 * before a space or at the end of a row it goes with the next word, and with the last letter of the last word when no
 * word follows.
 */
function rowOf(toks: Tok[], line: number): Parsed {
  const words: SungWord[] = []
  let cur: SungWord | null = null
  let pending: Mention[] = []
  const letterAfter = (i: number) => {
    for (let k = i + 1; k < toks.length; k++) {
      if (toks[k].t === 'letter') return true
      if (toks[k].t === 'space') return false
    }
    return false
  }
  toks.forEach((tk, i) => {
    if (tk.t === 'space') cur = null
    else if (tk.t === 'letter') {
      if (!cur) {
        cur = { w: '', spots: pending.map((m) => ({ ...m, c: 0 })) }
        words.push(cur)
        pending = []
      }
      cur.w += tk.ch
    } else if (cur && letterAfter(i)) cur.spots.push({ name: tk.name, ...(tk.key ? { key: tk.key } : {}), c: cur.w.length })
    else pending.push({ name: tk.name, ...(tk.key ? { key: tk.key } : {}) })
  })
  if (words.length === 0) return { kind: 'c', names: pending, line }
  const last = words[words.length - 1]
  for (const m of pending) last.spots.push({ ...m, c: last.w.length - 1 })
  for (const w of words) w.spots.sort((x, y) => x.c - y.c)
  return { kind: 'l', words, line }
}
/** A row of the text that stays a row: the key lines have moved onto their chords. */
type Placed = Exclude<Parsed, { kind: 'k' }>
function parse(text: string): { rows: Placed[]; errors: TextError[] } {
  const rows: Parsed[] = []
  const errors: TextError[] = []
  text.split('\n').forEach((raw, i) => {
    const line = i + 1
    const row = raw.trim()
    if (!row) return
    if (rows.length >= MAX_ROWS) {
      if (rows.length === MAX_ROWS) errors.push({ line, message: `more than ${MAX_ROWS} rows` })
      rows.push({ kind: 'c', names: [], line })
      return
    }
    if (row.startsWith('{') && !/^\{\s*key\s*:[^}]*\}\s*\[/i.test(row)) {
      const m = /^\{\s*([A-Za-z_]+)\s*(?::(.*))?\}$/.exec(row)
      if (!m || (m[2] ?? '').includes('{')) return void errors.push({ line, message: 'unbalanced { }' })
      const name = m[1].toLowerCase()
      if (HEADINGS.has(name)) rows.push({ kind: 'h', label: oneLine(m[2] ?? ''), line })
      else if (name === 'key') {
        const key = keyOf(m[2] ?? '')
        if (key) rows.push({ kind: 'k', key, line })
        else errors.push({ line, message: `{key: ${(m[2] ?? '').trim()}} is not a key (like A, Bb or F#m)` })
      }
      else if (!IGNORED.has(name)) errors.push({ line, message: `unknown directive {${name}}` })
      return
    }
    const toks = tokenise(row)
    if (typeof toks === 'string') return void errors.push({ line, message: toks })
    rows.push(rowOf(toks, line))
  })
  if (errors.length === 0) errors.push(...keysToChords(rows))
  return { rows: rows.filter((r): r is Placed => r.kind !== 'k'), errors }
}
/** The brackets of a row in the order the song's chord changes take them. */
const mentionsOf = (r: Parsed): Mention[] => (r.kind === 'c' ? r.names : r.kind === 'l' ? r.words.flatMap((w) => w.spots) : [])
/** A `{key}` row starts at the next chord in the text: it moves onto that bracket (and the row goes). The problems are a key with no chord after it, or two on one chord. */
function keysToChords(rows: Parsed[]): TextError[] {
  const errors: TextError[] = []
  let waiting: { key: string; line: number } | null = null
  for (const r of rows) {
    if (r.kind === 'k') {
      if (waiting) errors.push({ line: r.line, message: `two key changes for one chord ({key: ${waiting.key}} on line ${waiting.line})` })
      else waiting = r
      continue
    }
    const first = mentionsOf(r)[0]
    if (!waiting || !first) continue
    if (first.key) errors.push({ line: waiting.line, message: `two key changes for one chord ({key: ${first.key}} on line ${r.line})` })
    else first.key = waiting.key
    waiting = null
  }
  if (waiting) errors.push({ line: waiting.line, message: `{key: ${waiting.key}} has no chord after it` })
  return errors
}
const clock = (t: number) => `${Math.floor(t / 60)}:${String(Math.floor(t % 60)).padStart(2, '0')}`
/** The first place where the brackets, in order, are not the song's chord changes, in order. */
function chordError(rows: Parsed[], names: { t: number; name: string }[]): TextError | null {
  let n = 0
  for (const r of rows) {
    const found = mentionsOf(r).map((m) => m.name)
    for (const name of found) {
      const want = names[n]
      if (!want) return { line: r.line, message: `no chord change for [${name}] (the song has ${names.length})` }
      if (want.name.trim() !== name) return { line: r.line, message: `chord ${n + 1} is [${name}], the song has ${want.name} at ${clock(want.t)}` }
      n++
    }
  }
  if (n < names.length) {
    const missing = names.length - n
    return { line: rows[rows.length - 1]?.line ?? 1, message: `${missing} ${missing === 1 ? 'chord is' : 'chords are'} missing; next is ${names[n].name} at ${clock(names[n].t)}` }
  }
  return null
}
const sameKey = (x: string, y: string) => {
  const p = parseKey(x)
  const q = parseKey(y)
  return !!p && !!q && p.tonic === q.tonic && p.minor === q.minor
}
/** The key markers the text says, in time order: a `{key}` for the key already in force is no change (a marker that is already there stays). */
function markersOf(a: SongAnalysis, rows: Parsed[], names: { t: number }[]): KeyMarker[] {
  const out: KeyMarker[] = []
  let now = a.key
  let n = 0
  for (const r of rows) {
    for (const m of mentionsOf(r)) {
      const t = names[n++].t
      if (!m.key) continue
      if (!sameKey(m.key, now)) {
        out.push({ t, key: m.key })
        now = m.key
      } else {
        const had = keyMarkerAt(a, t)
        if (had && sameKey(had.key, m.key)) out.push(had)
      }
    }
  }
  return out
}
const sameLabel = (x: string, y: string) => x.trim().toLowerCase() === y.trim().toLowerCase()
/**
 * The section each heading stands for (its start), or false for a heading of the Lyrics view only: the headings with a
 * section's name are that section, the n-th such heading the n-th section in time order. An error when a section has no
 * heading (sections are named and timed in the Chords view; here they can only move).
 */
function sectionsOf(rows: Parsed[], sections: { t: number; label: string }[]): { of: Map<number, number | false>; error: TextError | null } {
  const secs = [...sections].sort((x, y) => x.t - y.t)
  const of = new Map<number, number | false>()
  let n = 0
  rows.forEach((r, i) => {
    if (r.kind !== 'h') return
    if (n < secs.length && sameLabel(r.label, secs[n].label)) of.set(i, secs[n++].t)
    else of.set(i, false)
  })
  if (n < secs.length) {
    const s = secs[n]
    // its heading is there, but not where the sections' time order wants it
    const later = rows.some((r) => r.kind === 'h' && sameLabel(r.label, s.label))
    return {
      of,
      error: {
        line: rows.find((r) => r.kind === 'h')?.line ?? rows[0]?.line ?? 1,
        message: `the section "${s.label}" (at ${clock(s.t)}) has no heading${later ? ' in its place: the sections must come in time order' : ''}; sections are named in the Chords view`,
      },
    }
  }
  return { of, error: null }
}
type Timed = { t: number; end: number; doubt?: number }
/** A time for each new word: the old word it matches keeps its time, and the new words between get the time between their neighbours. */
function timeWords(a: SongAnalysis, words: string[], firstChord: number, lineOf: number[]): Timed[] {
  const old = a.lines.flatMap((l) => l.words)
  const unique = (prefix: string, w: string, i: number) => (/[\p{L}\p{N}]/u.test(w) ? w : `${prefix}${i}`)
  // a word with no letters is never paired (every one would match every other)
  const pairs = matchWords(
    old.map((o, i) => unique('xqzo', stripMarkup(o.w), i)),
    words.map((w, i) => unique('xqzn', w, i)),
  )
  const timed = new Array<Timed | null>(words.length).fill(null)
  for (let k = 0; k < words.length; ) {
    const p = pairs[k]
    if (!p) {
      k++
      continue
    }
    let j = k + 1
    while (j < words.length && pairs[j]?.[0] === p[0] && pairs[j]?.[1] === p[1]) j++
    const t = old[p[0]].t
    const end = Math.max(t, old[p[1] - 1].end)
    if (j - k === 1) {
      const same = p[1] - p[0] === 1 && stripMarkup(old[p[0]].w) === words[k]
      timed[k] = { t, end, ...(same && old[p[0]].doubt !== undefined ? { doubt: old[p[0]].doubt } : {}) }
    } else spreadWords(words.slice(k, j), t, end, true).forEach((w, m) => (timed[k + m] = { t: w.t, end: w.end }))
    k = j
  }
  if (timed.filter(Boolean).length === 0) {
    // nothing to keep (a song with no lyrics yet): one line after the other, from the first chord
    let at = firstChord
    let row = -1
    let from = 0
    for (let k = 0; k <= words.length; k++) {
      if (k < words.length && lineOf[k] === row) continue
      if (k > from) {
        const spread = spreadWords(words.slice(from, k), at, at + Math.max(1, k - from) * 0.6)
        spread.forEach((w, m) => (timed[from + m] = { t: w.t, end: w.end }))
        at = Math.max(at + 1, spread[spread.length - 1].end)
      }
      from = k
      row = lineOf[k]
    }
  }
  for (let k = 0; k < words.length; ) {
    if (timed[k]) {
      k++
      continue
    }
    let j = k
    while (j < words.length && !timed[j]) j++
    const run = words.slice(k, j)
    const prev = timed[k - 1]
    const next = timed[j]
    let spread: Word[]
    if (prev && next) spread = next.t > prev.end ? spreadWords(run, prev.end, next.t, true) : run.map((w) => ({ w, t: prev.end, end: prev.end }))
    else if (prev) spread = run.map((w, m) => ({ w, t: prev.end + m * NEW_WORD_SECONDS, end: prev.end + (m + 1) * NEW_WORD_SECONDS }))
    else spread = spreadWords(run, Math.max(0, next!.t - run.length * NEW_WORD_SECONDS), next!.t, true)
    spread.forEach((w, m) => (timed[k + m] = { t: w.t, end: w.end }))
    k = j
  }
  return timed as Timed[]
}
/**
 * The song with its lyrics and Lyrics-view layout taken from `text`. `names` are the song's chord changes as the view
 * shows them (`lyricChanges`, with the names the person sees): the n-th bracket of the text must be the n-th change.
 * Chords, sections, beats and the rest are never touched. When the text is refused, nothing changes.
 */
export function applyLyricsText(
  a: SongAnalysis,
  oldNames: { t: number; name: string }[],
  text: string,
  /** the chord changes as the view shows them for another analysis: with numbers shown they depend on the key markers */
  namesFor?: (a: SongAnalysis) => { t: number; name: string }[],
): ApplyResult {
  if (text.length > MAX_TEXT) return { ok: false, errors: [{ line: 1, message: 'the text is too long' }] }
  const { rows, errors } = parse(text)
  if (errors.length > 0) return { ok: false, errors }
  // the key markers the text says; the brackets after a changed key are then read as numbers from the new key
  let names = oldNames
  let keys: KeyMarker[] | undefined
  const count = rows.reduce((sum, r) => sum + mentionsOf(r).length, 0)
  if (count === oldNames.length) {
    keys = markersOf(a, rows, oldNames)
    if (namesFor) {
      const { keys: _old, ...rest } = a
      names = namesFor({ ...rest, ...(keys.length > 0 ? { keys } : {}) })
      if (names.length !== oldNames.length || names.some((x, i) => Math.abs(x.t - oldNames[i].t) > 1e-6)) {
        const line = rows.find((r) => mentionsOf(r).some((m) => m.key))?.line ?? 1
        return { ok: false, errors: [{ line, message: 'the key changes alter which chords count as changes; set them in the Chords view' }] }
      }
    }
  }
  const wrong = chordError(rows, names)
  if (wrong) return { ok: false, errors: [wrong] }
  const heads = sectionsOf(rows, a.sections)
  if (heads.error) return { ok: false, errors: [heads.error] }
  const sung = rows.flatMap((r, i) => (r.kind === 'l' ? r.words.map((w) => ({ w: w.w, row: i })) : []))
  const timed = timeWords(
    a,
    sung.map((x) => x.w),
    names[0]?.t ?? 0,
    sung.map((x) => x.row),
  )
  const lines: Line[] = []
  const layout: LayoutRow[] = []
  let n = 0
  let at = 0
  for (const [i, r] of rows.entries()) {
    if (r.kind === 'h') layout.push({ k: 'h', label: r.label, s: heads.of.get(i) ?? false })
    else if (r.kind === 'c') layout.push({ k: 'c', starts: r.names.map(() => names[n++].t) })
    else {
      const words: Word[] = r.words.map((w) => {
        const t = timed[at++]
        return { w: w.w, t: t.t, end: t.end, ...(t.doubt !== undefined ? { doubt: t.doubt } : {}) }
      })
      const spots = r.words.flatMap((w, k) => w.spots.map((s) => ({ t: names[n++].t, w: k, c: s.c })))
      layout.push({ k: 'l', line: lines.length, spots })
      lines.push({ t: words[0].t, end: Math.max(...words.map((w) => w.end)), words })
    }
  }
  const { layout: _old, keys: _oldKeys, ...rest } = a
  return { ok: true, analysis: { ...rest, ...(keys && keys.length > 0 ? { keys } : {}), lines, ...(layout.length > 0 ? { layout } : {}) } }
}
