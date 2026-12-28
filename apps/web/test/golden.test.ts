// contracts/golden/chords.json is what the native apps check their chord and chart rules against: it must be what this code
// answers. `pnpm golden` rewrites it (GOLDEN_WRITE=1).
import { readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { expect, it } from 'vitest'
import { golden } from '../src/web/lib/golden'

const file = resolve(import.meta.dirname, '../../../contracts/golden/chords.json')

it('contracts/golden/chords.json is up to date (run `pnpm golden` after changing the chord or chart rules)', async () => {
  const now = JSON.parse(JSON.stringify(golden()))
  if (process.env.GOLDEN_WRITE === '1') await writeFile(file, `${JSON.stringify(now, null, 1)}\n`)
  expect(JSON.parse(await readFile(file, 'utf8'))).toEqual(now)
})
