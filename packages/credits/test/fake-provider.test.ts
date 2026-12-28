import { describe, expect, it } from 'vitest'
import { FakeProvider } from '../src/providers/fake.ts'
import type { SubmitArgs } from '../src/provider.ts'

const make = () => new FakeProvider({ id: 'f', rates: { alpha: { millsPerSecond: 1, minimumMills: 30 } }, balanceMills: 1000 })
const job = (over: Partial<SubmitArgs> = {}): SubmitArgs => ({ jobId: 'j', piece: 'alpha', input: { key: 'in/x.wav' }, outputPrefix: 'out/j/', seconds: 60, maxMills: 100, ...over })

describe('FakeProvider', () => {
  it('says what it can make', async () => {
    expect(await make().capabilities()).toEqual({ pieces: ['alpha'], billing: { kind: 'metered' } })
  })
  it('prices with a minimum and per started second', async () => {
    const p = make()
    expect(await p.worstCaseMills('alpha', 5)).toBe(30)
    expect(await p.worstCaseMills('alpha', 240)).toBe(240)
    await expect(p.worstCaseMills('other', 5)).rejects.toThrow()
  })
  it('gives the whole cost curve in one call', async () => {
    const curve = await make().worstCaseCurve('alpha', 40)
    expect(curve).toHaveLength(40)
    expect(curve[0]).toBe(30)
    expect(curve[39]).toBe(40)
  })
  it('starts a job once however often it is submitted', async () => {
    const p = make()
    const a = await p.submit(job())
    const b = await p.submit(job())
    expect(b).toEqual(a)
    expect(p.submitted).toHaveLength(1)
  })
  it('refuses a cost cap below the worst case', async () => {
    await expect(make().submit(job({ maxMills: 10 }))).rejects.toThrow(/cap/)
  })
  it('reports status, and takes the actual cost from the balance', async () => {
    const p = make()
    const { providerJobId } = await p.submit(job())
    expect(await p.status(providerJobId)).toEqual({ state: 'running' })
    p.succeed('j', 60, [{ name: 'a.wav', key: 'out/j/a.wav' }])
    expect(await p.status(providerJobId)).toMatchObject({ state: 'succeeded', actualMills: 60 })
    expect(await p.balanceMills()).toBe(940)
  })
  it('reports a failure', async () => {
    const p = make()
    const { providerJobId } = await p.submit(job())
    p.fail('j', 'bad audio')
    expect(await p.status(providerJobId)).toEqual({ state: 'failed', reason: 'bad audio' })
  })
})
