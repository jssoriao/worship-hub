import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { DEFAULT_THEME, PAGE, foregroundOn, hexOfOklch, luminance, oklchOf, readableOn, themeFromMetadata, themeVariables, type ThemeName } from '../src/shared/theme.ts'
const contrast = (a: string, b: string) => {
  const [x, y] = [luminance(a), luminance(b)]
  return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05)
}
// the real palette: the token blocks of index.css, read as hex
const css = readFileSync(join(process.cwd(), 'src/web/index.css'), 'utf8')
function palette(theme: ThemeName): Record<string, string> {
  const block = (selector: string) => {
    const start = css.indexOf(`${selector} {`)
    return css.slice(start, css.indexOf('\n}', start))
  }
  const shared = block(':root')
  const text = theme === 'dark' ? `${shared}\n${block(":root[data-theme='dark']")}` : `${shared}\n${block(":root[data-theme='dark']")}\n${block(":root[data-theme='light']")}`
  const tokens: Record<string, string> = {}
  for (const [, name, value] of text.matchAll(/^\s+--([\w-]+):\s*(.+);/gm)) tokens[name] = value
  const hue = Number(tokens['surface-hue'])
  const hex = (name: string): string => {
    const value = tokens[name]
    if (/^#[0-9a-f]{6}$/i.test(value)) return value
    const o = /^oklch\(([\d.]+) ([\d.]+) (?:var\(--surface-hue\)|([\d.]+))\)$/.exec(value)
    if (o) return hexOfOklch(Number(o[1]), Number(o[2]), o[3] ? Number(o[3]) : hue)
    const ref = /^var\(--([\w-]+)\)$/.exec(value)
    if (ref) return hex(ref[1])
    throw new Error(`token --${name} is not a plain colour: ${value}`)
  }
  const out: Record<string, string> = {}
  for (const name of Object.keys(tokens)) {
    try {
      out[name] = hex(name)
    } catch {
      // a mix or an alpha colour: not a plain pair
    }
  }
  return out
}
const PAIRS: [text: string, on: string, min: number][] = [
  ['foreground', 'background', 4.5],
  ['foreground', 'card', 4.5],
  ['foreground', 'popover', 4.5],
  ['foreground', 'secondary', 4.5],
  ['foreground', 'sidebar', 4.5],
  ['muted-foreground', 'background', 4.5],
  ['muted-foreground', 'card', 4.5],
  ['muted-foreground', 'secondary', 4.5],
  ['highlight', 'background', 4.5],
  ['highlight', 'card', 4.5],
  ['ring', 'background', 3],
  ['ring', 'card', 3],
  ['brand-foreground', 'brand', 4.5],
  ['destructive', 'background', 4.5],
  ['destructive-foreground', 'destructive', 4.5],
  ['accent-2', 'background', 3],
  ['success', 'background', 4.5],
  ['success', 'card', 4.5],
  ['warning', 'background', 4.5],
  ['warning', 'card', 4.5],
  ['destructive', 'card', 4.5],
  ['highlight', 'secondary', 4.5],
  ['primary-foreground', 'primary', 4.5],
  ['sidebar-primary-foreground', 'sidebar-primary', 4.5],
  ['solo-foreground', 'solo', 4.5],
  ['paper-foreground', 'paper', 4.5],
  ['paper-muted', 'paper', 4.5],
  ['paper-muted', 'paper-hover', 4.5],
  ['night-foreground', 'night', 4.5],
  ['night-muted', 'night', 4.5],
  ['night-chord', 'night', 4.5],
]
describe.each(['dark', 'light'] as const)('palette in %s', (theme) => {
  const colours = palette(theme)
  it('has the page colour that theme.ts and index.html expect', () => {
    expect(contrast(colours.background, PAGE[theme])).toBeLessThan(1.05)
  })
  it.each(PAIRS)('%s on %s reads at %s or more', (text, on, min) => {
    expect(contrast(colours[text], colours[on])).toBeGreaterThanOrEqual(min)
  })
})
it('keeps gold off the light page as text, where it fails (the reason Light has its own highlight)', () => {
  expect(contrast(palette('light').brand, palette('light').background)).toBeLessThan(3)
})
describe('church theme', () => {
  it('reads the theme from metadata, as a JSON string or an object, and drops bad values', () => {
    expect(themeFromMetadata('{"theme":{"brand":"#2563eb","brand2":"#7c3aed","appName":" Our Hub "}}')).toEqual({ brand: '#2563eb', brand2: '#7c3aed', appName: 'Our Hub' })
    expect(themeFromMetadata({ theme: { brand: 'red', brand2: '#12345', appName: '' } })).toEqual({})
    expect(themeFromMetadata('not json')).toEqual({})
    expect(themeFromMetadata(null)).toEqual({})
    // a colour is a colour, not CSS that could break out of the variable
    expect(themeFromMetadata({ theme: { brand: '#000000; background: url(x)' } })).toEqual({})
  })
  it('puts readable text on the brand colour', () => {
    for (const brand of ['#2563eb', '#fde047', '#16a34a', '#111827', '#f97316', '#ffffff', '#000000']) {
      expect(contrast(brand, foregroundOn(brand))).toBeGreaterThanOrEqual(4.5)
    }
    expect(foregroundOn(DEFAULT_THEME.brand)).not.toBe('#ffffff') // the gold takes dark text
    expect(foregroundOn('#2563eb')).toBe('#ffffff')
    expect(foregroundOn('#fde047')).not.toBe('#ffffff') // yellow takes dark text
  })
  it('lifts brand-coloured text and rings for a dark brand colour', () => {
    const vars = themeVariables({ brand: '#1e1b4b' }, 'dark')
    expect(vars['--brand']).toBe('#1e1b4b')
    const l = Number(/oklch\(([\d.]+)/.exec(vars['--highlight'])?.[1])
    expect(l).toBeGreaterThanOrEqual(0.8)
    expect(oklchOf('#1e1b4b').l).toBeLessThan(0.4)
  })
  it('keeps brand-coloured text and rings readable on the page of each theme', () => {
    for (const brand of ['#111827', '#fde047', '#1e1b4b', '#2563eb', '#f1b070', '#ffffff', '#16a34a']) {
      for (const theme of ['dark', 'light'] as const) {
        const { highlight, ring } = readableOn(brand, theme)
        const hex = (value: string) => {
          const [l, c, h] = /oklch\(([\d.]+) ([\d.]+) ([\d.]+)\)/.exec(value)!.slice(1).map(Number)
          return hexOfOklch(l, c, h)
        }
        expect(contrast(hex(highlight), PAGE[theme]), `${brand} highlight on ${theme}`).toBeGreaterThanOrEqual(4.5)
        expect(contrast(hex(ring), PAGE[theme]), `${brand} ring on ${theme}`).toBeGreaterThanOrEqual(3)
      }
    }
  })
  it('builds readable variables for several church colours in both themes', () => {
    for (const brand of ['#111827', '#fde047', '#1e1b4b', '#2563eb', '#f1b070', '#ffffff', '#000000', '#16a34a']) {
      for (const theme of ['dark', 'light'] as const) {
        const vars = themeVariables({ brand, brand2: '#7c3aed' }, theme)
        expect(vars['--brand'], `${brand} ${theme}`).toBe(brand)
        expect(contrast(brand, vars['--brand-foreground']), `${brand} text on brand in ${theme}`).toBeGreaterThanOrEqual(4.5)
        for (const name of ['--highlight', '--ring']) expect(vars[name], `${name} ${brand} ${theme}`).toMatch(/^oklch\(/)
      }
    }
  })
  it('changes nothing for a church without colours, and tints the surfaces for one with a brand colour', () => {
    expect(themeVariables({ appName: 'Our Hub' }, 'light')).toEqual({})
    const vars = themeVariables({ brand: '#2563eb', brand2: '#7c3aed' }, 'light')
    expect(vars['--surface-hue']).toBe(vars['--brand-hue'])
    expect(vars['--brand-2']).toBe('#7c3aed')
    expect(themeVariables({ brand2: '#7c3aed' }, 'dark')).toEqual({ '--brand-2': '#7c3aed' })
  })
  it('has a default theme that matches the palette in index.css', () => {
    expect(palette('dark').brand.toLowerCase()).toBe(DEFAULT_THEME.brand)
    expect(palette('dark')['brand-2'].toLowerCase()).toBe(DEFAULT_THEME.brand2)
  })
})
