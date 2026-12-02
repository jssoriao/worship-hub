import { beforeEach, describe, expect, it } from 'vitest'
import type { PGlite } from '@electric-sql/pglite'
import type { Db } from '../src/db/client.ts'
import { audioIdFor, finishSongs, legacyStems, migrateSongs, sharedStems, type Mover } from '../src/cli/lib/audio-migrate.ts'
import { handle } from '../src/mover/handler.ts'
import { isId } from '../src/shared/ids.ts'
import { FakeR2 } from './fake-r2.ts'
import { freshDb, seedChurch } from './helpers.ts'
const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const ONE = 'song_aaaaaaaaaaaaaaaaaaaaaaa1'
const TWO = 'song_aaaaaaaaaaaaaaaaaaaaaaa2'
const CHART = 'song_aaaaaaaaaaaaaaaaaaaaaaa3'
const TOKEN = 't'
const LATER = () => new Date(Date.now() + 60_000)
let pg: PGlite
let db: Db
let bucket: FakeR2
/** The real mover handler over the fake bucket; `tweak` can break a call. */
function moverOver(tweak?: { afterCopy?: () => void; failCopyAfter?: number }): Mover {
  let copies = 0
  const call = async <T>(route: string, body: unknown): Promise<T> => {
    const res = await handle(new Request(`https://mover.test${route}`, { method: 'POST', headers: { Authorization: `Bearer ${TOKEN}` }, body: JSON.stringify(body) }), { FILES: bucket as unknown as R2Bucket, MOVER_TOKEN: TOKEN })
    if (!res.ok) throw new Error(await res.text())
    return (await res.json()) as T
  }
  return {
    list: (prefix) => call('/list', { prefix }),
    copy: async (from, to, limit) => {
      if (tweak?.failCopyAfter !== undefined && copies++ >= tweak.failCopyAfter) throw new Error('connection lost')
      const out = await call<{ copied: number; skipped: number; remaining: number }>('/copy', { from, to, limit })
      tweak?.afterCopy?.()
      return out
    },
    delete: (prefix, limit) => call('/delete', { prefix, limit }),
  }
}
const put = (key: string, size: number) => bucket.objects.set(key, { bytes: new Uint8Array(size), contentType: 'audio/mpeg', uploaded: new Date() })
const audioOf = async (id: string) => ((await pg.query('select audio_id from songs where id = $1', [id])).rows[0] as { audio_id: string | null }).audio_id
const keys = (prefix: string) => [...bucket.objects.keys()].filter((k) => k.startsWith(prefix))
beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  bucket = new FakeR2()
  await seedChurch(pg, A, 'a')
  await pg.query(`insert into songs (id, organization_id, title, has_stems) values ($1, $2, 'One', true), ($3, $2, 'Two', true), ($4, $2, 'Chart', false)`, [ONE, A, TWO, CHART])
  for (let i = 0; i < 25; i++) put(`${legacyStems(A, ONE)}s${i}.mp3`, i + 1)
  put(`${legacyStems(A, ONE)}manifest.json`, 9)
  put(`churches/${A}/songs/${ONE}/analysis.json`, 5)
  put(`churches/${A}/songs/${ONE}/chart.pro`, 4)
  put(`churches/${A}/songs/${ONE}/analysis/history/x.json`, 3)
})
describe('audio:migrate', () => {
  it('derives a valid, stable audio id from the song id', () => {
    expect(isId('audio', audioIdFor(ONE))).toBe(true)
    expect(audioIdFor(ONE)).toBe(audioIdFor(ONE))
    expect(audioIdFor(ONE)).not.toBe(audioIdFor(TWO))
  })
  it('a dry run changes nothing', async () => {
    const res = await migrateSongs(db, moverOver(), { dryRun: true })
    expect(res.map((r) => [r.songId, r.status, r.files])).toEqual([[ONE, 'planned', 26], [TWO, 'skipped', 0]])
    expect(await audioOf(ONE)).toBeNull()
    expect(keys('library/')).toEqual([])
  })
  it('copies, checks and sets audio_id; legacy stems stay; small files are untouched; songs without files are skipped', async () => {
    const res = await migrateSongs(db, moverOver())
    expect(res.map((r) => [r.songId, r.status])).toEqual([[ONE, 'migrated'], [TWO, 'skipped']])
    const audio = (await audioOf(ONE))!
    expect(audio).toBe(audioIdFor(ONE))
    expect(keys(sharedStems(audio))).toHaveLength(26)
    expect(keys(legacyStems(A, ONE))).toHaveLength(26)
    expect(await audioOf(TWO)).toBeNull()
    expect(await audioOf(CHART)).toBeNull()
    expect(keys(`churches/${A}/songs/${ONE}/`).filter((k) => !k.includes('/stems/'))).toHaveLength(3)
    expect(keys('library/').every((k) => k.startsWith(sharedStems(audio)))).toBe(true)
  })
  it('a stopped run resumes into the same folder', async () => {
    const res = await migrateSongs(db, moverOver({ failCopyAfter: 1 }))
    expect(res[0]).toMatchObject({ songId: ONE, status: 'failed', note: 'connection lost' })
    expect(await audioOf(ONE)).toBeNull()
    expect(keys('library/')).toHaveLength(20)
    const again = await migrateSongs(db, moverOver())
    expect(again[0].status).toBe('migrated')
    expect(keys('library/')).toHaveLength(26)
    expect(await audioOf(ONE)).toBe(audioIdFor(ONE))
    expect((await migrateSongs(db, moverOver())).map((r) => r.songId)).toEqual([TWO])
  })
  it('a size mismatch leaves audio_id null', async () => {
    const res = await migrateSongs(db, moverOver({ afterCopy: () => bucket.objects.set(`${sharedStems(audioIdFor(ONE))}s3.mp3`, { bytes: new Uint8Array(1), uploaded: new Date() }) }))
    expect(res[0].status).toBe('failed')
    expect(res[0].note).toContain('s3.mp3')
    expect(await audioOf(ONE)).toBeNull()
  })
  it('--finish deletes legacy stems only after checking, and only stems', async () => {
    await migrateSongs(db, moverOver())
    const audio = audioIdFor(ONE)
    // damaged shared copy: nothing is deleted
    bucket.objects.delete(`${sharedStems(audio)}s5.mp3`)
    const kept = await finishSongs(db, moverOver(), { now: LATER() })
    expect(kept[0]).toMatchObject({ status: 'failed' })
    expect(keys(legacyStems(A, ONE))).toHaveLength(26)
    await migrateSongs(db, moverOver()) // nothing to move (audio_id is set), repair the copy by hand
    put(`${sharedStems(audio)}s5.mp3`, 6)
    const dry = await finishSongs(db, moverOver(), { dryRun: true, now: LATER() })
    expect(dry[0].status).toBe('planned')
    expect(keys(legacyStems(A, ONE))).toHaveLength(26)
    const done = await finishSongs(db, moverOver(), { now: LATER() })
    expect(done[0]).toMatchObject({ status: 'migrated', files: 26 })
    expect(keys(legacyStems(A, ONE))).toEqual([])
    expect(keys(sharedStems(audio))).toHaveLength(26)
    expect(keys(`churches/${A}/songs/${ONE}/`).sort()).toEqual([`churches/${A}/songs/${ONE}/analysis.json`, `churches/${A}/songs/${ONE}/analysis/history/x.json`, `churches/${A}/songs/${ONE}/chart.pro`])
    expect(await finishSongs(db, moverOver(), { now: LATER() })).toEqual([])
  })
  it('--finish refuses until 30 s after audio_id was set', async () => {
    const t0 = new Date('2030-01-01T00:00:00Z')
    await migrateSongs(db, moverOver(), { now: t0 })
    const at = (s: number) => new Date(t0.getTime() + s * 1000)
    const early = await finishSongs(db, moverOver(), { now: at(10) })
    expect(early[0]).toMatchObject({ songId: ONE, status: 'skipped' })
    expect(early[0].note).toContain('wait 20 s')
    expect((await finishSongs(db, moverOver(), { dryRun: true, now: at(29) }))[0].status).toBe('skipped')
    expect(keys(legacyStems(A, ONE))).toHaveLength(26)
    expect((await finishSongs(db, moverOver(), { now: at(30) }))[0].status).toBe('migrated')
    expect(keys(legacyStems(A, ONE))).toEqual([])
  })
  it('filters by church and title', async () => {
    expect(await migrateSongs(db, moverOver(), { title: 'Nope' })).toEqual([])
    expect(await migrateSongs(db, moverOver(), { orgId: 'org_zzzzzzzzzzzzzzzzzzzzzzzz' })).toEqual([])
    expect((await migrateSongs(db, moverOver(), { orgId: A, title: 'One' })).map((r) => r.status)).toEqual(['migrated'])
  })
})
