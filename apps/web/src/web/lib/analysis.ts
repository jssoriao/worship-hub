/**
 * The song analysis for the player (see dev/analysis.ts for where it comes from): chords on the
 * beat grid, sections, and lyrics with a time per word. Times here are seconds.
 */
import { songFile } from './api'
import { isOffline, readSaved, savedKey, timeoutSignal, writeSaved } from './saved'
import { chordNumber, keyName, parseKey, prefersFlats, shiftKey, transposeChord } from './chords'

export type ChordLevel = 'basic' | 'simple' | 'complex'

export interface Chord {
  t: number
  end: number
  basic: string
  simple: string
  complex: string
  /** bass note when it is not the root ("" otherwise) */
  bass: string
}
export interface Beat {
  t: number
  /** beat in the bar, 1 starts a bar */
  n: number
}
export interface Word {
  w: string
  t: number
  end: number
  /** the speech-to-text's score (0..1) when it was unsure of this word; none once it is sure or a person has checked it */
  doubt?: number
}
export interface Line {
  t: number
  end: number
  words: Word[]
  /**
   * Where chords sit over this line in the Lyrics view (and in a chart built from it), chosen by hand: the chord that
   * starts at `t` (seconds, a chord's start) sits over letter `c` of word `w`. Only the look: the chord's timing is not
   * changed. Chords without one sit over the word being sung when they start.
   */
  places?: ChordPlace[]
}
/** A chord placed by hand over a letter of a lyric line (see Line.places). */
export interface ChordPlace {
  t: number
  w: number
  c: number
}
/**
 * One row of the Lyrics view as the song's editors laid it out (see lyric-layout.ts): a heading, a row of chords with
 * no words, or a sung line with its chords over letters. Chords are tied to a row by the time they start, never by name.
 */
export type LayoutRow =
  /**
   * a heading. `s`: the start (seconds) of the Chords-view section it stands for (it shows that section's name and
   * goes when the section goes); false: a heading of the Lyrics view only; absent (saved before sections were tied):
   * matched to the sections by name, in time order
   */
  | { k: 'h'; label: string; s?: number | false }
  /** `starts`: the start times (seconds) of the chord changes on this row */
  | { k: 'c'; starts: number[] }
  /** line `line` of `SongAnalysis.lines`; the chord starting at `t` sits over letter `c` of word `w` */
  | { k: 'l'; line: number; spots: { t: number; w: number; c: number }[] }
/**
 * "A new key starts here": from the chord that starts at `t` (seconds) the chords count from `key` ("A", "F#m": the song
 * key's rules) until the next marker. Tied to a chord by its start time, never by its name.
 */
export interface KeyMarker {
  t: number
  key: string
}
export interface SongAnalysis {
  key: string
  bpm: number
  beats: Beat[]
  chords: Chord[]
  sections: { t: number; end: number; label: string }[]
  lines: Line[]
  /** how many bars of chords with no words (an intro, an instrumental) go on one row of the Lyrics view; 2 when not set */
  barsPerLine?: BarsPerLine
  /** how the Lyrics view is laid out, when someone has edited it as text; without it the view is built from the timing */
  layout?: LayoutRow[]
  /** where the song changes key (a modulation), by time; before the first one the chords count from `key` */
  keys?: KeyMarker[]
  /** an editor marked it finished: the apps draw the song's chart from it instead of chart.pro */
  chartReady?: boolean
}
/** The choices for `barsPerLine`. */
export const BARS_PER_LINE = [1, 2, 4] as const
export type BarsPerLine = (typeof BARS_PER_LINE)[number]

type Raw = {
  key?: unknown
  bpm?: unknown
  beats?: unknown
  chords?: unknown
  sections?: unknown
  lines?: unknown
  barsPerLine?: unknown
  layout?: unknown
  keys?: unknown
  chartReady?: unknown
}
const arr = (v: unknown): unknown[][] => (Array.isArray(v) ? v.filter((x): x is unknown[] => Array.isArray(x)) : [])
const sec = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v / 1000 : 0)
const finite = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v)
const str = (v: unknown) => (typeof v === 'string' ? v : '')

