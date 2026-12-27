import { beforeEach, describe, expect, it } from 'vitest'
import type { Db } from '../src/db/client.ts'
import { Memo } from '../src/api/data.ts'
import { testApp } from './app.ts'
import { FakeR2 } from './fake-r2.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'
const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const B = 'org_bbbbbbbbbbbbbbbbbbbbbbbb'
const SONG_A = 'song_aaaaaaaaaaaaaaaaaaaaaaaa'
const SONG_B = 'song_bbbbbbbbbbbbbbbbbbbbbbbb'
const AUD = 'aud_cccccccccccccccccccccccc'
let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let r2: FakeR2
const { call } = testApp(() => ({ db, memo: new Memo(), files: r2 }))
const asA = `user=ann-a; church=${A}`
const asB = `user=bob-b; church=${B}`
beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  r2 = new FakeR2()
  await seedChurch(pg, A, 'a')
  await seedChurch(pg, B, 'b')
  await seedUser(pg, 'ann-a')
  await seedMember(pg, A, 'ann-a', 'owner')
  await seedUser(pg, 'bob-b')
  await seedMember(pg, B, 'bob-b', 'owner')
  await seedUser(pg, 'out')
  await pg.query(`insert into songs (id, organization_id, title, has_stems, audio_id) values ($1, $2, 'Song A', true, $5), ($3, $4, 'Song B', true, $5)`, [SONG_A, A, SONG_B, B, AUD])
  await r2.put(`library/${AUD}/stems/manifest.json`, '{"stems":[]}', { httpMetadata: { contentType: 'application/json' } })
  await r2.put(`library/${AUD}/stems/a.mp3`, new Uint8Array([0, 1, 2, 3, 4, 5, 6, 7, 8, 9]))
  await r2.put(`churches/${A}/songs/${SONG_A}/analysis.json`, '{"who":"a"}')
  await r2.put(`churches/${B}/songs/${SONG_B}/analysis.json`, '{"who":"b"}')
  await r2.put(`churches/${A}/songs/${SONG_A}/chart.pro`, 'chart a')
  await r2.put(`churches/${B}/songs/${SONG_B}/chart.pro`, 'chart b')
})
describe('shared stems', () => {
  it('serves the shared stems to each church through its own song row', async () => {
    for (const [who, song] of [[asA, SONG_A], [asB, SONG_B]] as const) {
      const res = await call(`/api/songs/${song}/stems/a.mp3`, who)
      expect(res.status).toBe(200)
      expect(new Uint8Array(await res.arrayBuffer())).toEqual(new Uint8Array([0, 1, 2, 3, 4, 5, 6, 7, 8, 9]))
      expect((await call(`/api/songs/${song}/stems/manifest.json`, who)).status).toBe(200)
      const ranged = await call(`/api/songs/${song}/stems/a.mp3`, who, { headers: { Range: 'bytes=2-4' } })
      expect(ranged.status).toBe(206)
      expect(new Uint8Array(await ranged.arrayBuffer())).toEqual(new Uint8Array([2, 3, 4]))
      expect((await call(`/api/songs/${song}/stems/a.mp3`, who, { method: 'HEAD' })).status).toBe(200)
    }
  })
  it("does not serve another church's song id, a non-member or a signed-out request", async () => {
    expect((await call(`/api/songs/${SONG_B}/stems/a.mp3`, asA)).status).toBe(404)
    expect((await call(`/api/songs/${SONG_A}/stems/a.mp3`, asB)).status).toBe(404)
    expect((await call(`/api/songs/${SONG_A}/stems/a.mp3`, `user=out; church=${A}`)).status).toBe(403)
    expect((await call(`/api/songs/${SONG_A}/stems/a.mp3`, null)).status).toBe(401)
  })
  it('does not serve the audio through an archived song row', async () => {
    expect((await call(`/api/songs/${SONG_A}/archive`, asA, { method: 'POST' })).status).toBe(200)
    expect((await call(`/api/songs/${SONG_A}/stems/a.mp3`, asA)).status).toBe(404)
    expect((await call(`/api/songs/${SONG_B}/stems/a.mp3`, asB)).status).toBe(200)
  })
  it('keeps serving the legacy folder for a song without an audio id', async () => {
    await pg.query(`update songs set audio_id = null where id = $1`, [SONG_A])
    await r2.put(`churches/${A}/songs/${SONG_A}/stems/a.mp3`, new Uint8Array([9, 9]))
    const res = await call(`/api/songs/${SONG_A}/stems/a.mp3`, asA)
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(new Uint8Array([9, 9]))
  })
  it('is not found when the audio is missing in the bucket or the stored id is malformed', async () => {
    r2.objects.delete(`library/${AUD}/stems/a.mp3`)
    expect((await call(`/api/songs/${SONG_A}/stems/a.mp3`, asA)).status).toBe(404)
    await pg.query(`update songs set audio_id = '../x' where id = $1`, [SONG_A])
    expect((await call(`/api/songs/${SONG_A}/stems/manifest.json`, asA)).status).toBe(404)
  })
  it('keeps analysis and chart per church', async () => {
    const put = await call(`/api/songs/${SONG_A}/analysis.json`, asA, { method: 'PUT', body: JSON.stringify({ v: 1, beats: [], chords: [], sections: [], lines: [] }) })
    expect(put.status).toBe(200)
    expect((await call(`/api/songs/${SONG_A}/chart.pro`, asA, { method: 'PUT', body: 'new chart', headers: { 'Content-Type': 'text/plain' } })).status).toBe(204)
    expect(await (await call(`/api/songs/${SONG_B}/analysis.json`, asB)).text()).toBe('{"who":"b"}')
    expect(await (await call(`/api/songs/${SONG_B}/chart.pro`, asB)).text()).toBe('chart b')
    expect(await (await call(`/api/songs/${SONG_A}/chart.pro`, asA)).text()).toBe('new chart')
  })
  it('shows stems for both churches and its own analysis and chart in admin.json', async () => {
    r2.objects.delete(`churches/${B}/songs/${SONG_B}/chart.pro`)
    const a = (await (await call('/api/songs/admin.json', asA)).json()) as { id: string; has: object }[]
    const b = (await (await call('/api/songs/admin.json', asB)).json()) as { id: string; has: object }[]
    expect(a.find((s) => s.id === SONG_A)?.has).toEqual({ stems: true, analysis: true, chart: true })
    expect(b.find((s) => s.id === SONG_B)?.has).toEqual({ stems: true, analysis: true, chart: false })
  })
})
