import { describe, expect, it } from 'vitest'
import { DEFAULT_MODE, THEME_COLOURS, parseMode, resolveTheme } from './theme-mode'
describe('theme setting', () => {
  it('starts on Dark and ignores values it does not know', () => {
    expect(DEFAULT_MODE).toBe('dark')
    expect(parseMode(null)).toBe('dark')
    expect(parseMode('sepia')).toBe('dark')
    for (const mode of ['light', 'dark', 'system'] as const) expect(parseMode(mode)).toBe(mode)
  })
  it('follows the choice, and the system for System', () => {
    expect(resolveTheme('light', true)).toBe('light')
    expect(resolveTheme('dark', false)).toBe('dark')
    expect(resolveTheme('system', true)).toBe('dark')
    expect(resolveTheme('system', false)).toBe('light')
  })
  it('has a browser colour for each theme', () => {
    expect(THEME_COLOURS.dark).toBe('#0a162c')
    expect(THEME_COLOURS.light).toBe('#fbf3e6')
  })
})
