import { beforeEach, describe, expect, it } from 'vitest'
import type { Db } from '../src/db/client.ts'
import type { ObjectStore, R2Entry } from '../src/cli/lib/r2.ts'
import { applyShare, describeShare, planShare } from '../src/cli/lib/song-share.ts'
import { freshDb, seedChurch } from './helpers.ts'
class MemoryStore implements ObjectStore {
  objects = new Map<string, string>()
  writes = 0
  async list(): Promise<R2Entry[]> {
    throw new Error('share must not list')
  }
  async read(key: string) {
    const v = this.objects.get(key)
    return v === undefined ? null : new TextEncoder().encode(v)
  }
  async copy(from: R2Entry, to: string) {
    this.writes++
    this.objects.set(to, this.objects.get(from.key)!)
  }
  async delete(key: string) {
    this.objects.delete(key)
  }
}
const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const B = 'org_bbbbbbbbbbbbbbbbbbbbbbbb'
const from = { id: A, slug: 'a', name: 'Church A' }
const to = { id: B, slug: 'b', name: 'Church B' }
const AUD = 'aud_cccccccccccccccccccccccc'
const S = (n: number) => `song_aaaaaaaaaaaaaaaaaaaaaaa${n}`
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let db: Db
let store: MemoryStore
const titles = async (org: string) => (await pg.query<{ title: string }>('select title from songs where organization_id = $1 order by title', [org])).rows.map((r) => r.title)
beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  await seedChurch(pg, A, 'a')
  await seedChurch(pg, B, 'b')
  await pg.query(
    `insert into songs (id, organization_id, title, artist, music_key, bpm, meter, has_stems, audio_id, archived_at) values
     ($1, $5, 'One', 'Made Up', 'G', 80, 4, true, $6, null),
     ($2, $5, 'Two', null, null, null, null, true, $6, null),
     ($3, $5, 'Legacy', null, null, null, null, true, null, null),
     ($4, $5, 'Gone', null, null, null, null, true, $6, now())`,
    [S(1), S(2), S(3), S(4), A, AUD],
  )
  store = new MemoryStore()
  store.objects.set(`churches/${A}/songs/${S(1)}/analysis.json`, '{"a":1}')
  store.objects.set(`churches/${A}/songs/${S(1)}/chart.pro`, 'chart')
  store.objects.set(`churches/${A}/songs/${S(1)}/analysis/history/2026.json`, 'old')
})
describe('songs:share', () => {
  it('shows a plan and writes nothing in a dry run', async () => {
    const plan = await planShare(db, store, from, to, ['One'])
    expect(plan.items[0]).toMatchObject({ action: 'copy', files: [{ name: 'analysis.json', bytes: 7 }, { name: 'chart.pro', bytes: 5 }] })
    expect(describeShare(plan).join('\n')).toContain('"One": will share')
    expect(await titles(B)).toEqual([])
    expect(store.writes).toBe(0)
  })
  it('creates a row with the same audio id and copies analysis and chart, not the history', async () => {
    const plan = await planShare(db, store, from, to, ['One'])
    expect(await applyShare(db, store, plan)).toEqual(['One'])
    const row = (await pg.query<{ id: string; audio_id: string; artist: string; music_key: string; bpm: string; has_stems: boolean }>('select * from songs where organization_id = $1', [B])).rows[0]
    expect(row).toMatchObject({ audio_id: AUD, artist: 'Made Up', music_key: 'G', bpm: '80.0', has_stems: true })
    const keys = [...store.objects.keys()].filter((k) => k.startsWith(`churches/${B}/`)).sort()
    expect(keys).toEqual([`churches/${B}/songs/${row.id}/analysis.json`, `churches/${B}/songs/${row.id}/chart.pro`])
    expect(store.objects.get(keys[0])).toBe('{"a":1}')
  })
  it('skips a title the target has, and refuses archived, unmigrated and unknown songs', async () => {
    await pg.query(`insert into songs (id, organization_id, title) values ('x1', $1, 'One')`, [B])
    const plan = await planShare(db, store, from, to, ['One', 'Gone', 'Legacy', 'Nope'])
    expect(plan.items.map((i) => i.action)).toEqual(['skip', 'refuse', 'refuse', 'refuse'])
    expect(await applyShare(db, store, plan)).toEqual([])
    expect(await titles(B)).toEqual(['One'])
  })
  it('--all shares every song that can be shared', async () => {
    const plan = await planShare(db, store, from, to, 'all')
    expect(plan.items.map((i) => [i.title, i.action])).toEqual([['Gone', 'refuse'], ['Legacy', 'refuse'], ['One', 'copy'], ['Two', 'copy']])
    expect(await applyShare(db, store, plan)).toEqual(['One', 'Two'])
  })
  it('--as renames the copy and works with one title only', async () => {
    const plan = await planShare(db, store, from, to, ['One'], 'One (our key)')
    await applyShare(db, store, plan)
    expect(await titles(B)).toEqual(['One (our key)'])
    await expect(planShare(db, store, from, to, ['One', 'Two'], 'X')).rejects.toThrow('--as')
    await expect(planShare(db, store, from, to, 'all', 'X')).rejects.toThrow('--as')
  })
  it('removes the new row when copying fails, so a second run can work', async () => {
    const plan = await planShare(db, store, from, to, ['One'])
    store.copy = async () => {
      throw new Error('copy failed')
    }
    await expect(applyShare(db, store, plan)).rejects.toThrow('copy failed')
    expect(await titles(B)).toEqual([])
  })
  it('refuses the same church', async () => {
    await expect(planShare(db, store, from, from, ['One'])).rejects.toThrow('same church')
  })
})
