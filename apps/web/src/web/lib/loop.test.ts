import { describe, expect, it } from 'vitest'
import { beatsIn, joinPicks, loopPieces, srcAt } from './loop'

describe('srcAt', () => {
  it('is the recording up to the loop end, then goes round the loop', () => {
    const loop = { a: 4, b: 10 }
    expect(srcAt(3, loop)).toBe(3)
    expect(srcAt(9.5, loop)).toBe(9.5)
    expect(srcAt(10, loop)).toBe(4)
    expect(srcAt(12, loop)).toBe(6)
    expect(srcAt(16, loop)).toBe(4)
    expect(srcAt(12, null)).toBe(12)
  })
})

describe('loopPieces', () => {
  it('plays on to the loop end, then the loop again and again', () => {
    expect(loopPieces(6, 6, { a: 4, b: 10 }, 20)).toEqual([
      { at: 6, src: 6, end: 10 },
      { at: 10, src: 4, end: 10 },
      { at: 16, src: 4, end: 10 },
    ])
  })
  it('starts from before the loop and plays into it', () => {
    expect(loopPieces(1, 1, { a: 4, b: 10 }, 12)).toEqual([
      { at: 1, src: 1, end: 10 },
      { at: 10, src: 4, end: 10 },
    ])
  })
  it('makes nothing of a loop too short to play', () => {
    expect(loopPieces(0, 0, { a: 4, b: 4.1 }, 10)).toEqual([])
  })
})

describe('beatsIn', () => {
  it('places the beats of each pass at their play times', () => {
    const beats = [0, 1, 2, 3, 4, 5].map((t) => ({ t }))
    const pieces = loopPieces(2, 2, { a: 2, b: 4 }, 10)
    // play times 2..7: beats 2, 3, then 2, 3 again, then 2
    expect(beatsIn(pieces, beats, 2, 7)).toEqual([
      [2, 2],
      [3, 3],
      [4, 2],
      [5, 3],
      [6, 2],
    ])
  })
  it('leaves out beats outside the window', () => {
    const beats = [0, 1, 2, 3].map((t) => ({ t }))
    expect(beatsIn([{ at: 0, src: 0, end: 4 }], beats, 1.5, 3)).toEqual([[2, 2]])
  })
})

describe('joinPicks', () => {
  it('spans from the earlier pick to the end of the later one, in either order', () => {
    const verse = { a: 10, b: 20, label: 'Verse' }
    const chorus = { a: 30, b: 40, label: 'Chorus' }
    expect(joinPicks(chorus, verse)).toEqual({ a: 10, b: 40, label: 'Verse – Chorus' })
    expect(joinPicks(verse, verse)).toEqual(verse)
  })
})

describe('sectionItems', () => {
  it('runs each section to the next one, the last to the end, in time order', async () => {
    const { sectionItems } = await import('./loop-context')
    expect(
      sectionItems(
        [
          { t: 30, label: 'Chorus' },
          { t: 10, label: 'Verse' },
          { t: 50, label: '' },
        ],
        60,
      ),
    ).toEqual([
      { a: 10, b: 30, label: 'Verse' },
      { a: 30, b: 50, label: 'Chorus' },
      { a: 50, b: 60, label: 'Section' },
    ])
  })
})