/** The song's analysis, or null when it has none (or it cannot be read). */
export async function fetchAnalysis(id: string): Promise<SongAnalysis | null> {
  return getAnalysis(songFile(id, 'analysis.json'), savedKey.analysis(id))
}

/** An earlier version of the song's analysis (see listVersions in analysis-edit.ts). */
export async function fetchAnalysisVersion(id: string, file: string): Promise<SongAnalysis | null> {
  return getAnalysis(songFile(id, 'analysis', 'history', file))
}

/** `saved`: where to keep what loads, and to read it from with no network (a song's current analysis only). */
async function getAnalysis(url: string, saved?: string): Promise<SongAnalysis | null> {
  let res: Response
  const wait = timeoutSignal(8000) // a router with no internet can leave a request hanging
  try {
    res = await fetch(url, { cache: 'no-store', signal: saved ? wait.signal : undefined })
  } catch (e) {
    const copy = saved && (wait.timedOut() || isOffline(e)) ? await readSaved<Raw>(saved) : undefined
    return copy ? parseAnalysis(copy.value) : null
  } finally {
    wait.done()
  }
  if (!res.ok) return null
  const raw = (await res.json().catch(() => null)) as Raw | null
  if (raw && saved) void writeSaved(saved, raw)
  return raw ? parseAnalysis(raw) : null
}

/** The analysis from its stored form (see toStored in analysis-edit.ts). */
export function parseAnalysis(raw: Raw): SongAnalysis {
  return {
    key: str(raw.key),
    bpm: typeof raw.bpm === 'number' ? raw.bpm : 0,
    beats: arr(raw.beats).map((b) => ({ t: sec(b[0]), n: Number(b[1]) || 1 })),
    chords: arr(raw.chords).map((c) => ({ t: sec(c[0]), end: sec(c[1]), basic: str(c[2]), simple: str(c[3]), complex: str(c[4]), bass: str(c[5]) })),
    sections: arr(raw.sections).map((s) => ({ t: sec(s[0]), end: sec(s[1]), label: str(s[2]) || 'Section' })),
    lines: arr(raw.lines).map((l) => ({
      t: sec(l[0]),
      end: sec(l[1]),
      words: arr(l[2]).map((w) => ({ w: str(w[0]), t: sec(w[1]), end: sec(w[2]), ...(typeof w[3] === 'number' ? { doubt: w[3] / 100 } : {}) })),
      ...placesOf(l[3]),
    })),
    ...(BARS_PER_LINE.includes(raw.barsPerLine as BarsPerLine) ? { barsPerLine: raw.barsPerLine as BarsPerLine } : {}),
    ...layoutOf(raw.layout),
    ...keysOf(raw.keys),
    ...(raw.chartReady === true ? { chartReady: true } : {}),
  }
}
const MAX_KEYS = 100
/** The stored key markers, [[ms, "A"]...], as `{ keys }` in time order; markers that are not a time and a key are dropped. */
function keysOf(v: unknown): { keys?: KeyMarker[] } {
  if (!Array.isArray(v)) return {}
  const keys = v
    .slice(0, MAX_KEYS)
    .flatMap((k) => {
      const key = Array.isArray(k) && finite(k[0]) && typeof k[1] === 'string' ? parseKey(k[1]) : null
      return key ? [{ t: (k as [number, string])[0] / 1000, key: keyName(key) }] : []
    })
    .sort((x, y) => x.t - y.t)
  return keys.length > 0 ? { keys } : {}
}
/** How close a marker's time must be to a chord's start to belong to it. */
export const KEY_EPS = 0.05
/** The marker that starts at the chord starting at `t`, if there is one. */
export function keyMarkerAt(a: SongAnalysis, t: number): KeyMarker | undefined {
  return a.keys?.find((k) => Math.abs(k.t - t) < KEY_EPS)
}
/** The key in force for the chord starting at `t`: the last marker at or before it, else the song's key. */
export function keyAt(a: SongAnalysis, t: number): string {
  let key = a.key
  for (const k of a.keys ?? []) if (k.t <= t + KEY_EPS) key = k.key
  return key
}
const MAX_LAYOUT_ROWS = 2000
const MAX_SPOTS = 20
const count = (v: unknown): v is number => typeof v === 'number' && Number.isInteger(v) && v >= 0
/**
 * The stored layout, ["h", label, section ms | false] / ["c", [ms...]] / ["l", line, [[ms, word, letter]...]], as `{ layout }`. Rows that do
 * not make sense are dropped one by one; nothing is returned when none are left.
 */
