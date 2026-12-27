import { beforeEach, describe, expect, it } from 'vitest'
import { readyStatus, songsOf } from './keep-ready'
import { savedKey, writeSaved } from './saved'
import type { ServiceFull } from './services-api'
// made-up songs only
const item = (o: Record<string, unknown>) => ({ id: 'item_x', kind: 'song', songId: 'song_x', title: 'Song', key: '', songKey: null, archived: false, ...o })
const service = (items: unknown[]) => ({ items }) as unknown as Pick<ServiceFull, 'items'>
beforeEach(() => {
  const m = new Map<string, Response>()
  globalThis.caches = {
    open: async () => ({ put: async (u: string, r: Response) => void m.set(u, r), match: async (u: string) => m.get(u)?.clone(), delete: async (u: string) => m.delete(u) }),
    delete: async () => true,
  } as unknown as CacheStorage
})
describe('songsOf', () => {
  it('lists only the song lines that can show a chart, in order', () => {
    const s = service([
      item({ id: 'a', songId: 'song_a', title: 'A', key: 'G', songKey: 'E' }),
      item({ id: 'h', kind: 'header', songId: null }),
      item({ id: 'p', kind: 'plain', songId: null }),
      item({ id: 'z', songId: 'song_z', archived: true }),
      item({ id: 'n', songId: null }),
      item({ id: 'b', songId: 'song_b', title: null }),
    ])
    expect(songsOf(s)).toEqual([
      { songId: 'song_a', title: 'A', key: 'G', songKey: 'E', itemId: 'a' },
      { songId: 'song_b', title: '', key: '', songKey: null, itemId: 'b' },
    ])
  })
})
describe('readyStatus', () => {
  it('counts songs with a saved chart (empty = built from analysis), not analysis alone, and names the others', async () => {
    const s = service([item({ id: '1', songId: 'song_1', title: 'One' }), item({ id: '2', songId: 'song_2', title: 'Two' }), item({ id: '3', songId: 'song_3', title: 'Three' })])
    await writeSaved(savedKey.chart('song_1'), 'text')
    await writeSaved(savedKey.chart('song_2'), '')
    await writeSaved(savedKey.analysis('song_3'), null)
    expect(await readyStatus(s)).toEqual({ saved: 2, total: 3, missing: ['Three'] })
  })
  it('is zero of zero for a service with no songs', async () => {
    expect(await readyStatus(service([]))).toEqual({ saved: 0, total: 0, missing: [] })
  })
})
describe('readyLabel', () => {
  it('says ready, how many are saved, or nothing', async () => {
    const { readyLabel } = await import('./keep-ready')
    expect(readyLabel({ saved: 3, total: 3, missing: [] })).toBe('Ready offline ✓')
    expect(readyLabel({ saved: 1, total: 3, missing: ['A', 'B'] })).toBe('1 of 3 saved offline')
    expect(readyLabel({ saved: 0, total: 0, missing: [] })).toBe('')
    expect(readyLabel(null)).toBe('')
  })
})
