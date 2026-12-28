// contracts/openapi.json is what the native apps generate their clients from: it must match the real API.
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import SwaggerParser from '@apidevtools/swagger-parser'
import { beforeEach, describe, expect, it } from 'vitest'
import * as z from 'zod'
import { aiJob, aiUsage, analysis, analysisVersion, arrangement, arrangementInfo, joinInfo, joinLink, member, role, serviceFull, serviceSummary, song, songAdmin, stemManifest } from '../src/api/contract.ts'
import { Memo } from '../src/api/data.ts'
import { buildSpec, OPERATION_IDS } from '../src/api/openapi.ts'
import type { Db } from '../src/db/client.ts'
import { testApp } from './app.ts'
import { FakeR2 } from './fake-r2.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'

const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const SONG = 'song_aaaaaaaaaaaaaaaaaaaaaaaa'
const WHO = 'user=editor; church=' + A
let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let r2: FakeR2
const app = testApp(() => ({ db, memo: new Memo(), files: r2 }))
const get = async (path: string) => {
  const res = await app.call(path, WHO)
  expect(res.status).toBe(200)
  return res.json()
}
/** The answer must parse AND lose nothing: a field the schema does not know would be stripped and show up here. */
const matches = (schema: z.ZodType, body: unknown) => expect(schema.parse(body)).toEqual(body)

type Spec = { paths: Record<string, Record<string, { operationId: string }>> }
describe('openapi.json', () => {
  it('describes every route of the app, and names each operation once', async () => {
    const spec = (await buildSpec()) as Spec
    const described = new Set(Object.entries(spec.paths).flatMap(([path, item]) => Object.keys(item).map((method) => `${method.toUpperCase()} ${path}`)))
    // Better Auth's endpoints come from its own description (AUTH_PATHS); platform admin and local development routes are not for the apps
    const routes = app.app.routes
      .filter((r) => ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(r.method) && !r.path.endsWith('*') && !/^\/api\/(platform|dev)\//.test(r.path))
      .map((r) => `${r.method} ${r.path.replace(/:(\w+)/g, '{$1}')}`)
    expect(routes.filter((r) => !described.has(r))).toEqual([])
    const ids = Object.values(spec.paths).flatMap((item) => Object.values(item).map((op) => op.operationId))
    expect(new Set(ids).size).toBe(ids.length)
    expect(Object.keys(OPERATION_IDS).filter((k) => !described.has(k))).toEqual([])
  })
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
    r2 = new FakeR2()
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
  it('people, links, join, arrangements, credits and the song files', async () => {
    await seedUser(pg, 'owner')
    await seedMember(pg, A, 'owner', 'owner')
    const OWNER = 'user=owner; church=' + A
    const send = async (path: string, who: string, method: string, body?: unknown, ok = 200) => {
      const res = await app.call(path, who, { method, ...(body === undefined ? {} : { body: JSON.stringify(body) }) })
      expect(res.status).toBe(ok)
      return res.json()
    }
    // people
    const people = (await send('/api/church/members', OWNER, 'GET')) as { members: unknown[] }
    expect(people.members).toHaveLength(2)
    matches(z.object({ members: z.array(member), manageable: z.array(role), me: z.string() }), people)
    matches(member, await send('/api/church/members', OWNER, 'POST', { email: 'new@example.com', name: 'New', role: 'member' }, 201))
    // links and joining
    const made = (await send('/api/church/links', OWNER, 'POST', { role: 'member', singleUse: false }, 201)) as { link: unknown; path: string }
    matches(z.object({ link: joinLink, path: z.string() }), made)
    matches(z.object({ links: z.array(joinLink), roles: z.array(role) }), await send('/api/church/links', OWNER, 'GET'))
    matches(joinInfo, await send(`/api/join${made.path.slice('/join'.length)}`, 'user=x; church=none', 'GET'))
    // arrangements
    const ARR = 'arr_aaaaaaaaaaaaaaaaaaaaaaaa'
    matches(arrangement, await send(`/api/songs/${SONG}/arrangements/${ARR}`, OWNER, 'PUT', { name: 'Sunday', sections: [], blocks: [{ x: 1 }], extra: true }))
    matches(arrangement, await send(`/api/songs/${SONG}/arrangements/${ARR}`, OWNER, 'GET'))
    matches(z.array(arrangementInfo), await send(`/api/songs/${SONG}/arrangements`, OWNER, 'GET'))
    // credits
    const credits = (await send('/api/church/ai', OWNER, 'GET')) as { usage: unknown; jobs: unknown[] }
    matches(z.object({ usage: aiUsage, jobs: z.array(aiJob) }), credits)
    // the song's files
    await r2.put(`churches/${A}/songs/${SONG}/stems/manifest.json`, JSON.stringify(manifest))
    await r2.put(`churches/${A}/songs/${SONG}/analysis.json`, JSON.stringify(stored))
    await r2.put(`churches/${A}/songs/${SONG}/chart.pro`, '{title: Example}\n[G]La la')
    matches(stemManifest, await get(`/api/songs/${SONG}/stems/manifest.json`))
    matches(analysis, await get(`/api/songs/${SONG}/analysis.json`))
    // saving an analysis keeps the replaced one, which can be listed and read back
    await send(`/api/songs/${SONG}/analysis.json`, OWNER, 'PUT', stored)
    const history = (await send(`/api/songs/${SONG}/analysis/history`, OWNER, 'GET')) as { file: string }[]
    expect(history).toHaveLength(1)
    matches(z.array(analysisVersion), history)
    matches(analysis, await get(`/api/songs/${SONG}/analysis/history/${history[0].file}`))
    matches(z.array(songAdmin), await send('/api/songs/admin.json', OWNER, 'GET'))
  })
})

/** A made-up song's analysis in its stored form: a chord, a section, a line with an unsure word, key change and layout. */
const stored = {
  v: 1,
  key: 'G',
  bpm: 72,
  beats: [[0, 1], [833, 2]],
  chords: [[0, 1666, 'G', 'G', 'G', ''], [1666, 3332, 'C', 'C', 'Cmaj7', 'E']],
  sections: [[0, 3332, 'Verse']],
  lines: [[0, 3000, [['la', 0, 500], ['la', 600, 900, 35]], [[0, 0, 1]]]],
  barsPerLine: 2,
  keys: [[1666, 'C']],
  layout: [['h', 'Verse', 0], ['c', [0]], ['l', 0, [[0, 0, 1]]]],
}
const manifest = {
  title: 'Example',
  // `src` (what publishing made it from) is not described: a client must still read the manifest
  stems: [{ file: 'bass.mp3', name: 'Bass', group: '', peaks: [0, 128, 255], v: { standard: 'ab12cd34' }, src: { standard: 'x' } }],
  tiers: [{ id: 'standard', bytes: 1000 }, { id: 'original' }],
  music: { key: 'G', bpm: 72, meter: 4, beats: [0, 833], downbeats: [0], sections: [{ t: 0, label: 'Verse' }] },
}