function layoutOf(v: unknown): { layout?: LayoutRow[] } {
  if (!Array.isArray(v)) return {}
  const rows: LayoutRow[] = []
  for (const r of v.slice(0, MAX_LAYOUT_ROWS)) {
    if (!Array.isArray(r)) continue
    if (r[0] === 'h' && typeof r[1] === 'string') rows.push({ k: 'h', label: r[1], ...(finite(r[2]) ? { s: (r[2] as number) / 1000 } : r[2] === false ? { s: false as const } : {}) })
    else if (r[0] === 'c' && Array.isArray(r[1]) && r[1].every(finite)) rows.push({ k: 'c', starts: (r[1] as number[]).map((x) => x / 1000) })
    else if (r[0] === 'l' && count(r[1]) && Array.isArray(r[2])) {
      const spots = r[2].slice(0, MAX_SPOTS).flatMap((p) => (Array.isArray(p) && finite(p[0]) && count(p[1]) && count(p[2]) ? [{ t: p[0] / 1000, w: p[1], c: p[2] }] : []))
      rows.push({ k: 'l', line: r[1], spots })
    }
  }
  return rows.length > 0 ? { layout: rows } : {}
}

/** A line's stored places, [[chord ms, word, letter]], as `{ places }` (nothing when it has none). */
function placesOf(v: unknown): { places?: ChordPlace[] } {
  const places = arr(v).flatMap((p) => (p.length >= 3 && p.every((x) => typeof x === 'number' && Number.isFinite(x)) ? [{ t: (p[0] as number) / 1000, w: Math.max(0, Math.floor(p[1] as number)), c: Math.max(0, Math.floor(p[2] as number)) }] : []))
  return places.length > 0 ? { places } : {}
}
/** The hand-placed spot of the chord starting at `t` in this line, if it has one. */
export const placeOf = (line: Line, t: number) => line.places?.find((p) => Math.abs(p.t - t) < 0.002)
const NO_CHORD = /^(N|N\.C\.?|X)?$/i

/** A chord's name at a detail level, with its bass note (G/B) except at the basic level. "" = no chord. */
export function chordName(c: Chord | undefined, level: ChordLevel): string {
  if (!c) return ''
  const name = c[level] || c.simple || c.basic
  if (NO_CHORD.test(name)) return ''
  if (level === 'basic' || !c.bass) return name
  const root = /^[A-G][#b]?/.exec(name)?.[0]
  return root && root !== c.bass ? `${name}/${c.bass}` : name
}

/** Index of the last item whose `t` is at or before `time` (-1 before the first). Items sorted by t. */
export function indexAt<T extends { t: number }>(items: T[], time: number): number {
  let lo = 0
  let hi = items.length - 1
  let found = -1
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    if (items[mid].t <= time + 1e-3) {
      found = mid
      lo = mid + 1
    } else hi = mid - 1
  }
  return found
}

/** The chord sounding at `time`. */
export function chordAt(a: SongAnalysis, time: number): Chord | undefined {
  const i = indexAt(a.chords, time)
  return i >= 0 && time < a.chords[i].end + 0.05 ? a.chords[i] : undefined
}

