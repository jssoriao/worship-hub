import { beforeEach, describe, expect, it } from 'vitest'
import { handle } from '../src/mover/handler.ts'
import { FakeR2 } from './fake-r2.ts'
const ORG = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const SONG = 'song_aaaaaaaaaaaaaaaaaaaaaaa1'
const AUD = 'aud_aaaaaaaaaaaaaaaaaaaaaaaa'
const LEGACY = `churches/${ORG}/songs/${SONG}/stems/`
const SHARED = `library/${AUD}/stems/`
const TOKEN = 'secret-token'
let bucket: FakeR2
const env = () => ({ FILES: bucket as unknown as R2Bucket, MOVER_TOKEN: TOKEN })
const call = (route: string, body: unknown, token: string | null = TOKEN) =>
  handle(new Request(`https://mover.test${route}`, { method: 'POST', headers: token ? { Authorization: `Bearer ${token}` } : {}, body: JSON.stringify(body) }), env())
beforeEach(() => {
  bucket = new FakeR2()
  for (let i = 0; i < 45; i++) bucket.objects.set(`${LEGACY}s${String(i).padStart(2, '0')}.mp3`, { bytes: new Uint8Array(i + 1), contentType: 'audio/mpeg', customMetadata: { v: String(i) }, uploaded: new Date() })
  bucket.objects.set(`${LEGACY}standard/a.mp3`, { bytes: new Uint8Array(3), uploaded: new Date() })
  bucket.objects.set(`churches/${ORG}/songs/${SONG}/analysis.json`, { bytes: new Uint8Array(2), uploaded: new Date() })
})
describe('mover', () => {
  it('needs the token', async () => {
    expect((await call('/list', { prefix: LEGACY }, null)).status).toBe(401)
    expect((await call('/list', { prefix: LEGACY }, 'wrong')).status).toBe(401)
    expect((await handle(new Request('https://mover.test/list', { method: 'GET' }), env())).status).toBe(405)
  })
  it('lists only stems folders', async () => {
    const res = await call('/list', { prefix: LEGACY })
    expect(res.status).toBe(200)
    expect(await res.json()).toHaveLength(46)
    for (const prefix of [`churches/${ORG}/songs/${SONG}/`, 'library/', `churches/${ORG}/songs/${SONG}/stems`, `churches/${ORG}/`, 5]) expect((await call('/list', { prefix })).status).toBe(400)
  })
  it('copies in batches until nothing remains, keeping metadata', async () => {
    const seen: number[] = []
    for (let i = 0; i < 10; i++) {
      const body = (await (await call('/copy', { from: LEGACY, to: SHARED, limit: 500 })).json()) as { copied: number; remaining: number }
      seen.push(body.copied)
      if (body.remaining === 0) break
    }
    expect(seen).toEqual([20, 20, 6])
    expect([...bucket.objects.keys()].filter((k) => k.startsWith(SHARED))).toHaveLength(46)
    const copy = bucket.objects.get(`${SHARED}s07.mp3`)!
    expect(copy.bytes.length).toBe(8)
    expect(copy.contentType).toBe('audio/mpeg')
    expect(copy.customMetadata).toEqual({ v: '7' })
    expect(bucket.objects.has(`${LEGACY}s07.mp3`)).toBe(true)
    expect([...bucket.objects.keys()].some((k) => k.startsWith(SHARED) && k.endsWith('analysis.json'))).toBe(false)
  })
  it('a second run copies nothing, and a changed size is copied again', async () => {
    for (let i = 0; i < 3; i++) await call('/copy', { from: LEGACY, to: SHARED })
    expect(await (await call('/copy', { from: LEGACY, to: SHARED })).json()).toEqual({ copied: 0, skipped: 46, remaining: 0 })
    bucket.objects.get(`${SHARED}s02.mp3`)!.bytes = new Uint8Array(1)
    expect(await (await call('/copy', { from: LEGACY, to: SHARED })).json()).toEqual({ copied: 1, skipped: 45, remaining: 0 })
    expect(bucket.objects.get(`${SHARED}s02.mp3`)!.bytes.length).toBe(3)
  })
  it('refuses wrong folders for copy', async () => {
    expect((await call('/copy', { from: SHARED, to: LEGACY })).status).toBe(400)
    expect((await call('/copy', { from: LEGACY, to: LEGACY })).status).toBe(400)
    expect((await call('/copy', { from: `churches/${ORG}/songs/${SONG}/`, to: SHARED })).status).toBe(400)
  })
  it('deletes only legacy stems, in batches', async () => {
    expect((await call('/delete', { prefix: SHARED })).status).toBe(400)
    expect((await call('/delete', { prefix: `churches/${ORG}/songs/${SONG}/` })).status).toBe(400)
    expect(await (await call('/delete', { prefix: LEGACY })).json()).toEqual({ deleted: 20, remaining: 26 })
    expect(await (await call('/delete', { prefix: LEGACY, limit: 100 })).json()).toEqual({ deleted: 20, remaining: 6 })
    expect(await (await call('/delete', { prefix: LEGACY })).json()).toEqual({ deleted: 6, remaining: 0 })
    expect([...bucket.objects.keys()]).toEqual([`churches/${ORG}/songs/${SONG}/analysis.json`])
  })
})
