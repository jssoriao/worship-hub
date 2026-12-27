// contracts/openapi.json is what the native apps generate their clients from: it must match the real API.
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import SwaggerParser from '@apidevtools/swagger-parser'
import { beforeEach, describe, expect, it } from 'vitest'
import * as z from 'zod'
import { serviceFull, serviceSummary, song } from '../src/api/contract.ts'
import { Memo } from '../src/api/data.ts'
import { buildSpec } from '../src/api/openapi.ts'
import type { Db } from '../src/db/client.ts'
import { testApp } from './app.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'

const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const SONG = 'song_aaaaaaaaaaaaaaaaaaaaaaaa'
const WHO = 'user=editor; church=' + A
let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
const app = testApp(() => ({ db, memo: new Memo() }))
const get = async (path: string) => {
  const res = await app.call(path, WHO)
  expect(res.status).toBe(200)
  return res.json()
}
/** The answer must parse AND lose nothing: a field the schema does not know would be stripped and show up here. */
const matches = (schema: z.ZodType, body: unknown) => expect(schema.parse(body)).toEqual(body)

describe('openapi.json', () => {
  it('is up to date (run `pnpm contract` after changing a route or contract.ts)', async () => {
    const file = resolve(import.meta.dirname, '../../../contracts/openapi.json')
    expect(JSON.parse(await readFile(file, 'utf8'))).toEqual(JSON.parse(JSON.stringify(await buildSpec())))
  })
  it('is a valid OpenAPI document', async () => {
    await SwaggerParser.validate(JSON.parse(JSON.stringify(await buildSpec())))
  })
})

describe('answers match their schemas', () => {
  beforeEach(async () => {
    ;({ pg, db } = await freshDb())
    await seedChurch(pg, A, 'a')
    await seedUser(pg, 'editor')
    await seedMember(pg, A, 'editor', 'editor')
    await pg.query(`insert into songs (id, organization_id, title, artist, music_key, bpm, meter, has_stems) values ($1, $2, 'Song A', 'Someone', 'E', 72, 4, true)`, [SONG, A])
  })
  it('songs', async () => {
    const list = await get('/api/songs/index.json')
    expect(list).toHaveLength(1)
    matches(z.array(song), list)
  })
  it('services: list, next and one with every kind of line', async () => {
    const made = await app.call('/api/church/services', WHO, { method: 'POST', body: JSON.stringify({ date: '2031-03-02', time: '09:30', title: 'Sunday' }) })
    const id = ((await made.json()) as { service: { id: string } }).service.id
    const items = [
      { kind: 'header', title: 'Worship' },
      { songId: SONG, key: 'G', notes: 'slow start', links: [{ url: 'https://example.com/a', label: 'Demo' }] },
      { kind: 'assignment', title: 'Lead Vocals', people: [{ name: 'Guest' }, { userId: 'editor' }] },
      { kind: 'item', title: 'Prayer' },
    ]
    expect((await app.call(`/api/church/services/${id}/items`, WHO, { method: 'PUT', body: JSON.stringify({ items }) })).status).toBe(200)
    const list = await get('/api/church/services')
    matches(z.object({ services: z.array(serviceSummary) }), list)
    const next = (await get('/api/church/services/next?from=2031-01-01')) as { service: { items: unknown[] } }
    expect(next.service.items).toHaveLength(4)
    matches(z.object({ service: serviceFull.nullable() }), next)
    matches(z.object({ service: serviceFull.nullable() }), await get('/api/church/services/next?from=2040-01-01'))
    matches(z.object({ service: serviceFull }), await get(`/api/church/services/${id}`))
  })
})
