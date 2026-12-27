import { describe, expect, it } from 'vitest'
import { parseAnalysis, type Chord, type SongAnalysis } from './analysis'
import { removeChordAt, retimeWords, setChordAt, toStored } from './analysis-edit'
import { resolveRows, sectionIndexAt } from './lyric-layout'
import { buildRows, type Row } from './lyric-rows'
import { applyLyricsText, lyricsToText } from './lyrics-text'
import { lyricChanges } from './lyric-rows'
// made-up song: a pickup chord, a verse of two lines, an outro of chords (0.5 s beats, four to a bar)
const chord = (t: number, end: number, name: string, extra: Partial<Chord> = {}): Chord => ({ t, end, basic: name, simple: name, complex: name, bass: '', ...extra })
const word = (text: string, t: number) => ({ w: text, t, end: t + 1 })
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
    { t: 2, end: 6, words: [word('la', 2), word('lo', 3), word('lu', 4), word('le', 5)] },
    { t: 6, end: 10, words: [word('mi', 6), word('mo', 7), word('mu', 8), word('ma', 9)] },
  ],
})
const laidOut = (a: SongAnalysis, text: string): SongAnalysis => {
  const r = applyLyricsText(a, lyricChanges(a, 'simple'), text)
  if (!r.ok) throw new Error(r.errors[0].message)
  return r.analysis
}
const textOf = (a: SongAnalysis) => lyricsToText(resolveRows(a, 'simple'))
const TEXT = '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]'
/** the rows without their times, to compare */
const shape = (rows: Row[]) => rows.map((r) => (r.kind === 'section' ? `# ${r.label}` : r.kind === 'chords' ? r.chords.join(' ') : r.tokens.map((tk) => `${tk.chords.map((c) => `[${c.name}]`).join('')}${tk.w}`).join(' ')))
describe('rows of a song with no layout', () => {
  it('are the timing rows, with the first heading on top of a pickup chord', () => {
    const a = song()
    const rows = resolveRows(a, 'simple')
    expect(shape(rows)).toEqual(['# Verse', 'C', '[G]la lo [Am]lu le', '[F]mi mo [C]mu ma', '# Outro', 'G Am'])
    // everything else is what buildRows makes
    expect(rows.slice(1, 4)).toEqual(buildRows(a, 'simple').slice(0, 1).concat(buildRows(a, 'simple').slice(2, 4)))
  })
  it('are the timing rows as they were when the first row is a heading already', () => {
    const a = { ...song(), chords: song().chords.slice(1) }
    expect(resolveRows(a, 'simple')).toEqual(buildRows(a, 'simple'))
  })
})
describe('rows of a song with a layout', () => {
  it('read as the text they were saved from, line breaks, headings and chord rows included', () => {
    for (const text of [
      TEXT,
      TEXT.replace('lu le\n[F]', 'lu\nle\n[F]'),
      '{comment: Intro}\n[C] [G]\n[Am]\n\n{comment: Verse}\nla lo lu le\n[F] [C]\nmi mo mu ma\n\n{comment: Outro}\n[G]\n[Am]',
    ]) {
      expect(textOf(laidOut(song(), text))).toBe(text)
    }
    // written another way, it reads back in the one way the text is built: a bracket before a space or at the end sits
    // on the last letter, brackets run together in a row of chords are spaced, a blank row goes before a heading
    expect(textOf(laidOut(song(), '{comment: Verse}\n{comment: Two}\n[C][G]la[Am]lo lu le[F]\n[C]mi mo mu ma\n{comment: Outro}\n[G][Am]'))).toBe('{comment: Verse}\n\n{comment: Two}\n[C][G]la[Am]lo lu l[F]e\n[C]mi mo mu ma\n\n{comment: Outro}\n[G] [Am]')
  })
  it('keep a chord over a letter by hand, whatever its timing', () => {
    const a = laidOut(song(), TEXT.replace('[G]la lo', 'l[G]a lo'))
    const line = resolveRows(a, 'simple').find((r) => r.kind === 'line')
    if (line?.kind !== 'line') throw new Error('no line')
    expect(line.tokens[0].chords).toEqual([{ name: 'G', at: 1, t: 2, placed: true }])
  })
  it('give a heading the time of the row under it, and a heading above a pickup chord the first section', () => {
    const a = laidOut(song(), TEXT)
    const rows = resolveRows(a, 'simple')
    const heads = rows.flatMap((r) => (r.kind === 'section' ? [[r.label, r.t]] : []))
    expect(heads).toEqual([['Verse', 0], ['Outro', 10]])
    expect(sectionIndexAt(a, 0)).toBe(0)
    expect(sectionIndexAt(a, 10)).toBe(1)
    expect(sectionIndexAt(a, 11)).toBe(1)
  })
  it('lets a chord that is gone from the song disappear', () => {
    const a = laidOut(song(), TEXT)
    expect(textOf(removeChordAt(a, 4))).toBe(TEXT.replace('[Am]lu', 'lu'))
  })
  it('puts a chord added in the Chords view over the word sung then, or in the chord row it falls in, or in a new row', () => {
    const a = laidOut(song(), TEXT)
    expect(textOf(setChordAt(a, 3, 'Em'))).toBe(TEXT.replace('[G]la lo', '[G]la [Em]lo'))
    // between the outro's two chords (G at 10, Am at 12), the row they are on
    const b = setChordAt(a, 11, 'Dm')
    expect(textOf(b).endsWith('[G] [Dm] [Am]')).toBe(true)
    // after the last row: it goes on that row
    const c = setChordAt(a, 16, 'Em')
    expect(textOf(c).endsWith('[G] [Am] [Em]')).toBe(true)
  })
  it('puts a chord added between two rows in its own row at its time', () => {
    const a = laidOut({ ...song(), lines: [{ t: 2, end: 6, words: [word('la', 2), word('lo', 3)] }, { t: 14, end: 16, words: [word('mi', 14)] }], chords: [chord(2, 4, 'G'), chord(14, 16, 'C')], sections: [] }, '[G]la lo\n[C]mi')
    const b = setChordAt(a, 9, 'Dm')
    expect(shape(resolveRows(b, 'simple'))).toEqual(['[G]la lo', 'Dm', '[C]mi'])
  })
  it('keeps the place of a chord that is renamed in the Chords view', () => {
    const a = laidOut(song(), TEXT)
    const renamed = { ...a, chords: a.chords.map((c) => (c.t === 4 ? { ...c, basic: 'Asus', simple: 'Asus', complex: 'Asus' } : c)) }
    expect(textOf(renamed)).toBe(TEXT.replace('[Am]lu', '[Asus]lu'))
  })
  it('puts a chord that was moved in the Chords view where its new timing says', () => {
    const a = laidOut(song(), TEXT.replace('[Am]lu le', 'lu le[Am]'))
    // Am now starts at 3.5, no longer where the layout has it: over the word sung then
    const moved = { ...a, chords: a.chords.map((c) => (c.t === 4 ? { ...c, t: 3.5, end: 6 } : c)) }
    expect(textOf(moved)).toBe(TEXT.replace('[G]la lo [Am]lu le', '[G]la [Am]lo lu le'))
  })
  it('follows the chord detail: a chord that is not a change at that level is not shown', () => {
    const a = laidOut(song(), TEXT)
    const fuller = { ...a, chords: a.chords.map((c) => (c.t === 4 ? { ...c, basic: 'G', simple: 'Am', complex: 'Am7' } : c)) }
    // at the basic level the Am is a G after a G: no change
    expect(shape(resolveRows(fuller, 'basic'))).toContain('[G]la lo lu le')
    expect(shape(resolveRows(fuller, 'complex'))).toContain('[G]la lo [Am7]lu le')
  })
  it('puts lines the layout does not name in by time', () => {
    const a = laidOut(song(), TEXT)
    const more = { ...a, lines: [...a.lines, { t: 12, end: 13, words: [word('hey', 12)] }] }
    const rows = shape(resolveRows(more, 'simple'))
    expect(rows.indexOf('hey')).toBeGreaterThan(rows.indexOf('# Outro') - 1)
    expect(rows).toContain('hey')
  })
  it('drops a row for a line that is not there', () => {
    const a = laidOut(song(), TEXT)
    const fewer = { ...a, lines: a.lines.slice(0, 1) }
    expect(shape(resolveRows(fewer, 'simple'))).not.toContain('[F]mi mo [C]mu ma')
  })
  it('stays valid when Tap moves the words of a line', () => {
    const a = laidOut(song(), TEXT)
    const tapped = retimeWords(a, 0, [{ t: 2.2 }, { t: 3.2 }, { t: 4.2 }, { t: 5.2 }])
    expect(tapped.layout).toBe(a.layout)
    expect(textOf(tapped)).toBe(TEXT)
  })
})
describe('a stored layout', () => {
  it('is saved as rows of arrays in ms and read back', () => {
    const a = laidOut(song(), TEXT)
    const stored = toStored(a)
    expect(stored.layout?.[0]).toEqual(['h', 'Verse', 2000])
    expect(stored.layout?.[1]).toEqual(['c', [0]])
    expect(stored.layout?.[2]).toEqual(['l', 0, [[2000, 0, 0], [4000, 2, 0]]])
    expect(parseAnalysis(JSON.parse(JSON.stringify(stored))).layout).toEqual(a.layout)
  })
  it('drops the rows that make no sense, one by one, and nothing is left without any', () => {
    const raw = { ...toStored(song()), layout: ['x', 5, ['h'], ['h', 3], ['c', ['a']], ['l', -1, []], ['l', 1.5, []], ['l', 0, [[1, 0, 0], [NaN, 0, 0], [1, -1, 0], [1, 0, 0.5], 'q']], ['h', 'Ok']] }
    const read = parseAnalysis(JSON.parse(JSON.stringify(raw)) as never)
    expect(read.layout).toEqual([{ k: 'l', line: 0, spots: [{ t: 0.001, w: 0, c: 0 }] }, { k: 'h', label: 'Ok' }])
    expect(parseAnalysis({ ...toStored(song()), layout: ['x', 3] } as never).layout).toBeUndefined()
    expect(parseAnalysis({ ...toStored(song()), layout: 'no' } as never).layout).toBeUndefined()
  })
  it('is cut to 2000 rows and 20 spots a line', () => {
    const many = Array.from({ length: 2100 }, () => ['h', 'x'])
    expect(parseAnalysis({ ...toStored(song()), layout: many } as never).layout).toHaveLength(2000)
    const spots = Array.from({ length: 30 }, () => [1, 0, 0])
    const read = parseAnalysis({ ...toStored(song()), layout: [['l', 0, spots]] } as never)
    expect(read.layout?.[0]).toMatchObject({ k: 'l' })
    expect(read.layout?.[0].k === 'l' && read.layout[0].spots).toHaveLength(20)
  })
  it('does not break the view when it is junk', () => {
    const a = { ...song(), layout: [{ k: 'l' as const, line: 7, spots: [] }, { k: 'c' as const, starts: [] }, { k: 'h' as const, label: 'Only' }] }
    // the sections the layout does not have get their headings by timing (the first goes on top of the pickup chord)
    expect(shape(resolveRows(a, 'simple'))).toEqual(['# Verse', 'C', '# Only', '[G]la lo [Am]lu le', '[F]mi mo [C]mu ma', '# Outro', 'G Am'])
  })
})

