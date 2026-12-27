import { beforeEach, describe, expect, it } from 'vitest'
import { forgetSaved, isOffline, readSaved, savedKey, timeoutSignal, withSaved, writeSaved } from './saved'
// a minimal Cache Storage: Request/URL string -> Response
const stores = new Map<string, Map<string, Response>>()
beforeEach(() => {
  stores.clear()
  globalThis.caches = {
    open: async (name: string) => {
      const m = stores.get(name) ?? new Map<string, Response>()
      stores.set(name, m)
      return {
        put: async (url: string, r: Response) => void m.set(url, r),
        match: async (url: string) => m.get(url)?.clone(),
        delete: async (url: string) => m.delete(url),
      }
    },
    delete: async (name: string) => stores.delete(name),
  } as unknown as CacheStorage
})
const offline = () => new TypeError('Failed to fetch')
describe('saved copies', () => {
  it('are kept, read and forgotten by key', async () => {
    expect(await readSaved('a')).toBeUndefined()
    await writeSaved('a', { n: 1 })
    const got = await readSaved<{ n: number }>('a')
    expect(got?.value).toEqual({ n: 1 })
    expect(typeof got?.savedAt).toBe('number')
    await forgetSaved('a')
    expect(await readSaved('a')).toBeUndefined()
  })
  it('keep keys apart, also ones with odd characters', async () => {
    await writeSaved('chart:x/y', 1)
    await writeSaved('chart:x', 2)
    expect((await readSaved<number>('chart:x/y'))?.value).toBe(1)
    expect((await readSaved<number>('chart:x'))?.value).toBe(2)
  })
  it('are not used when the store is missing', async () => {
    // @ts-expect-error no Cache Storage (an old browser, a blocked store)
    delete globalThis.caches
    await writeSaved('a', 1)
    expect(await readSaved('a')).toBeUndefined()
  })
})
describe('withSaved', () => {
  it('gives the fresh value and keeps it', async () => {
    const r = await withSaved('k', async () => 'fresh')
    expect(r).toEqual({ value: 'fresh', savedAt: null, fromSaved: false })
    await new Promise((res) => setTimeout(res, 0))
    expect((await readSaved<string>('k'))?.value).toBe('fresh')
  })
  it('gives the saved copy when there is no network', async () => {
    await writeSaved('k', 'old')
    const r = await withSaved('k', async () => {
      throw offline()
    })
    expect(r.value).toBe('old')
    expect(r.fromSaved).toBe(true)
    expect(typeof r.savedAt).toBe('number')
  })
  it('throws the failure when nothing is saved, and any failure that is not a network one', async () => {
    await expect(withSaved('none', async () => Promise.reject(offline()))).rejects.toBeInstanceOf(TypeError)
    await writeSaved('k', 'old')
    const denied = Object.assign(new Error('no'), { status: 403 })
    await expect(withSaved('k', async () => Promise.reject(denied))).rejects.toBe(denied)
  })
  it('knows a network failure from other errors', () => {
    expect(isOffline(new TypeError('Failed to fetch'))).toBe(true)
    expect(isOffline(new TypeError('x is not a function'))).toBe(false)
    expect(isOffline(new Error('x'))).toBe(false)
  })
  it('names keys by kind', () => {
    expect(savedKey.chart('s')).not.toBe(savedKey.analysis('s'))
    expect(savedKey.service('s')).toBe('service:s')
    expect(savedKey.services('a')).not.toBe(savedKey.services('b'))
    expect(savedKey.nextService('a', '2030-01-01')).not.toBe(savedKey.nextService('b', '2030-01-01'))
  })
})
describe('timeoutSignal', () => {
  it('aborts after the wait and says it was the timeout', async () => {
    const w = timeoutSignal(5)
    await new Promise((r) => setTimeout(r, 20))
    expect(w.signal.aborted).toBe(true)
    expect(w.timedOut()).toBe(true)
  })
  it('follows the caller and is not a timeout; done() stops the timer', async () => {
    const parent = new AbortController()
    const w = timeoutSignal(1000, parent.signal)
    parent.abort()
    expect(w.signal.aborted).toBe(true)
    expect(w.timedOut()).toBe(false)
    w.done()
    const v = timeoutSignal(5)
    v.done()
    await new Promise((r) => setTimeout(r, 20))
    expect(v.signal.aborted).toBe(false)
  })
})
