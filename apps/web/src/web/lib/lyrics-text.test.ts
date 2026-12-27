import { describe, expect, it } from 'vitest'
import { parseAnalysis, type Chord, type SongAnalysis } from './analysis'
import { toStored } from './analysis-edit'
import { resolveRows } from './lyric-layout'
import { lyricChanges } from './lyric-rows'
import { applyLyricsText, lyricsToText } from './lyrics-text'
// made-up song: 0.5 s beats, four to a bar. A pickup chord, a verse of two lines, then an outro of chords
const chord = (t: number, end: number, name: string): Chord => ({ t, end, basic: name, simple: name, complex: name, bass: '' })
const w = (text: string, t: number, doubt?: number) => ({ w: text, t, end: t + 1, ...(doubt !== undefined ? { doubt } : {}) })
const song = (): SongAnalysis => ({
  key: 'C major',
  bpm: 120,
  beats: Array.from({ length: 40 }, (_, i) => ({ t: i * 0.5, n: (i % 4) + 1 })),
  chords: [chord(0, 2, 'C'), chord(2, 4, 'G'), chord(4, 6, 'Am'), chord(6, 8, 'F'), chord(8, 10, 'C'), chord(10, 12, 'G'), chord(12, 14, 'Am')],
  sections: [
    { t: 2, end: 10, label: 'Verse' },
    { t: 10, end: 14, label: 'Outro' },
  ],
  lines: [
    { t: 2, end: 6, words: [w('la', 2), w('lo', 3), w('lu', 4, 0.2), w('le', 5)] },
    { t: 6, end: 10, words: [w('mi', 6), w('mo', 7), w('mu', 8), w('ma', 9)] },
  ],
})
const names = (a: SongAnalysis) => lyricChanges(a, 'simple')
const textOf = (a: SongAnalysis) => lyricsToText(resolveRows(a, 'simple'))
const apply = (a: SongAnalysis, text: string) => {
  const r = applyLyricsText(a, names(a), text)
  if (!r.ok) throw new Error(r.errors.map((e) => `${e.line}: ${e.message}`).join('; '))
  return r.analysis
}
const refused = (a: SongAnalysis, text: string) => {
  const r = applyLyricsText(a, names(a), text)
  if (r.ok) throw new Error('was not refused')
  return r.errors
}
const VERSE = '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]'
describe('the Lyrics view as text', () => {
  it('has the headings, the chord-only rows and the chords over their words; the first heading is on top', () => {
    expect(textOf(song())).toBe(VERSE)
  })
  it('puts two chords on one letter side by side and a chord in the middle of a word before its letter', () => {
    const a = song()
    const placed = apply(a, '{comment: Verse}\n[C]\n[G][Am]lalo lu le\n[F]mi mo m[C]u ma\n\n{comment: Outro}\n[G] [Am]')
    expect(textOf(placed)).toBe('{comment: Verse}\n[C]\n[G][Am]lalo lu le\n[F]mi mo m[C]u ma\n\n{comment: Outro}\n[G] [Am]')
  })
  it('leaves brackets and braces out of words', () => {
    const a = song()
    a.lines[0].words[0] = { ...a.lines[0].words[0], w: '[la]{x}' }
    expect(textOf(a).split('\n')[2]).toBe('[G]lax lo [Am]lu le')
  })
})
describe('saving the text', () => {
  it('changes nothing about the song when the text is as it was built', () => {
    const a = song()
    const b = apply(a, textOf(a))
    expect(b.lines).toEqual(a.lines)
    expect(b.chords).toEqual(a.chords)
    expect(b.sections).toEqual(a.sections)
    expect(b.layout).toBeDefined()
  })
  it('keeps the time of an unchanged word, and its doubt only while its text is the same', () => {
    const a = song()
    const same = apply(a, VERSE)
    expect(same.lines[0].words[2]).toEqual({ w: 'lu', t: 4, end: 5, doubt: 0.2 })
    const retyped = apply(a, VERSE.replace('lu', 'lu,'))
    expect(retyped.lines[0].words[2]).toEqual({ w: 'lu,', t: 4, end: 5 })
  })
  it('gives a changed word the time of the word it replaces', () => {
    const b = apply(song(), VERSE.replace('lo', 'xx'))
    expect(b.lines[0].words[1]).toMatchObject({ w: 'xx', t: 3, end: 4 })
  })
  it('puts a new word between its neighbours: shared out over a gap, none long when there is no gap, at the start and at the end', () => {
    const a = song()
    a.lines[0].words[1] = { w: 'lo', t: 3.5, end: 4 }
    // a gap from 3 to 3.5 between "la" (ends 3) and "lo"
    const gap = apply(a, VERSE.replace('la lo', 'la new lo'))
    expect(gap.lines[0].words.map((x) => [x.w, x.t, x.end])).toEqual([['la', 2, 3], ['new', 3, 3.5], ['lo', 3.5, 4], ['lu', 4, 5], ['le', 5, 6]])
    // no gap: "new" has no length
    const tight = apply(song(), VERSE.replace('la lo', 'la new lo'))
    expect(tight.lines[0].words[1]).toMatchObject({ w: 'new', t: 3, end: 3 })
    // before the first word: ends where it starts; after the last: half a second
    const first = apply(song(), VERSE.replace('lo [Am]lu le', 'lo [Am]lu le').replace('[G]la', '[G]hey la'))
    expect(first.lines[0].words[0]).toMatchObject({ w: 'hey', end: 2 })
    expect(first.lines[0].words[0].t).toBeLessThan(2)
    const last = apply(song(), VERSE.replace('mu ma', 'mu ma end'))
    expect(last.lines[1].words[4]).toMatchObject({ w: 'end', t: 10, end: 10.5 })
    expect(last.lines[1].end).toBe(10.5)
  })
  it('breaks a sung line in two and joins two into one', () => {
    const split = apply(song(), VERSE.replace('lo [Am]lu', 'lo\n[Am]lu'))
    expect(split.lines.map((l) => l.words.map((x) => x.w).join(' '))).toEqual(['la lo', 'lu le', 'mi mo mu ma'])
    expect(split.lines[1].t).toBe(4)
    expect(split.layout?.filter((r) => r.k === 'l').map((r) => r.k === 'l' && r.line)).toEqual([0, 1, 2])
    const joined = apply(song(), VERSE.replace('le\n[F]mi', 'le [F]mi'))
    expect(joined.lines).toHaveLength(1)
    expect(joined.lines[0].words).toHaveLength(8)
    expect(joined.lines[0].end).toBe(10)
  })
  it('drops a deleted line with its timing', () => {
    const b = apply(song(), VERSE.replace('[G]la lo [Am]lu le\n[F]mi mo [C]mu ma', '[G][Am][F][C]mi mo mu ma'))
    expect(b.lines).toHaveLength(1)
    expect(b.lines[0].words[0]).toMatchObject({ w: 'mi', t: 6 })
  })
  it('lays out rows of chords where nothing is sung as the text breaks them', () => {
    const a: SongAnalysis = {
      ...song(),
      chords: [0, 2, 4, 6, 8, 10, 12].map((t, i) => chord(t, t + 2, ['C', 'F', 'G', 'Am', 'C', 'F', 'G'][i])),
      sections: [{ t: 0, end: 20, label: 'Intro' }],
      lines: [],
    }
    // two bars to a row, as the view always did
    expect(textOf(a)).toBe('{comment: Intro}\n[C] [F]\n[G] [Am]\n[C] [F]\n[G]')
    const b = apply(a, '{comment: Intro}\n[C] [F] [G] [Am]\n[C] [F] [G]')
    expect(b.layout).toEqual([{ k: 'h', label: 'Intro', s: 0 }, { k: 'c', starts: [0, 2, 4, 6] }, { k: 'c', starts: [8, 10, 12] }])
    expect(textOf(b)).toBe('{comment: Intro}\n[C] [F] [G] [Am]\n[C] [F] [G]')
  })
  it('takes headings for the Lyrics view only: the sections of the song are untouched', () => {
    const a = song()
    const b = apply(a, VERSE.replace('{comment: Verse}', '{comment: Opening}\n{start_of_chorus: Verse}').replace('{comment: Outro}', '{c: Outro}\n{end_of_chorus}\n{cue: 0:10.0}\n{comment: Tail}'))
    expect(b.sections).toEqual(a.sections)
    expect(b.layout?.filter((r) => r.k === 'h').map((r) => r.k === 'h' && [r.label, r.s])).toEqual([
      ['Opening', false],
      ['Verse', 2],
      ['Outro', 10],
      ['Tail', false],
    ])
    expect(b.chords).toEqual(a.chords)
  })
  it('puts new words in a song with no lyrics, one line after the other from the first chord', () => {
    const a = { ...song(), lines: [], sections: [] }
    const b = apply(a, '[C]\n[G]one two\n[Am]three\n[F] [C] [G] [Am]')
    expect(b.lines).toHaveLength(2)
    expect(b.lines[0].t).toBe(0)
    expect(b.lines[1].t).toBeGreaterThan(b.lines[0].end - 1e-9)
    expect(b.lines[0].words.every((x) => x.end >= x.t)).toBe(true)
    expect(textOf(b)).toBe('[C]\n[G]one two\n[Am]three\n[F] [C] [G] [Am]')
  })
  it('reads back as the same text, and a layout saved and read again gives the same rows', () => {
    const a = song()
    const text = VERSE.replace('lo [Am]lu', 'lo\n[Am]lu').replace('[F] [C]', '[F] [C]')
    const b = apply(a, text)
    expect(textOf(b)).toBe(text)
    const again = parseAnalysis(JSON.parse(JSON.stringify(toStored(b))))
    expect(textOf(again)).toBe(text)
  })
  it('keeps the chords of the Chords view whatever the text says about headings and rows', () => {
    const a = song()
    const b = apply(a, VERSE)
    expect(b.chords).toBe(a.chords)
    expect(b.sections).toBe(a.sections)
    expect(b.beats).toBe(a.beats)
  })
})
describe('refusing the text', () => {
  it('names the line and the chord when a bracket is not the chord the song has', () => {
    const a = song()
    const errors = refused(a, VERSE.replace('[Am]lu', '[Dm]lu'))
    expect(errors).toEqual([{ line: 3, message: 'chord 3 is [Dm], the song has Am at 0:04' }])
  })
  it('refuses a bracket the song has no chord for', () => {
    const errors = refused(song(), VERSE + ' [D]')
    expect(errors).toEqual([{ line: 7, message: 'no chord change for [D] (the song has 7)' }])
  })
  it('refuses missing brackets and says which chord is next', () => {
    const errors = refused(song(), VERSE.replace('[G] [Am]', '[G]'))
    expect(errors).toEqual([{ line: 7, message: '1 chord is missing; next is Am at 0:12' }])
    expect(refused(song(), '{comment: Verse}\nla lo')[0].message).toBe('7 chords are missing; next is C at 0:00')
  })
  it('refuses chords that were moved out of their order', () => {
    const errors = refused(song(), '{comment: Verse}\n[G]la lo [Am]lu le\n[C]\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]')
    expect(errors[0]).toMatchObject({ line: 2 })
  })
  it('refuses unknown directives, empty and unbalanced brackets, with their lines', () => {
    expect(refused(song(), '{title: x}\n' + VERSE)).toEqual([{ line: 1, message: 'unknown directive {title}' }])
    expect(refused(song(), VERSE.replace('[Am]lu', '[]lu'))[0]).toEqual({ line: 3, message: 'empty bracket []' })
    expect(refused(song(), VERSE.replace('[Am]lu', '[Amlu'))[0].line).toBe(3)
    expect(refused(song(), VERSE.replace('[Am]lu', 'Am]lu'))[0].line).toBe(3)
    expect(refused(song(), VERSE.replace('[Am]lu', '[A[m]lu'))[0].line).toBe(3)
    expect(refused(song(), VERSE.replace('lo', '{lo'))[0].line).toBe(3)
  })
  it('refuses text that is too long, and changes nothing when it refuses', () => {
    const a = song()
    const copy = structuredClone(a)
    expect(refused(a, 'x'.repeat(200_001))[0].message).toMatch(/too long/)
    refused(a, VERSE.replace('[Am]lu', '[Dm]lu'))
    expect(a).toEqual(copy)
  })
})

describe('section headings in the text', () => {
  it('refuses a text that leaves out a section or puts sections out of time order', () => {
    const a = song()
    expect(refused(a, '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n[F]mi mo [C]mu ma\n[G] [Am]')[0].message).toContain('"Outro"')
    expect(refused(a, '{comment: Outro}\n[C]\n[G]la lo [Am]lu le\n{comment: Verse}\n[F]mi mo [C]mu ma\n[G] [Am]')[0].message).toContain('time order')
  })
  it('takes other headings as the Lyrics view own, and never changes the sections', () => {
    const b = apply(song(), '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n{comment: Softly}\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]')
    expect(b.sections).toEqual(song().sections)
    expect(b.layout?.filter((r) => r.k === 'h')).toEqual([
      { k: 'h', label: 'Verse', s: 2 },
      { k: 'h', label: 'Softly', s: false },
      { k: 'h', label: 'Outro', s: 10 },
    ])
  })
})
