/**
 * The chord and chart rules as data: inputs and what this code answers for them. `pnpm golden` writes it to
 * contracts/golden/chords.json, and the native apps' tests check their own versions of these rules against it, so a
 * chart shows the same chords on the web, iPhone and Android. test/golden.test.ts fails when the file is out of date.
 * Charts here are made up (the repo is public: no real song's lyrics).
 */
import { numberAnalysis, parseAnalysis, transposeAnalysis } from './analysis'
import { parseChart } from './chart'
import { resolveRows } from './lyric-layout'
import { segmentsOf } from './lyric-rows'
import { chordDisplay } from './chart-view'
import { chordNumber, keyName, numberChord, parseKey, respellChord, semitonesBetween, transposeChord } from './chords'

/** serviceKeyShift in address.ts, which cannot be loaded here (it needs the browser's audio types): the same three lines. */
function serviceKeyShift(songKey: string, serviceKey: string): number | undefined {
  const from = songKey ? parseKey(songKey) : null
  const to = serviceKey.trim() ? parseKey(serviceKey) : null
  return from && to ? semitonesBetween(from, to) : undefined
}

const KEYS = ['C', 'G', 'D', 'A', 'E', 'B', 'F#', 'Gb', 'Db', 'Ab', 'Eb', 'Bb', 'F', 'Am', 'Em', 'Bm', 'F#m', 'C#m', 'Dm', 'Gm', 'Cm', 'Fm', 'Bbm', 'Ebm', 'A major', 'B minor', 'C♯', 'nope', '']
const CHORDS = ['C', 'G/B', 'E/G#', 'F#m7', 'Bbmaj7', 'Csus4', 'D/F#', 'Ebm7b5', 'Abadd9', 'C#dim', 'N.C.', 'x2', '', 'G#m7/D#', 'B7']
const NUMBERS = ['1', '4', '5/7', '6m7', 'b7', '#4dim', '2m', 'b3', '7', '8', 'G']
const SHIFTS = [-6, -1, 1, 2, 5, 6, 12]

const CHARTS: Record<string, string> = {
  sections: [
    '{title: Morning Song}',
    '{artist: Nobody}',
    '{key: G}',
    '# a comment line',
    '{comment: Intro}',
    '[G] [C] [D]',
    '{start_of_verse: Verse 1}',
    '{cue: 0:12.5}',
    '[G]Light comes [C]over the [D]hill',
    'and [Em]stays',
    '{end_of_verse}',
    '{soc}',
    '{cue: 48}',
    '[C]Sing [G/B]now',
    '{eoc}',
    '',
    'words with no chords',
  ].join('\n'),
  keyChange: ['{key: G}', '[G] [C] [D]', '{key: A}', '[A]Up a [D]step', '{key: A}', '[E]', '{key: Bb}', '[Bb]', '{key: nope}', '[F]'].join('\n'),
  numbersTyped: ['{key: D}', '[1]One [4]four [5/7]five', '[6m7] [b7] [5-G]'].join('\n'),
  noKey: ['[Am]No key [F]given', '{key: C}', '[C]then a key'].join('\n'),
}

/** Made-up analyses as stored (times in ms): 4/4 at 120 bpm, so a beat is 500 ms and a bar 2 s. */
const beats = Array.from({ length: 48 }, (_, i) => [i * 500, (i % 4) + 1])
const chord = (t: number, end: number, name: string, bass = '') => [t, end, name, name, name, bass]
const word = (w: string, t: number) => [w, t, t + 400]
const BASE = {
  v: 1,
  key: 'G',
  bpm: 120,
  beats,
  chords: [chord(0, 2000, 'G'), chord(2000, 4000, 'C'), chord(4000, 6000, 'G'), chord(6000, 8000, 'D', 'F#'), chord(8000, 10000, 'Em'), chord(10000, 12000, 'C'), chord(12000, 14000, 'G'), chord(14000, 16000, 'D'), chord(16000, 18000, 'A'), chord(18000, 20000, 'E'), chord(20000, 24000, 'N')],
  sections: [[0, 4000, 'Intro'], [4000, 12000, 'Verse 1'], [12000, 16000, 'Chorus'], [16000, 24000, 'Chorus']],
  lines: [
    [4000, 7800, [word('Light', 4000), word('comes', 4600), word('over', 5200), word('the', 6000), word('hill', 6500)]],
    [8000, 11800, [word('and', 8000), word('stays', 8600), ['a', 10000, 10300, 30], word('while', 10400)], [[10000, 3, 0]]],
    [12000, 15800, [word('Sing', 12000), word('it', 12500), word('now', 14000)]],
    [16000, 19800, [word('Sing', 16000), word('it', 16500), word('higher', 18000)]],
  ],
  keys: [[16000, 'A']],
}
const ANALYSES: Record<string, object> = {
  timing: BASE,
  timingOneBar: { ...BASE, barsPerLine: 1 },
  layout: {
    ...BASE,
    // a chord added in the Chords view after the layout was saved (at 15 s), and a section ("Chorus" at 16 s) it does not have
    chords: [...BASE.chords.slice(0, 7), chord(14000, 15000, 'D'), chord(15000, 16000, 'Bm'), ...BASE.chords.slice(8)],
    chartReady: true,
    layout: [
      ['h', 'Intro', 0],
      ['c', [0, 2000]],
      ['h', 'Verse 1', 4000],
      ['l', 0, [[4000, 0, 0], [6000, 4, 2]]],
      ['h', 'softly', false],
      ['l', 1, [[8000, 1, 0], [10000, 2, 0]]],
      ['h', 'Chorus', 12000],
      ['l', 2, [[12000, 0, 0], [14000, 2, 0]]],
    ],
  },
  oldLayout: {
    ...BASE,
    // headings saved before they were tied to sections: matched by name in time order
    layout: [['h', 'Verse 1'], ['l', 0, []], ['l', 1, []], ['h', 'chorus'], ['l', 2, []], ['h', 'Gone'], ['l', 3, []]],
  },
}
const sheet = (rows: ReturnType<typeof resolveRows>) => rows.map((r) => (r.kind === 'line' ? { ...r, tokens: r.tokens.map((tk) => ({ ...tk, segments: segmentsOf(tk) })) } : r))

