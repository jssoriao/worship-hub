import { describe, expect, it } from 'vitest'
import { FakeProvider } from '../src/providers/fake.ts'

const make = () => new FakeProvider({ id: 'f', rates: { alpha: { millsPerSecond: 1, minimumMills: 30 } }, balanceMills: 1000 })

describe('FakeProvider', () => {
  it('prices with a minimum and per started second', () => {
    const p = make()
    expect(p.worstCaseMills('alpha', 5)).toBe(30)
    expect(p.worstCaseMills('alpha', 240)).toBe(240)
    expect(() => p.worstCaseMills('other', 5)).toThrow()
  })
  it('starts a job once however often it is submitted', async () => {
    const p = make()
    const a = await p.submit({ jobId: 'j1', piece: 'alpha', input: { ref: 'x' }, seconds: 60, maxMills: 100 })
    const b = await p.submit({ jobId: 'j1', piece: 'alpha', input: { ref: 'x' }, seconds: 60, maxMills: 100 })
    expect(b).toEqual(a)
    expect(p.submitted).toHaveLength(1)
  })
  it('refuses a cost cap below the worst case', async () => {
    await expect(make().submit({ jobId: 'j', piece: 'alpha', input: { ref: 'x' }, seconds: 60, maxMills: 10 })).rejects.toThrow(/cap/)
  })
  it('reports status, and takes the actual cost from the balance', async () => {
    const p = make()
    const { providerJobId } = await p.submit({ jobId: 'j', piece: 'alpha', input: { ref: 'x' }, seconds: 60, maxMills: 100 })
    expect(await p.status(providerJobId)).toEqual({ state: 'running' })
    p.succeed('j', 60, [{ name: 'a.wav', url: 'u' }])
    expect(await p.status(providerJobId)).toMatchObject({ state: 'succeeded', actualMills: 60 })
    expect(await p.balanceMills()).toBe(940)
  })
  it('reports a failure', async () => {
    const p = make()
    const { providerJobId } = await p.submit({ jobId: 'j', piece: 'alpha', input: { ref: 'x' }, seconds: 60, maxMills: 100 })
    p.fail('j', 'bad audio')
    expect(await p.status(providerJobId)).toEqual({ state: 'failed', reason: 'bad audio' })
  })
})
