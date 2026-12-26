import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { fetchChartText } from './use-chart'
// made-up ids only
beforeEach(() => {
  const m = new Map<string, Response>()
  globalThis.caches = {
    open: async () => ({ put: async (u: string, r: Response) => void m.set(u, r), match: async (u: string) => m.get(u)?.clone(), delete: async (u: string) => m.delete(u) }),
    delete: async () => true,
  } as unknown as CacheStorage
})
afterEach(() => vi.unstubAllGlobals())
const reply = (r: Response | Error) => vi.stubGlobal('fetch', vi.fn(async () => { if (r instanceof Error) throw r; return r }))
const settle = () => new Promise((r) => setTimeout(r, 0))
describe('fetchChartText', () => {
  it('gives the chart online and the kept copy with no network', async () => {
    reply(new Response('{title: A}'))
    expect(await fetchChartText('song_a')).toBe('{title: A}')
    await settle()
    reply(new TypeError('Failed to fetch'))
    expect(await fetchChartText('song_a')).toBe('{title: A}')
  })
  it('remembers a song with no chart.pro, so it opens from its analysis with no network', async () => {
    reply(new Response('', { status: 404 }))
    expect(await fetchChartText('song_b')).toBeNull()
    await settle()
    reply(new TypeError('Failed to fetch'))
    expect(await fetchChartText('song_b')).toBeNull()
  })
  it('rejects with no network and nothing kept, and on a server error', async () => {
    reply(new TypeError('Failed to fetch'))
    await expect(fetchChartText('song_c')).rejects.toThrow()
    reply(new Response('', { status: 500 }))
    await expect(fetchChartText('song_c')).rejects.toThrow('HTTP 500')
  })
})
