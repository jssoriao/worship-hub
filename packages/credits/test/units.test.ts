import { describe, expect, it } from 'vitest'
import { dollarsOf, mills, monthLabel, monthStartUtc, nextMonthStartUtc, startedMinutes, startedSeconds } from '../src/units.ts'

describe('units', () => {
  it('converts dollars to mills', () => {
    expect(mills(0.03)).toBe(30)
    expect(mills(25)).toBe(25_000)
    expect(dollarsOf(240)).toBe('$0.240')
  })
  it('rounds time up, never below 1', () => {
    expect(startedSeconds(0)).toBe(1)
    expect(startedSeconds(1.2)).toBe(2)
    expect(startedMinutes(1)).toBe(1)
    expect(startedMinutes(60)).toBe(1)
    expect(startedMinutes(61)).toBe(2)
  })
  it('works in UTC calendar months', () => {
    const d = new Date(Date.UTC(2030, 11, 31, 23, 59))
    expect(monthStartUtc(d).toISOString()).toBe('2030-12-01T00:00:00.000Z')
    expect(nextMonthStartUtc(d).toISOString()).toBe('2031-01-01T00:00:00.000Z')
    expect(monthLabel(d)).toBe('2030-12')
  })
})
