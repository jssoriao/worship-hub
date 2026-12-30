/**
 * The theme's colours as plain hex, for clients that cannot read the CSS (the native apps): every colour token of
 * `src/web/index.css` for Dark and Light, with oklch values and `color-mix` of the kinds the file uses resolved to
 * sRGB. Written to `contracts/theme-tokens.json` by `pnpm theme-tokens`; `test/theme-tokens.test.ts` fails when that
 * file no longer matches `index.css`. The iOS and Android tests compare their own colours with the file.
 */
import { hexOfOklch, oklchOf } from './theme.ts'

export interface ThemeColour {
  hex: string
  /** 0..1 */
  alpha: number
}
export interface ThemeTokens {
  source: string
  note: string
  /** how much of brand, brand-2 and accent-2 the page glows take, per theme (shares of 1) */
  glows: Record<'dark' | 'light', [number, number, number]>
  themes: Record<'dark' | 'light', Record<string, ThemeColour>>
}

const NOT_COLOURS = new Set(['radius', 'surface-hue', 'brand-hue', 'glow-1', 'glow-2', 'glow-3'])

/** The text of a rule's block, from its selector to the closing brace. */
function block(css: string, selector: string): string {
  const start = css.indexOf(`${selector} {`)
  if (start < 0) throw new Error(`index.css has no ${selector} block`)
  return css.slice(start, css.indexOf('\n}', start))
}

/** `a` mixed with `b` in oklch, `share` of a (the same way CSS `color-mix(in oklch, a share%, b)` does, hue by the shorter way round). */
function mixOklch(a: string, share: number, b: { l: number; c: number; h: number }): string {
  const from = oklchOf(a)
  let dh = b.h - from.h
  if (dh > 180) dh -= 360
  if (dh < -180) dh += 360
  const rest = 1 - share
  return hexOfOklch(from.l * share + b.l * rest, from.c * share + b.c * rest, (from.h + dh * rest + 360) % 360)
}

export function themeTokens(css: string): ThemeTokens {
  const themes = {} as ThemeTokens['themes']
  const glows = {} as ThemeTokens['glows']
  for (const theme of ['dark', 'light'] as const) {
    // Light is Dark's token set with its own values on top, as the CSS cascades them
    const text = [block(css, ':root'), block(css, ":root[data-theme='dark']"), ...(theme === 'light' ? [block(css, ":root[data-theme='light']")] : [])].join('\n')
    const tokens: Record<string, string> = {}
    for (const [, name, value] of text.matchAll(/^\s+--([\w-]+):\s*(.+);/gm)) tokens[name] = value
    const hue = Number(tokens['surface-hue'])
    const resolve = (name: string): ThemeColour => {
      const value = tokens[name]
      if (value === undefined) throw new Error(`${theme}: --${name} is not defined`)
      if (/^#[0-9a-f]{6}$/i.test(value)) return { hex: value.toLowerCase(), alpha: 1 }
      let m = /^oklch\(([\d.]+) ([\d.]+) (?:var\(--surface-hue\)|([\d.]+))\)$/.exec(value)
      if (m) return { hex: hexOfOklch(Number(m[1]), Number(m[2]), m[3] ? Number(m[3]) : hue), alpha: 1 }
      m = /^oklch\(([\d.]+) ([\d.]+) (?:var\(--surface-hue\)|([\d.]+)) \/ ([\d.]+)\)$/.exec(value)
      if (m) return { hex: hexOfOklch(Number(m[1]), Number(m[2]), m[3] ? Number(m[3]) : hue), alpha: Number(m[4]) }
      m = /^var\(--([\w-]+)\)$/.exec(value)
      if (m) return resolve(m[1])
      m = /^color-mix\(in oklch, var\(--([\w-]+)\) (\d+)%, transparent\)$/.exec(value)
      if (m) return { hex: resolve(m[1]).hex, alpha: Number(m[2]) / 100 }
      m = /^color-mix\(in oklch, var\(--([\w-]+)\) (\d+)%, oklch\(([\d.]+) ([\d.]+) var\(--surface-hue\)\)\)$/.exec(value)
      if (m) return { hex: mixOklch(resolve(m[1]).hex, Number(m[2]) / 100, { l: Number(m[3]), c: Number(m[4]), h: hue }), alpha: 1 }
      throw new Error(`${theme}: --${name} is a kind of value this converter does not know: ${value}`)
    }
    themes[theme] = {}
    for (const name of Object.keys(tokens)) if (!NOT_COLOURS.has(name)) themes[theme][name] = resolve(name)
    glows[theme] = [1, 2, 3].map((i) => Number.parseInt(tokens[`glow-${i}`], 10) / 100) as [number, number, number]
  }
  return {
    source: 'apps/web/src/web/index.css',
    note: 'oklch values converted to sRGB hex; alpha is 0..1; glows are shares of brand, brand-2 and accent-2 over the page. Written by `pnpm theme-tokens` in apps/web.',
    glows,
    themes,
  }
}
