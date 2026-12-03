import { describe, expect, it } from 'vitest'
import { keyAt, keyMarkerAt, numberAnalysis, parseAnalysis, transposeAnalysis, type Chord, type SongAnalysis } from './analysis'
import { removeChordAt, setKeyAt, setKeyToChord, toStored } from './analysis-edit'
import { chordRoot, numberChord, parseKey, type Key } from './chords'
import { lyricChanges } from './lyric-rows'
import { resolveRows } from './lyric-layout'
// made-up song: in G, then a step up to A for the last chord run
const chord = (t: number, name: string): Chord => ({ t, end: t + 2, basic: name, simple: name, complex: name, bass: '' })
const song = (): SongAnalysis => ({
  key: 'G',
  bpm: 120,
  beats: [],
  sections: [],
  lines: [],
  chords: [chord(0, 'G'), chord(2, 'C'), chord(4, 'E'), chord(6, 'A'), chord(8, 'D'), chord(10, 'F#m')],
  keys: [{ t: 6, key: 'A' }],
})
const names = (a: SongAnalysis) => a.chords.map((c) => c.complex)
describe('key markers', () => {
  it('count the chords before the marker from the song key and the rest from the marker key', () => {
    expect(names(numberAnalysis(song()))).toEqual(['1', '4', '6', '1', '4', '6m'])
    expect(keyAt(song(), 5.9)).toBe('G')
    expect(keyAt(song(), 6)).toBe('A')
    expect(keyAt(song(), 99)).toBe('A')
  })
  it('change nothing for a song without any', () => {
    const { keys: _keys, ...plain } = song()
    expect(names(numberAnalysis(plain))).toEqual(['1', '4', '6', '2', '5', '7m'])
  })
  it('follow a player key change: the key and every marker move together, so the numbers stay', () => {
    for (const up of [2, -3, 5]) {
      const moved = transposeAnalysis(song(), up)
      expect(moved.keys).toHaveLength(1)
      expect(names(numberAnalysis(moved))).toEqual(['1', '4', '6', '1', '4', '6m'])
    }
    expect(transposeAnalysis(song(), 2).keys).toEqual([{ t: 6, key: 'B' }])
  })
  it('turn a typed number back into a chord in the key in force at that chord', () => {
    const a = song()
    expect(numberChord('1', parseKey(keyAt(a, 6)) as Key)).toBe('A')
    expect(numberChord('1', parseKey(keyAt(a, 2)) as Key)).toBe('G')
    // every chord of the song round-trips through its number
    const n = numberAnalysis(a)
    a.chords.forEach((c, i) => expect(numberChord(n.chords[i].complex, parseKey(keyAt(a, c.t)) as Key)).toBe(c.complex))
  })
  it('count a minor marker key from its relative major', () => {
    const a = { ...song(), keys: [{ t: 6, key: 'F#m' }] }
    // F#m is the 6 of A: F#m, A, B, C#m... from G's chords here: A is b3 of F# minor's relative major (A), so 1
    expect(names(numberAnalysis(a)).slice(3, 5)).toEqual(['1', '4'])
    expect(numberAnalysis(a).chords[5].complex).toBe('6m')
  })
  it('are set, replaced and cleared by the time of a chord, in time order', () => {
    let a = setKeyAt(song(), 2, 'C')
    expect(a.keys).toEqual([{ t: 2, key: 'C' }, { t: 6, key: 'A' }])
    a = setKeyAt(a, 6, 'Bb')
    expect(a.keys?.[1]).toEqual({ t: 6, key: 'Bb' })
    a = setKeyAt(setKeyAt(a, 2, null), 6, null)
    expect(a.keys).toBeUndefined()
    expect('keys' in a).toBe(false)
  })
  it('can take the root of a chord as the new key, and leave when nothing starts there', () => {
    const { keys: _keys, ...plain } = song()
    expect(setKeyToChord(plain, 8).keys).toEqual([{ t: 8, key: 'D' }])
    expect(setKeyToChord(plain, 5).keys).toBeUndefined()
    expect(chordRoot('Bbmaj7/D')).toBe('Bb')
    expect(chordRoot('N')).toBeNull()
  })
  it('go when their chord is removed', () => {
    expect(removeChordAt(song(), 6).keys).toBeUndefined()
    expect(removeChordAt(song(), 8).keys).toHaveLength(1)
  })
  it('are stored as [ms, key] and read back; old files without them stay valid, bad ones are dropped', () => {
    const stored = JSON.parse(JSON.stringify(toStored(song())))
    expect(stored.keys).toEqual([[6000, 'A']])
    expect(parseAnalysis(stored).keys).toEqual([{ t: 6, key: 'A' }])
    const { keys: _keys, ...old } = stored
    expect(parseAnalysis(old).keys).toBeUndefined()
    expect('keys' in toStored({ ...song(), keys: undefined })).toBe(false)
    expect(parseAnalysis({ ...old, keys: [[9000, 'B'], [1000, 'nonsense'], 'x', [3000, 'Em']] }).keys).toEqual([{ t: 3, key: 'Em' }, { t: 9, key: 'B' }])
    expect(parseAnalysis({ ...old, keys: 'x' }).keys).toBeUndefined()
  })
  it('keep a repeated chord as a change in the Lyrics view, and leave the layout rows alone otherwise', () => {
    // 1 then 1 in numbers: G in G, then A in A
    const a = numberAnalysis({ ...song(), chords: [chord(0, 'G'), chord(2, 'A')], keys: [{ t: 2, key: 'A' }] })
    expect(lyricChanges(a, 'complex').map((c) => c.name)).toEqual(['1', '1'])
    const { keys: _keys, ...plain } = a
    expect(lyricChanges(plain, 'complex').map((c) => c.name)).toEqual(['1'])
    const b = song()
    const { keys: _k, ...without } = b
    expect(resolveRows(b, 'complex')).toEqual(resolveRows(without, 'complex'))
    expect(keyMarkerAt(b, 6.01)?.key).toBe('A')
  })
})
