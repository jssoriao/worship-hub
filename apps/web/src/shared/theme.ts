/**
 * Church branding (white label). A church sets up to two colours, and optionally an app name and a
 * logo; every other colour in src/web/index.css is derived from them. Stored as JSON in the church's
 * `organizations.metadata` (`{ "theme": { "brand": "#2563eb", "brand2": "#6366f1", "appName": "..." } }`,
 * set with `pnpm churches theme`), the logo in `organizations.logo`.
 *
 * The app has two themes, Dark and Light (a person's choice, see src/web/lib/theme-mode.ts). Without a church theme the CSS
 * palette in src/web/index.css applies as it is. With one, the colour maths here keeps it readable on the page of the theme
 * in use: text on the brand colour is light or near-black, whichever reads better, and brand-coloured text and focus rings
 * are lightened on the dark page and darkened on the light one until they pass WCAG contrast.
 */
export type ThemeName = 'light' | 'dark'
/** The page colour of each theme (the default palette's `--background`), which brand-coloured text must read on. */
export const PAGE: Record<ThemeName, string> = { dark: '#0a162c', light: '#fbf3e6' }
export interface ChurchTheme {
  /** main colour: buttons, focus, the selected thing (#rrggbb) */
  brand?: string
  /** second colour: the other end of gradients and the page glow (#rrggbb) */
  brand2?: string
  /** shown instead of "Worship Hub" */
  appName?: string
}

/** The default palette (navy, amber gold, copper): the same values as the defaults in src/web/index.css. */
export const DEFAULT_THEME = { brand: '#f1b070', brand2: '#b06e4f', appName: 'Worship Hub' } as const

const HEX = /^#[0-9a-f]{6}$/i
export const isHexColour = (value: unknown): value is string => typeof value === 'string' && HEX.test(value)

/** The theme in a church's metadata (a JSON string, as Better Auth stores it, or an object); bad values are dropped. */
export function themeFromMetadata(metadata: unknown): ChurchTheme {
  let data: unknown = metadata
  if (typeof metadata === 'string') {
    try {
      data = JSON.parse(metadata)
    } catch {
      return {}
    }
  }
  const theme = (data as { theme?: Record<string, unknown> } | null)?.theme
  if (!theme || typeof theme !== 'object') return {}
  const appName = typeof theme.appName === 'string' ? theme.appName.trim().slice(0, 40) : ''
  return {
    ...(isHexColour(theme.brand) ? { brand: theme.brand } : {}),
    ...(isHexColour(theme.brand2) ? { brand2: theme.brand2 } : {}),
    ...(appName ? { appName } : {}),
  }
}

// ---------------------------------------------------------------- colour maths (sRGB -> OKLCH)

const toLinear = (c: number) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4)

function rgbOf(hex: string): [number, number, number] {
  const n = Number.parseInt(hex.slice(1), 16)
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255].map((v) => v / 255) as [number, number, number]
}

/** WCAG relative luminance, 0 (black) to 1 (white). */
export function luminance(hex: string): number {
  const [r, g, b] = rgbOf(hex).map(toLinear)
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

/** WCAG contrast ratio between two luminances. */
export const contrastOf = (a: number, b: number) => (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)

/** OKLCH lightness, chroma and hue of a colour. */
export function oklchOf(hex: string): { l: number; c: number; h: number } {
  const [r, g, b] = rgbOf(hex).map(toLinear)
  const l_ = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
  const m_ = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
  const s_ = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
  const L = 0.2104542553 * l_ + 0.793617785 * m_ - 0.0040720468 * s_
  const A = 1.9779984951 * l_ - 2.428592205 * m_ + 0.4505937099 * s_
  const B = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.808675766 * s_
  const h = (Math.atan2(B, A) * 180) / Math.PI
  return { l: L, c: Math.hypot(A, B), h: h < 0 ? h + 360 : h }
}

/** sRGB hex of an OKLCH colour (chroma is reduced until it fits the screen's colours). */
export function hexOfOklch(l: number, c: number, h: number): string {
  const rad = (h * Math.PI) / 180
  const encode = (v: number) => (v <= 0.0031308 ? 12.92 * v : 1.055 * v ** (1 / 2.4) - 0.055)
  for (let chroma = c; ; chroma -= 0.005) {
    const A = Math.max(chroma, 0) * Math.cos(rad)
    const B = Math.max(chroma, 0) * Math.sin(rad)
    const l_ = (l + 0.3963377774 * A + 0.2158037573 * B) ** 3
    const m_ = (l - 0.1055613458 * A - 0.0638541728 * B) ** 3
    const s_ = (l - 0.0894841775 * A - 1.291485548 * B) ** 3
    const rgb = [
      4.0767416621 * l_ - 3.3077115913 * m_ + 0.2309699292 * s_,
      -1.2684380046 * l_ + 2.6097574011 * m_ - 0.3413193965 * s_,
      -0.0041960863 * l_ - 0.7034186147 * m_ + 1.707614701 * s_,
    ]
    if (chroma <= 0 || rgb.every((v) => v >= -0.0005 && v <= 1.0005)) {
      const hex = rgb.map((v) => Math.round(Math.min(1, Math.max(0, encode(Math.min(1, Math.max(0, v))))) * 255).toString(16).padStart(2, '0'))
      return `#${hex.join('')}`
    }
  }
}
export const NEAR_BLACK = '#0a162c'
/** Text colour on the brand colour: white unless near-black reads clearly better. */
export function foregroundOn(hex: string): string {
  const bg = luminance(hex)
  return contrastOf(bg, 1) >= 4.5 || contrastOf(bg, 1) >= contrastOf(bg, luminance(NEAR_BLACK)) ? '#ffffff' : NEAR_BLACK
}
/**
 * The brand-coloured text (`--highlight`) and focus ring (`--ring`) for a brand colour on the page of a theme. Dark: lifted to
 * at least 0.8 and 0.7 lightness. Light: darkened until the text has contrast 4.5 and the ring 3 on the parchment page.
 */
export function readableOn(brand: string, theme: ThemeName): { highlight: string; ring: string } {
  const { l, c, h } = oklchOf(brand)
  const chroma = Math.min(c, 0.2)
  const css = (lightness: number) => `oklch(${lightness.toFixed(3)} ${chroma.toFixed(3)} ${h.toFixed(1)})`
  if (theme === 'dark') return { highlight: css(Math.max(l, 0.8)), ring: css(Math.max(l, 0.7)) }
  const page = luminance(PAGE.light)
  const darken = (target: number) => {
    let lightness = Math.min(l, 0.6)
    while (lightness > 0.05 && contrastOf(luminance(hexOfOklch(lightness, chroma, h)), page) < target) lightness -= 0.01
    return css(lightness)
  }
  return { highlight: darken(4.5), ring: darken(3) }
}
/**
 * The CSS variables a church's theme changes on top of the palette in index.css (for the theme in use). A church with no
 * brand colour changes nothing here; one with a brand colour also tints the surfaces with its hue.
 */
export function themeVariables(theme: ChurchTheme, mode: ThemeName = 'dark'): Record<string, string> {
  const vars: Record<string, string> = {}
  if (theme.brand2) vars['--brand-2'] = theme.brand2
  if (theme.brand) {
    const { h } = oklchOf(theme.brand)
    const { highlight, ring } = readableOn(theme.brand, mode)
    vars['--brand'] = theme.brand
    vars['--brand-foreground'] = foregroundOn(theme.brand)
    vars['--brand-hue'] = h.toFixed(1)
    vars['--surface-hue'] = h.toFixed(1)
    vars['--highlight'] = highlight
    vars['--ring'] = ring
  }
  return vars
}