/** Bars: the beats grouped from each beat 1 to the next. */
/** How long beat `i` lasts, in seconds: to the next beat (the last beat lasts as long as the one before it). */
export function beatLength(beats: Beat[], i: number): number {
  const next = beats[i + 1]
  const gap = next ? next.t - beats[i].t : i > 0 ? beats[i].t - beats[i - 1].t : 0.5
  return gap > 0 ? gap : 0.5
}
/** The moment half way through beat `i`: the "and" of the beat, where a chord can change between two beats. */
export const halfBeatTime = (beats: Beat[], i: number): number => beats[i].t + beatLength(beats, i) / 2
// A chord that starts between these shares of a beat is "on the half beat". Chords found by listening start within
// the first 30% of a beat (they follow the beat grid), so only chords put there by hand show up this way.
const HALF_FROM = 0.3
const HALF_TO = 0.7
/** The chord that starts on the half beat of beat `i` (a change between two beats), if there is one. */
export function halfBeatChord(a: SongAnalysis, beats: Beat[], i: number): Chord | undefined {
  const t = beats[i].t
  const len = beatLength(beats, i)
  const c = a.chords[indexAt(a.chords, t + HALF_TO * len)]
  return c && c.t > t + HALF_FROM * len ? c : undefined
}
export function barsOf(beats: Beat[]): Beat[][] {
  const bars: Beat[][] = []
  for (const b of beats) {
    if (b.n === 1 || bars.length === 0) bars.push([b])
    else bars[bars.length - 1].push(b)
  }
  return bars
}

/**
 * The chord changes from `time` on, by name at this level (repeats of the same name are one
 * change, unless a new key starts there): the current one first.
 */
export function chordChanges(a: SongAnalysis, level: ChordLevel): { t: number; end: number; name: string }[] {
  const out: { t: number; end: number; name: string }[] = []
  for (const c of a.chords) {
    const name = chordName(c, level)
    if (!name) continue
    const last = out[out.length - 1]
    if (last && last.name === name && c.t - last.end < 0.3 && !keyMarkerAt(a, c.t)) last.end = c.end
    else out.push({ t: c.t, end: c.end, name })
  }
  return out
}

/** A key name moved `semitones`; unchanged when it cannot be read. */
function movedKey(name: string, semitones: number): string {
  const key = parseKey(name)
  return key ? keyName(shiftKey(key, semitones)) : name
}
/** The analysis as it reads when the song is played `semitones` higher (or lower): key and chords moved. */
export function transposeAnalysis(a: SongAnalysis, semitones: number): SongAnalysis {
  if (semitones === 0) return a
  const original = parseKey(a.key)
  const target = original ? shiftKey(original, semitones) : null
  const move = (name: string) => (name ? transposeChord(name, semitones, prefersFlats(target, name)) : name)
  return {
    ...a,
    key: target ? keyName(target) : a.key,
    ...(a.keys?.length ? { keys: a.keys.map((k) => ({ ...k, key: movedKey(k.key, semitones) })) } : {}),
    chords: a.chords.map((c) => ({ ...c, basic: move(c.basic), simple: move(c.simple), complex: move(c.complex), bass: move(c.bass) })),
  }
}
/**
 * The analysis with its chords written as Nashville numbers in the song's key (as Charts' "Numbers": degrees of the
 * major scale, minor keys counted from their relative major): F#m in A is 6m, E/G# is 5/7. Each chord counts from the key
 * in force where it starts (the song's key, or the last key marker). The bass is folded into each name, so the views show
 * it as they do for letters. Unchanged when the song's key cannot be read.
 */
export function numberAnalysis(a: SongAnalysis): SongAnalysis {
  if (!parseKey(a.key)) return a
  return {
    ...a,
    chords: a.chords.map((c) => {
      const key = parseKey(keyAt(a, c.t)) ?? parseKey(a.key)!
      const num = (level: ChordLevel) => {
        const name = chordName(c, level)
        return name ? chordNumber(name, key) : ''
      }
      return { ...c, basic: num('basic'), simple: num('simple'), complex: num('complex'), bass: '' }
    }),
  }
}
