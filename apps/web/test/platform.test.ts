import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Db } from '../src/db/client.ts'
import { Memo } from '../src/api/data.ts'
import { resetStorm } from '../src/api/errors.ts'
import { CACHE_KEY, storageReport } from '../src/api/storage.ts'
import { testApp } from './app.ts'
import { FakeR2 } from './fake-r2.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'
const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const B = 'org_bbbbbbbbbbbbbbbbbbbbbbbb'
const S1 = 'song_aaaaaaaaaaaaaaaaaaaaaaa1'
const S2 = 'song_aaaaaaaaaaaaaaaaaaaaaaa2'
const S3 = 'song_bbbbbbbbbbbbbbbbbbbbbbb1'
const S4 = 'song_bbbbbbbbbbbbbbbbbbbbbbb2'
const AUD = 'aud_cccccccccccccccccccccccc'
let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let files: unknown
let dbOverride: Db | undefined
const { call, settle } = testApp(() => ({ db: dbOverride ?? db, memo: new Memo(), files }))
const who = (id: string, church = 'none') => `user=${id}; church=${church}`
const ROUTES = ['/api/platform/errors', '/api/platform/errors/latest', '/api/platform/storage', '/api/platform/storage?recount=1', '/api/platform', '/api/platform/', '/api/platform/nothing']
let logged: string[]
beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  files = new FakeR2()
  dbOverride = undefined
  resetStorm()
  logged = []
  vi.spyOn(console, 'error').mockImplementation((...args: unknown[]) => void logged.push(args.map(String).join(' ')))
  await seedChurch(pg, A, 'a')
  await seedChurch(pg, B, 'b')
  for (const [id, role] of [['member-a', 'member'], ['owner-a', 'owner'], ['admin-a', 'admin']] as const) {
    await seedUser(pg, id)
    await seedMember(pg, A, id, role)
  }
  await seedUser(pg, 'owner-b')
  await seedMember(pg, B, 'owner-b', 'owner')
  await seedUser(pg, 'root')
  await pg.query(`update users set platform_admin = true where id = 'root'`)
  await pg.query(
    `insert into songs (id, organization_id, title, has_stems, audio_id) values ($1, $2, 'One', true, $5), ($3, $2, 'Two', true, null), ($4, $6, 'Three', true, $5), ($7, $6, 'Four', false, null)`,
    [S1, A, S2, S3, AUD, B, S4],
  )
  await pg.query(`update songs set archived_at = now() where id = $1`, [S4])
})
afterEach(() => vi.restoreAllMocks())
describe('who may use /api/platform/*', () => {
  it('answers 404 not found to everyone who is not a platform admin, including church owners and admins, on every route and method', async () => {
    for (const person of [null, who('member-a', A), who('admin-a', A), who('owner-a', A), who('owner-b', B), who('nobody', 'none')]) {
      for (const path of ROUTES) {
        for (const method of ['GET', 'POST', 'DELETE']) {
          const res = await call(path, person, { method })
          expect([path, method, person, res.status]).toEqual([path, method, person, 404])
          expect(await res.json()).toEqual({ error: 'not found' })
        }
      }
    }
  })
  it('gives a platform admin the data, with or without a church, and nothing of any church', async () => {
    for (const person of [who('root'), who('root', A)]) {
      expect((await call('/api/platform/errors', person)).status).toBe(200)
      expect((await call('/api/platform/errors/latest', person)).status).toBe(200)
      expect((await call('/api/platform/storage', person)).status).toBe(200)
    }
    // only GET; and a church's songs stay closed to someone who is not in the church
    expect((await call('/api/platform/errors', who('root'), { method: 'POST' })).status).toBe(405)
    expect((await call('/api/songs/index.json', who('root', B))).status).toBe(403)
  })
  it('reads the right from the database on each request, not from the session', async () => {
    expect((await call('/api/platform/errors', who('owner-a', A))).status).toBe(404)
    await pg.query(`update users set platform_admin = true where id = 'owner-a'`)
    expect((await call('/api/platform/errors', who('owner-a', A))).status).toBe(200)
    await pg.query(`update users set platform_admin = false where id = 'owner-a'`)
    expect((await call('/api/platform/errors', who('owner-a', A))).status).toBe(404)
  })
})
const failing = (error: Error) => ({ get: () => Promise.reject(error), head: () => Promise.reject(error) })
const r2Error = () => Object.assign(new Error('R2 GET failed: (10001) internal error'), { name: 'Error' })
const manifestRoute = (song: string) => `/api/songs/${song}/stems/manifest.json`
const groups = async () => ((await (await call('/api/platform/errors', who('root'))).json()) as { groups: { kind: string; route: string; churchId: string | null; churchName: string | null; count: number; first: string; last: string; status: number | null; detail: string }[] }).groups
describe('recording unexpected errors', () => {
  it('keeps one short row per error, grouped by kind, route and church, with count and first and last time', async () => {
    files = failing(r2Error())
    for (let i = 0; i < 3; i++) expect((await call(manifestRoute(S1), who('member-a', A))).status).toBe(500)
    expect((await call(manifestRoute(S3), who('owner-b', B))).status).toBe(500)
    await settle()
    const list = await groups()
    expect(list).toHaveLength(2)
    const mine = list.find((g) => g.churchId === A)!
    expect(mine).toMatchObject({ kind: 'storage', route: 'GET /api/songs/:id/stems/manifest.json', churchName: 'A', count: 3, status: 500, detail: 'Error' })
    expect(new Date(mine.first).getTime()).toBeLessThanOrEqual(new Date(mine.last).getTime())
    expect(list.find((g) => g.churchId === B)).toMatchObject({ kind: 'storage', count: 1 })
    // one structured console line each, with the same few fields and nothing else
    const lines = logged.filter((l) => l.startsWith('{"event":"error"'))
    expect(lines).toHaveLength(4)
    expect(JSON.parse(lines[0])).toEqual({ event: 'error', kind: 'storage', route: 'GET /api/songs/:id/stems/manifest.json', status: 500, organizationId: A, detail: 'Error' })
  })
  it('keeps no message, person, id or secret in the row', async () => {
    files = failing(Object.assign(new Error('R2 failed for member-a@example.com token=abc123'), { code: 'E_X' }))
    await call(manifestRoute(S1), who('member-a', A), { headers: { Authorization: 'Bearer sekrit' } })
    await settle()
    const rows = (await pg.query(`select * from error_events`)).rows as Record<string, unknown>[]
    expect(rows).toHaveLength(1)
    const text = JSON.stringify(rows[0]) + logged.join('\n')
    for (const secret of ['member-a', 'example.com', 'abc123', 'sekrit', S1]) expect(text).not.toContain(secret)
    expect(Object.keys(rows[0]).sort()).toEqual(['created_at', 'detail', 'id', 'kind', 'organization_id', 'route', 'status'])
    expect(rows[0].id).toMatch(/^err_[0-9a-z]{24}$/)
  })
  it('logs a database that cannot be reached to the console only, with no write that would fail the same way', async () => {
    files = failing(Object.assign(new Error('Connection terminated unexpectedly'), { name: 'NeonDbError', code: '08006' }))
    expect((await call(manifestRoute(S1), who('member-a', A))).status).toBe(500)
    await settle()
    expect(JSON.parse(logged.find((l) => l.startsWith('{"event":"error"'))!)).toMatchObject({ kind: 'database', detail: 'NeonDbError 08006' })
    expect((await pg.query(`select count(*)::int as n from error_events`)).rows[0]).toEqual({ n: 0 })
  })
  it('does not record what the caller caused (a 4xx) and records other failures as "other"', async () => {
    expect((await call('/api/songs/new', who('owner-a', A), { method: 'POST', body: '{bad json' })).status).toBe(400)
    files = failing(new TypeError('x is not a function'))
    await call(manifestRoute(S1), who('member-a', A))
    await settle()
    expect(await groups()).toMatchObject([{ kind: 'other', detail: 'TypeError' }])
  })
  it('does not fail the request when the row cannot be written, and does not record that failure in turn', async () => {
    files = failing(r2Error())
    dbOverride = new Proxy(db, { get: (t, p, r) => (p === 'insert' ? () => { throw new Error('insert is down') } : Reflect.get(t, p, r)) }) as Db
    const res = await call(manifestRoute(S1), who('member-a', A))
    expect(res.status).toBe(500)
    expect(await res.json()).toEqual({ error: 'Something went wrong' })
    await settle()
    expect(logged.some((l) => l.includes('error-record-failed'))).toBe(true)
    expect((await pg.query(`select count(*)::int as n from error_events`)).rows[0]).toEqual({ n: 0 })
  })
  it('does not wait for the row: the answer is out before the write finishes', async () => {
    files = failing(r2Error())
    let release!: () => void
    const gate = new Promise<void>((r) => (release = r))
    dbOverride = new Proxy(db, {
      get: (t, p, r) => {
        if (p !== 'insert') return Reflect.get(t, p, r)
        return (...args: unknown[]) => {
          const query = (Reflect.get(t, p, r) as (...a: unknown[]) => { values: (v: unknown) => PromiseLike<unknown> }).apply(t, args)
          return { values: (v: unknown) => gate.then(() => query.values(v)) }
        }
      },
    }) as Db
    const res = await call(manifestRoute(S1), who('member-a', A))
    expect(res.status).toBe(500)
    expect((await pg.query(`select count(*)::int as n from error_events`)).rows[0]).toEqual({ n: 0 })
    release()
    await settle()
    expect((await pg.query(`select count(*)::int as n from error_events`)).rows[0]).toEqual({ n: 1 })
  })
  it('writes at most 20 rows a minute from one isolate, but logs every error', async () => {
    files = failing(r2Error())
    for (let i = 0; i < 25; i++) await call(manifestRoute(S1), who('member-a', A))
    await settle()
    expect((await pg.query(`select count(*)::int as n from error_events`)).rows[0]).toEqual({ n: 20 })
    expect(logged.filter((l) => l.startsWith('{"event":"error"'))).toHaveLength(25)
  })
  it('shows only the last 30 days and deletes older rows, when listed and when a new one is recorded', async () => {
    const old = (id: string, days: number) =>
      pg.query(`insert into error_events (id, created_at, kind, route) values ($1, now() - ($2 || ' days')::interval, 'other', 'GET /x')`, [id, String(days)])
    await old('err_000000000000000000000001', 31)
    await old('err_000000000000000000000002', 29)
    const list = await groups()
    expect(list).toHaveLength(1)
    expect(list[0].count).toBe(1)
    expect((await pg.query(`select id from error_events`)).rows).toEqual([{ id: 'err_000000000000000000000002' }])
    await old('err_000000000000000000000003', 45)
    files = failing(r2Error())
    await call(manifestRoute(S1), who('member-a', A))
    await settle()
    expect((await pg.query(`select id from error_events where id like 'err_00000000000000000000000%' order by id`)).rows).toEqual([{ id: 'err_000000000000000000000002' }])
  })
  it('says when the newest error happened, for the dot on the sidebar link', async () => {
    const latest = async () => ((await (await call('/api/platform/errors/latest', who('root'))).json()) as { now: string; latest: string | null })
    expect((await latest()).latest).toBeNull()
    files = failing(r2Error())
    await call(manifestRoute(S1), who('member-a', A))
    await settle()
    const after = await latest()
    expect(new Date(after.latest!).getTime()).toBeLessThanOrEqual(new Date(after.now).getTime())
  })
})
const put = (r2: FakeR2, key: string, size: number) => r2.put(key, new Uint8Array(size))
const manifest = (tiers: { id: string; bytes: number }[], files: string[]) => JSON.stringify({ title: 'x', tiers, stems: files.map((file) => ({ file: encodeURIComponent(file) })) })
describe('storage', () => {
  const inv = async () => {
    const churches = (await pg.query(`select id, name from organizations order by name`)).rows as { id: string; name: string }[]
    const songs = (await pg.query(`select id, organization_id as "churchId", audio_id as "audioId", has_stems as "hasStems", archived_at is not null as archived from songs order by id`)).rows as Parameters<typeof storageReport>[0]['songs']
    return { churches, songs }
  }
  async function seedFiles() {
    const r2 = new FakeR2()
    files = r2
    // shared audio: standard and saver uploaded; the manifest also lists an original that was not uploaded
    await r2.put(`library/${AUD}/stems/manifest.json`, manifest([{ id: 'standard', bytes: 1000 }, { id: 'saver', bytes: 600 }, { id: 'original', bytes: 99_000 }], ['a b.mp3', 'c.mp3']))
    await put(r2, `library/${AUD}/stems/standard/a b.mp3`, 10)
    await put(r2, `library/${AUD}/stems/saver/a b.mp3`, 10)
    // the church's own song with its own folder
    await r2.put(`churches/${A}/songs/${S2}/stems/manifest.json`, manifest([{ id: 'original', bytes: 300 }], ['x.wav']))
    await put(r2, `churches/${A}/songs/${S2}/stems/x.wav`, 5)
    await put(r2, `churches/${A}/songs/${S1}/analysis.json`, 40)
    await put(r2, `churches/${B}/songs/${S3}/analysis.json`, 50)
    await put(r2, `churches/${B}/songs/${S3}/chart.pro`, 7)
    return r2
  }
  const manifestSize = (r2: FakeR2, key: string) => r2.objects.get(key)!.bytes.length
  it('counts what is uploaded, shared stems once overall, and says who shares them', async () => {
    const r2 = await seedFiles()
    const { churches, songs } = await inv()
    const report = await storageReport({ bucket: r2 as never, churches, songs, now: 1_000 })
    expect(report.pending).toBe(0)
    const shared = 1000 + 600 + manifestSize(r2, `library/${AUD}/stems/manifest.json`)
    const own = 300 + manifestSize(r2, `churches/${A}/songs/${S2}/stems/manifest.json`)
    const a = report.churches.find((c) => c.id === A)!
    const b = report.churches.find((c) => c.id === B)!
    expect(a).toMatchObject({ songs: { active: 2, archived: 0 }, ownBytes: own + 40, libraryBytes: shared })
    expect(b).toMatchObject({ songs: { active: 1, archived: 1 }, ownBytes: 57, libraryBytes: shared })
    expect(a.sharedWith).toEqual([{ id: B, name: 'B', audio: 1, bytes: shared }])
    expect(b.sharedWith).toEqual([{ id: A, name: 'A', audio: 1, bytes: shared }])
    // the original that was not uploaded is not counted, and the shared stems are in the total once
    expect(report.totalBytes).toBe(shared + own + 40 + 57)
    expect(report.sharedBytes).toBe(shared)
  })
  it('does a bounded amount of work per request, keeps its counts, and counts again on request', async () => {
    const r2 = await seedFiles()
    const { churches, songs } = await inv()
    const counting = () => {
      let n = 0
      const wrap = new Proxy(r2, { get: (t, p, rcv) => (p === 'get' || p === 'head' || p === 'put' ? (...a: unknown[]) => (n++, (Reflect.get(t, p, rcv) as (...x: unknown[]) => unknown).apply(t, a)) : Reflect.get(t, p, rcv)) })
      return { bucket: wrap as never, calls: () => n }
    }
    const first = counting()
    const one = await storageReport({ bucket: first.bucket, churches, songs, now: 1_000, budget: 4 })
    expect(one.pending).toBeGreaterThan(0)
    expect(first.calls()).toBeLessThan(14)
    let report = one
    for (let i = 0; i < 20 && report.pending > 0; i++) report = await storageReport({ bucket: first.bucket, churches, songs, now: 1_000, budget: 4 })
    expect(report.pending).toBe(0)
    expect(r2.objects.has(CACHE_KEY)).toBe(true)
    // counted already: nothing is looked at but the cache
    const again = counting()
    expect((await storageReport({ bucket: again.bucket, churches, songs, now: 2_000 })).pending).toBe(0)
    expect(again.calls()).toBe(1)
    // a recount makes every count stale
    const recount = counting()
    expect((await storageReport({ bucket: recount.bucket, churches, songs, now: 3_000, recountBefore: 2_500, budget: 1000 })).pending).toBe(0)
    expect(recount.calls()).toBeGreaterThan(5)
  })
  it('serves the report to the platform admin through the API, and the cache is not a song file', async () => {
    await seedFiles()
    let report = (await (await call('/api/platform/storage', who('root'))).json()) as { pending: number; totalBytes: number; churches: unknown[] }
    for (let i = 0; i < 10 && report.pending > 0; i++) report = (await (await call('/api/platform/storage', who('root'))).json()) as typeof report
    expect(report.pending).toBe(0)
    expect(report.totalBytes).toBeGreaterThan(1600)
    expect(report.churches).toHaveLength(2)
    expect((await call(`/api/songs/${S1}/platform/storage-cache.json`, who('member-a', A))).status).toBe(404)
  })
})
