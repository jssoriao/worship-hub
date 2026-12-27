import { describe, expect, it } from 'vitest'
import { numberAnalysis, transposeAnalysis, type Chord, type SongAnalysis } from './analysis'
import { setKeyAt } from './analysis-edit'
import { resolveRows } from './lyric-layout'
import { lyricChanges } from './lyric-rows'
import { applyLyricsText, lyricsToText } from './lyrics-text'
// made-up song in G: a verse of two lines, then a chorus row of chords
const chord = (t: number, name: string): Chord => ({ t, end: t + 2, basic: name, simple: name, complex: name, bass: '' })
const w = (text: string, t: number) => ({ w: text, t, end: t + 1 })
const song = (): SongAnalysis => ({
  key: 'G',
  bpm: 120,
  beats: Array.from({ length: 40 }, (_, i) => ({ t: i * 0.5, n: (i % 4) + 1 })),
  chords: [chord(0, 'G'), chord(2, 'C'), chord(4, 'D'), chord(6, 'G'), chord(8, 'A'), chord(10, 'D'), chord(12, 'E')],
  sections: [{ t: 0, end: 14, label: 'Verse' }],
  lines: [
    { t: 0, end: 4, words: [w('la', 0), w('lo', 1), w('lu', 2), w('le', 3)] },
    { t: 4, end: 8, words: [w('mi', 4), w('mo', 5), w('mu', 6), w('ma', 7)] },
  ],
})
const withKey = (): SongAnalysis => setKeyAt(song(), 8, 'A')
const level = 'simple'
const numbers = (a: SongAnalysis, on: boolean) => (on ? numberAnalysis(a) : a)
const textOf = (a: SongAnalysis, on = false) => lyricsToText(resolveRows(numbers(a, on), level), a)
const run = (a: SongAnalysis, text: string, on = false) =>
  applyLyricsText(a, lyricChanges(numbers(a, on), level), text, (x) => lyricChanges(numbers(x, on), level))