export function golden() {
  const keys = KEYS.map((raw) => {
    const key = parseKey(raw)
    return { raw, key: key ? { tonic: key.tonic, minor: key.minor, name: keyName(key) } : null }
  })
  const parsedKeys = KEYS.flatMap((raw) => {
    const k = parseKey(raw)
    return k ? [{ raw, k }] : []
  })
  const transpose = CHORDS.flatMap((chord) => SHIFTS.flatMap((by) => [false, true].map((flats) => ({ chord, by, flats, out: transposeChord(chord, by, flats) }))))
  const respell = CHORDS.flatMap((chord) => [false, true].map((flats) => ({ chord, flats, out: respellChord(chord, flats) })))
  const numbers = CHORDS.flatMap((chord) => parsedKeys.slice(0, 24).map(({ raw, k }) => ({ chord, key: raw, out: chordNumber(chord, k) })))
  const fromNumbers = NUMBERS.flatMap((text) => parsedKeys.slice(0, 24).map(({ raw, k }) => ({ text, key: raw, out: numberChord(text, k) })))
  const display = ['G', 'Bb', 'Em', 'F#', ''].flatMap((chartKey) =>
    [0, 2, -3, 5].flatMap((t) =>
      [0, 3].flatMap((capo) =>
        [false, true].map((numbers) => {
          const d = chordDisplay(chartKey, { transpose: t, capo }, { numbers, columns: 'auto', scale: 1, paper: 'light' })
          return {
            chartKey,
            transpose: t,
            capo,
            numbers,
            shown: ['G', 'D/F#', 'Em7', 'C', '5', '6m', '5-G', 'N.C.'].map((chord) => d.show(chord)),
            inA: ['A', 'E/G#', '4'].map((chord) => d.show(chord, 'A')),
            tag: d.tag('A'),
          }
        }),
      ),
    ),
  )
  const serviceShift = [
    ['D', 'E'],
    ['D', 'Db'],
    ['Db', 'D'],
    ['G', 'G'],
    ['G', 'C'],
    ['C', 'F#'],
    ['Em', 'G'],
    ['', 'G'],
    ['G', ''],
    ['G', 'nope'],
  ].map(([songKey, serviceKey]) => ({ songKey, serviceKey, shift: serviceKeyShift(songKey, serviceKey) }))
  const charts = Object.entries(CHARTS).map(([name, source]) => ({ name, source, chart: parseChart(source) }))
  const sheets = Object.entries(ANALYSES).flatMap(([name, stored]) => {
    const a = parseAnalysis(stored as Parameters<typeof parseAnalysis>[0])
    return [
      { name, stored, view: 'simple', rows: sheet(resolveRows(a, 'simple')) },
      { name, stored, view: 'basic', rows: sheet(resolveRows(a, 'basic')) },
      { name, stored, view: 'up2', rows: sheet(resolveRows(transposeAnalysis(a, 2), 'simple')) },
      { name, stored, view: 'numbers', rows: sheet(resolveRows(numberAnalysis(a), 'simple')) },
    ]
  })
  return { keys, transpose, respell, numbers, fromNumbers, display, serviceShift, charts, sheets }
}
