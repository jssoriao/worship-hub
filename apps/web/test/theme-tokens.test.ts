// contracts/theme-tokens.json is what the native apps check their colours against: it must be what index.css says.
// `pnpm theme-tokens` rewrites it (THEME_TOKENS_WRITE=1).
import { readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { expect, it } from 'vitest'
import { themeTokens } from '../src/shared/theme-tokens.ts'
const file = resolve(import.meta.dirname, '../../../contracts/theme-tokens.json')
const css = await readFile(resolve(import.meta.dirname, '../src/web/index.css'), 'utf8')
it('contracts/theme-tokens.json is up to date (run `pnpm theme-tokens` after changing the colours in index.css)', async () => {
  const now = JSON.parse(JSON.stringify(themeTokens(css)))
  if (process.env.THEME_TOKENS_WRITE === '1') await writeFile(file, `${JSON.stringify(now, null, 2)}\n`)
  expect(JSON.parse(await readFile(file, 'utf8'))).toEqual(now)
})
it('converts every colour token of both themes', () => {
  const t = themeTokens(css)
  for (const theme of ['dark', 'light'] as const) {
    expect(Object.keys(t.themes[theme]).length).toBeGreaterThan(40)
    for (const c of Object.values(t.themes[theme])) {
      expect(c.hex).toMatch(/^#[0-9a-f]{6}$/)
      expect(c.alpha).toBeGreaterThanOrEqual(0)
      expect(c.alpha).toBeLessThanOrEqual(1)
    }
  }
  expect(t.glows.dark).toEqual([0.13, 0.14, 0.12])
  expect(t.glows.light).toEqual([0.35, 0.2, 0.12])
})