const apply = (a: SongAnalysis, text: string, on = false) => {
  const r = run(a, text, on)
  if (!r.ok) throw new Error(r.errors.map((e) => `${e.line}: ${e.message}`).join('; '))
  return r.analysis
}
const errors = (a: SongAnalysis, text: string, on = false) => {
  const r = run(a, text, on)
  if (r.ok) throw new Error('was not refused')
  return r.errors
}
const PLAIN = '{comment: Verse}\n[G]la lo [C]lu le\n[D]mi mo [G]mu ma\n[A] [D]\n[E]'
describe('key change lines in the Lyrics text', () => {
  it('writes each marker above the row it starts in, and in front of its bracket in the middle of a row', () => {
    expect(textOf(song())).toBe(PLAIN)
    expect(textOf(withKey())).toBe('{comment: Verse}\n[G]la lo [C]lu le\n[D]mi mo [G]mu ma\n{key: A}\n[A] [D]\n[E]')
    expect(textOf(setKeyAt(song(), 10, 'A'))).toBe(PLAIN.replace('[A] [D]', '[A] {key: A}[D]'))
    expect(textOf(setKeyAt(song(), 2, 'D'))).toBe(PLAIN.replace('[G]la lo [C]lu', '[G]la lo {key: D}[C]lu'))
    expect(textOf(setKeyAt(song(), 0, 'D'))).toBe(`{comment: Verse}\n{key: D}\n${PLAIN.split('\n').slice(1).join('\n')}`)
  })
  it('shows the same line in numbers mode, with the numbers counted from the new key', () => {
    expect(textOf(withKey(), true)).toBe('{comment: Verse}\n[1]la lo [4]lu le\n[5]mi mo [1]mu ma\n{key: A}\n[1] [4]\n[5]')
  })
  it('does nothing when the text is as it was built, with or without markers', () => {
    for (const a of [song(), withKey()]) {
      for (const on of [false, true]) {
        const b = apply(a, textOf(a, on), on)
        expect(b.keys).toEqual(a.keys)
        expect(b.chords).toEqual(a.chords)
        expect(b.sections).toEqual(a.sections)
        expect(b.beats).toEqual(a.beats)
        expect(b.lines).toEqual(a.lines)
        expect(textOf(b, on)).toBe(textOf(a, on))
      }
    }
  })
  it('sets a marker from a line above a row, and from one inside a row', () => {
    const above = apply(song(), PLAIN.replace('[A] [D]\n[E]', '{key: A}\n[A] [D]\n[E]'))
    expect(above.keys).toEqual([{ t: 8, key: 'A' }])
    const inside = apply(song(), PLAIN.replace('[A] [D]\n[E]', '[A] {key: B}[D] [E]'))
    expect(inside.keys).toEqual([{ t: 10, key: 'B' }])
    const sung = apply(song(), PLAIN.replace('[D]mi', '{key: D}\n[D]mi'))
    expect(sung.keys).toEqual([{ t: 4, key: 'D' }])
    // chords, sections and beats stay
    expect(sung.chords).toEqual(song().chords)
    expect(sung.sections).toEqual(song().sections)
    expect(sung.beats).toEqual(song().beats)
  })
  it('moves, changes and removes a marker by editing its line', () => {
    const a = withKey()
    expect(apply(a, textOf(a).replace('{key: A}\n[A] [D]\n[E]', '[A] {key: A}[D] [E]')).keys).toEqual([{ t: 10, key: 'A' }])
    expect(apply(a, textOf(a).replace('{key: A}', '{key: Bb}')).keys).toEqual([{ t: 8, key: 'Bb' }])
    const gone = apply(a, textOf(a).replace('{key: A}\n', ''))
    expect(gone.keys).toBeUndefined()
    expect('keys' in gone).toBe(false)
  })
  it('reads the new key lines in order, and a return to the first key is a marker too', () => {
    const b = apply(song(), PLAIN.replace('[D]mi', '{key: A}\n[D]mi').replace('[A] [D]', '{key: G}\n[A] [D]'))
    expect(b.keys).toEqual([{ t: 4, key: 'A' }, { t: 8, key: 'G' }])
  })
  it('ignores a key line for the key already in force, and keeps a marker that was already there', () => {
    expect(apply(song(), PLAIN.replace('[D]mi', '{key: G}\n[D]mi')).keys).toBeUndefined()
    const twice = apply(withKey(), textOf(withKey()).replace('[G]la', '{key: G}\n[G]la'))
    expect(twice.keys).toEqual([{ t: 8, key: 'A' }])
    const same = setKeyAt(song(), 0, 'G')
    expect(apply(same, textOf(same)).keys).toEqual([{ t: 0, key: 'G' }])
  })
  it('counts typed numbers from the new key', () => {
    const a = song()
    // A chord is the 1 in A: typed as [1] after the line, where the view showed [5]
    const text = '{comment: Verse}\n[1]la lo [4]lu le\n[5]mi mo [1]mu ma\n{key: A}\n[1] [4]\n[5]'
    const b = apply(a, text, true)
    expect(b.keys).toEqual([{ t: 8, key: 'A' }])
    expect(textOf(b, true)).toBe(text)
    // the view's own numbers in the old key no longer fit once the key is new
    expect(errors(a, '{comment: Verse}\n[1]la lo [4]lu le\n[5]mi mo [1]mu ma\n{key: A}\n[2] [5]\n[6]', true)[0].message).toMatch(/chord 5 is \[2\]/)
  })
  it('follows the player key: moved markers read as moved key lines', () => {
    const moved = transposeAnalysis(withKey(), 2)
    expect(textOf(moved)).toContain('{key: B}\n[B] [E]\n[F#]')
    expect(textOf(moved, true)).toBe(textOf(withKey(), true).replace('{key: A}', '{key: B}'))
  })
  it('names the line and the reason for a bad key, a key with no chord after it, and two on one chord', () => {
    expect(errors(song(), PLAIN.replace('[D]mi', '{key: H}\n[D]mi'))[0]).toMatchObject({ line: 3, message: expect.stringContaining('is not a key') })
    expect(errors(song(), PLAIN.replace('[D]mi', '{key: }\n[D]mi'))[0].line).toBe(3)
    expect(errors(song(), `${PLAIN}\n{key: A}`)[0]).toEqual({ line: 6, message: '{key: A} has no chord after it' })
    expect(errors(song(), PLAIN.replace('[D]mi', '{key: A}\n{key: B}\n[D]mi'))[0]).toMatchObject({ line: 4, message: expect.stringContaining('two key changes') })
    expect(errors(song(), PLAIN.replace('[D]mi', '{key: A}\n{key: A}[D]mi'))[0]).toMatchObject({ message: expect.stringContaining('two key changes') })
    expect(errors(song(), PLAIN.replace('mi mo', 'mi {key: A}mo'))[0].message).toMatch(/right in front of the chord/)
    expect(errors(song(), PLAIN.replace('[D]mi', '{key A}\n[D]mi'))[0].line).toBe(3)
  })
  it('leaves the song as it was when the text is refused', () => {
    const a = withKey()
    const before = JSON.stringify(a)
    errors(a, `${textOf(a)}\n{key: B}`)
    expect(JSON.stringify(a)).toBe(before)
  })
})
