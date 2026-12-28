/**
 * The chord and chart rules as data: inputs and what this code answers for them. `pnpm golden` writes it to
 * contracts/golden/chords.json, and the native apps' tests check their own versions of these rules against it, so a
 * chart shows the same chords on the web, iPhone and Android. test/golden.test.ts fails when the file is out of date.
 * Charts here are made up (the repo is public: no real song's lyrics).
 */
import { parseChart } from './chart'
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
  return { keys, transpose, respell, numbers, fromNumbers, display, serviceShift, charts }
}