describe('sections in a laid-out song, treated like chords', () => {
  it('a heading can move without changing the section, and follows a rename', () => {
    const a = laidOut(song(), '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n\n{comment: Outro}\n[F]mi mo [C]mu ma\n[G] [Am]')
    expect(a.sections).toEqual(song().sections)
    const renamed = { ...a, sections: [a.sections[0], { ...a.sections[1], label: 'Ending' }] }
    expect(shape(resolveRows(renamed, 'simple'))).toEqual(['# Verse', 'C', '[G]la lo [Am]lu le', '# Ending', '[F]mi mo [C]mu ma', 'G Am'])
  })
  it('a section added later gets its heading by timing; a deleted one loses its heading; own headings stay', () => {
    const a = laidOut(song(), '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n{comment: Softly}\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]')
    const added = { ...a, sections: [...a.sections, { t: 6, end: 10, label: 'Lift' }].sort((x, y) => x.t - y.t) }
    expect(shape(resolveRows(added, 'simple'))).toEqual(['# Verse', 'C', '[G]la lo [Am]lu le', '# Lift', '# Softly', '[F]mi mo [C]mu ma', '# Outro', 'G Am'])
    const deleted = { ...a, sections: [a.sections[0]] }
    expect(shape(resolveRows(deleted, 'simple'))).toEqual(['# Verse', 'C', '[G]la lo [Am]lu le', '# Softly', '[F]mi mo [C]mu ma', 'G Am'])
  })
  it('a layout saved before headings were tied matches them by name', () => {
    const a = laidOut(song(), TEXT)
    const old = { ...a, layout: a.layout!.map((r) => (r.k === 'h' ? { k: 'h' as const, label: r.label } : r)) }
    const stored = parseAnalysis(toStored(old) as never)
    expect(shape(resolveRows({ ...stored, sections: [stored.sections[0], { ...stored.sections[1], label: 'Ending' }] }, 'simple'))).toContain('# Verse')
    expect(shape(resolveRows(stored, 'simple')).filter((x) => x.startsWith('#'))).toEqual(['# Verse', '# Outro'])
  })
  it('stores what each heading stands for', () => {
    const a = laidOut(song(), '{comment: Verse}\n[C]\n[G]la lo [Am]lu le\n{comment: Softly}\n[F]mi mo [C]mu ma\n\n{comment: Outro}\n[G] [Am]')
    expect(toStored(a).layout?.filter((r) => r[0] === 'h')).toEqual([
      ['h', 'Verse', 2000],
      ['h', 'Softly', false],
      ['h', 'Outro', 10000],
    ])
    expect(parseAnalysis(toStored(a) as never).layout).toEqual(a.layout)
  })
})
