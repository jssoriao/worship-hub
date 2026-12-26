import { describe, expect, it } from 'vitest'
import { pinchStep, stepScale, swipeSong } from './live-touch'
describe('swipeSong', () => {
  it('goes to the next song only from the last sheet', () => {
    expect(swipeSong(-100, 0, 2, 3, true, true)).toBe('next')
    expect(swipeSong(-100, 0, 1, 3, true, true)).toBeNull()
  })
  it('goes to the previous song only from the first sheet', () => {
    expect(swipeSong(100, 0, 0, 3, true, true)).toBe('prev')
    expect(swipeSong(100, 0, 1, 3, true, true)).toBeNull()
  })
  it('does nothing at the ends of the set', () => {
    expect(swipeSong(-100, 0, 0, 1, true, false)).toBeNull()
    expect(swipeSong(100, 0, 0, 1, false, true)).toBeNull()
  })
  it('ignores short or mostly vertical swipes', () => {
    expect(swipeSong(-60, 0, 0, 1, true, true)).toBeNull()
    expect(swipeSong(-100, 80, 0, 1, true, true)).toBeNull()
  })
})
describe('pinchStep', () => {
  it('steps only past the thresholds', () => {
    expect(pinchStep(100, 130)).toBe(1)
    expect(pinchStep(100, 70)).toBe(-1)
    expect(pinchStep(100, 110)).toBe(0)
    expect(pinchStep(0, 50)).toBe(0)
  })
})
describe('stepScale', () => {
  it('moves one step from the nearest size and stops at the ends', () => {
    expect(stepScale(1, 1)).toBe(1.15)
    expect(stepScale(1.02, -1)).toBe(0.9)
    expect(stepScale(0.6, -1)).toBe(0.6)
    expect(stepScale(2.3, 1)).toBe(2.3)
  })
})
