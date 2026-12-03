import { describe, expect, it } from 'vitest'
import type { Chord, Line, SongAnalysis } from './analysis'
import { parseChart } from './chart'
import { chartFromAnalysis } from './chart-from-analysis'
import { chordDisplay, type ViewSettings } from './chart-view'
// made-up chords and words only
const text = ['{title: Made Up}', '{key: G}', '{comment: Verse}', '[G] [C] [D]', '{key: A}', '[A]one [D]two', '[E]three', ''].join('\n')
const numbers: ViewSettings = { columns: 'auto', numbers: true, scale: 'fit', paper: 'light' }
const letters: ViewSettings = { ...numbers, numbers: false }
const shown = (chart: ReturnType<typeof parseChart>, d: ReturnType<typeof chordDisplay>) => chart.sections[0].lines.flat().filter((s) => s.chord).map((s) => d.show(s.chord, s.key))

describe('key changes in a chart', () => {
  it('are a later {key} on its own line: the next chord starts the new key', () => {
    const chart = parseChart(text)
    expect(chart.key).toBe('G')
    const segs = chart.sections[0].lines.flat().filter((s) => s.chord)
    expect(segs.map((s) => [s.chord, s.key, s.change])).toEqual([
      ['G', undefined, undefined],
      ['C', undefined, undefined],
      ['D', undefined, undefined],
      ['A', 'A', true],
      ['D', 'A', undefined],
      ['E', 'A', undefined],
    ])
  })
  it('leave a chart with one key as it was, and ignore the same key or a bad one', () => {
    const plain = parseChart('{key: G}\n[G]a\n{key: G}\n[C]b\n{key: nonsense}\n[D]c')
    expect(plain.sections[0].lines.flat().some((s) => s.key || s.change)).toBe(false)
    expect(parseChart('{key: C}\n{key: D}\n[D]a').key).toBe('D')
    expect(parseChart('[C]a\n{key: D}\n[D]b').key).toBe('D')
  })
  it('count numbers from the new key, so the new tonic is 1', () => {
    const chart = parseChart(text)
    expect(shown(chart, chordDisplay(chart.key, { transpose: 0, capo: 0 }, numbers))).toEqual(['1', '4', '5', '1', '4', '5'])
    expect(shown(chart, chordDisplay(chart.key, { transpose: 0, capo: 0 }, letters))).toEqual(['G', 'C', 'D', 'A', 'D', 'E'])
  })
  it('move with the chart key: numbers stay, every letter and the tag move', () => {
    const chart = parseChart(text)
    const up = { transpose: 2, capo: 0 }
    expect(shown(chart, chordDisplay(chart.key, up, numbers))).toEqual(['1', '4', '5', '1', '4', '5'])
    const d = chordDisplay(chart.key, up, letters)
    expect(shown(chart, d)).toEqual(['A', 'D', 'E', 'B', 'E', 'F#'])
    expect(d.tag('A')).toBe('B')
    // a capo changes the shapes, not the key named in the tag
    const capo = chordDisplay(chart.key, { transpose: 2, capo: 2 }, letters)
    expect(shown(chart, capo)).toEqual(['G', 'C', 'D', 'A', 'D', 'E'])
    expect(capo.tag('A')).toBe('B')
  })
})

const chord = (t: number, end: number, simple: string): Chord => ({ t, end, basic: simple, simple, complex: simple, bass: '' })
const line = (t: number, words: string): Line => {
  const w = words.split(' ').map((x, i) => ({ w: x, t: t + i, end: t + i + 0.8 }))
  return { t, end: w[w.length - 1].end, words: w }
}
const song = (over: Partial<SongAnalysis> = {}): SongAnalysis => ({ key: 'G major', bpm: 120, beats: [], chords: [], sections: [], lines: [], ...over })

describe('Build from analysis with key markers', () => {
  const a = song({
    sections: [{ t: 0, end: 20, label: 'Verse' }],
    chords: [chord(0, 2, 'G'), chord(2, 4, 'D'), chord(10, 12, 'A'), chord(12, 14, 'E')],
    lines: [line(0, 'one two'), line(10, 'aa bb cc dd')],
    keys: [{ t: 10, key: 'A' }],
  })
  it('writes a {key} line in front of the marked chord and reads back as a key change', () => {
    const out = chartFromAnalysis(a)
    expect(out).toContain('{key: G}')
    expect(out).toContain('{key: A}\n[A]aa')
    const chart = parseChart(out)
    const segs = chart.sections[0].lines.flat().filter((s) => s.chord)
    expect(segs.filter((s) => s.change).map((s) => s.chord)).toEqual(['A'])
    expect(segs.at(-1)?.key).toBe('A')
  })
  it('splits a line where the key starts inside it, and keeps a marked chord that is short or repeats', () => {
    const mid = song({ ...a, chords: [chord(0, 2, 'G'), chord(2, 4, 'D'), chord(10, 10.2, 'D'), chord(10.2, 14, 'E')], keys: [{ t: 10, key: 'A' }] })
    expect(chartFromAnalysis(mid)).toContain('{key: A}\n[D]a[E]a bb')
    const inside = song({ ...a, chords: [chord(0, 2.9, 'G'), chord(2.9, 6, 'A')], lines: [line(0, 'aa bb cc dd')], keys: [{ t: 2.9, key: 'A' }] })
    expect(chartFromAnalysis(inside)).toMatch(/\[G\]aa bb cc\n\{key: A\}\n\[A\]dd/)
    const same = song({ ...a, chords: [chord(0, 2, 'G'), chord(2, 4, 'G')], keys: [{ t: 2, key: 'A' }] })
    expect(chartFromAnalysis(same).match(/\{key:/g)).toHaveLength(2)
  })
  it('spells the chords after the marker for the new key, and writes nothing without markers', () => {
    const flat = song({ ...a, chords: [chord(0, 2, 'G'), chord(10, 12, 'A#')], keys: [{ t: 10, key: 'Bb' }] })
    expect(chartFromAnalysis(flat)).toContain('[Bb]')
    const { keys: _keys, ...none } = a
    expect(chartFromAnalysis(none).match(/\{key:/g)).toHaveLength(1)
    expect(chartFromAnalysis(a).includes('\u0001') || chartFromAnalysis(a).includes('\u0002')).toBe(false)
  })
})
