import { describe, expect, it } from 'vitest'
import { creditsFor, netRevenueMills, settingsProblems, validatePricing } from '../src/pricing.ts'
import { FakeProvider } from '../src/providers/fake.ts'
import type { Plan, PriceList, Settings } from '../src/types.ts'
import { list, plans, providers, routes, settings } from './fixtures.ts'

const check = async (over: Partial<{ plans: Plan[]; list: PriceList; settings: Settings; routes: typeof routes; providers: ReturnType<typeof providers> }> = {}) =>
  validatePricing({ plans, list, routes, providers: providers(), settings, ...over })

describe('creditsFor', () => {
  it('charges per started minute', async () => {
    expect(creditsFor(list, 'alpha', 1)).toBe(3)
    expect(creditsFor(list, 'alpha', 60)).toBe(3)
    expect(creditsFor(list, 'alpha', 61)).toBe(6)
  })
  it('is null for a piece with no price', async () => {
    expect(creditsFor(list, 'gamma', 60)).toBeNull()
    expect(creditsFor({ ...list, creditsPerMinute: { alpha: 0 } }, 'alpha', 60)).toBeNull()
  })
})

describe('netRevenueMills', () => {
  it('takes off the percentage fee, the fixed fee and the overhead', async () => {
    // 10000 - ceil(10000*300/10000)=300 - 300 - 1000
    expect(netRevenueMills(plans[1], settings)).toBe(8400)
  })
  it('is 0 for a free plan', async () => {
    expect(netRevenueMills(plans[0], settings)).toBe(0)
  })
})

describe('validatePricing', () => {
  it('accepts the fixture config', async () => {
    expect(await check()).toEqual([])
  })
  it('skips a plan that grants nothing', async () => {
    expect(await check({ plans: [plans[0]] })).toEqual([])
  })
  it('rejects a price list that charges too few credits', async () => {
    const cheap: PriceList = { ...list, creditsPerMinute: { alpha: 1, beta: 1 } }
    const v = await check({ list: cheap })
    expect(v.length).toBeGreaterThan(0)
    expect(v.some((x) => x.piece === 'alpha')).toBe(true)
  })
  it('rejects a plan that grants too many credits for its price', async () => {
    const v = await check({ plans: [{ ...plans[1], grantCredits: 1000 }] })
    expect(v.some((x) => x.plan === 'small')).toBe(true)
  })
  it('rejects a plan that nets nothing', async () => {
    const v = await check({ plans: [{ ...plans[1], priceMills: 1000 }] })
    expect(v[0].reason).toMatch(/nets/)
  })
  it('rejects a provider rate rise', async () => {
    const dear = { ...providers(), 'prov-a': new FakeProvider({ id: 'prov-a', rates: { alpha: { millsPerSecond: 5, minimumMills: 30 }, beta: { millsPerSecond: 0.1, minimumMills: 5 } } }) }
    expect((await check({ providers: dear })).some((x) => x.provider === 'prov-a' && x.piece === 'alpha')).toBe(true)
  })
  it('names the first failing length', async () => {
    const v = await check({ plans: [{ ...plans[1], grantCredits: 1000 }] })
    expect(v[0].seconds).toBeGreaterThan(0)
  })
  it('rejects a routed piece with no price', async () => {
    const v = await check({ routes: { ...routes, gamma: ['prov-a'] }, providers: providers() })
    expect(v.some((x) => x.piece === 'gamma')).toBe(true)
  })
  it('rejects an unknown provider and a provider that cannot make the piece', async () => {
    expect((await check({ routes: { alpha: ['nope'] } })).some((x) => x.reason.includes('unknown provider'))).toBe(true)
    expect((await check({ routes: { alpha: ['prov-b'] } })).some((x) => x.reason.includes('cannot produce'))).toBe(true)
  })
  it('rejects bad settings', async () => {
    for (const bad of [{ maxCostShareBps: 0 }, { maxCostShareBps: 10_000 }, { paymentFeeBps: -1 }, { overheadMills: 1.5 }]) {
      expect(settingsProblems({ ...settings, ...bad }).length).toBeGreaterThan(0)
      expect((await check({ settings: { ...settings, ...bad } })).length).toBeGreaterThan(0)
    }
  })
})

/** Seeded random configs: whenever the validator accepts one, a plan spent to its last credit costs less than its price. */
describe('the margin invariant', () => {
  const rng = (seed: number) => () => {
    seed = (seed * 1_664_525 + 1_013_904_223) % 4_294_967_296
    return seed / 4_294_967_296
  }
  it('holds for every accepted config, spent on the worst mix', async () => {
    const random = rng(42)
    let accepted = 0
    for (let n = 0; n < 400; n++) {
      const s: Settings = { maxCostShareBps: 1000 + Math.floor(random() * 8000), paymentFeeBps: Math.floor(random() * 500), paymentFeeFixedMills: Math.floor(random() * 500), overheadMills: Math.floor(random() * 3000) }
      const plan: Plan = { id: 'p', name: 'P', priceMills: 2000 + Math.floor(random() * 60_000), grantCredits: 10 + Math.floor(random() * 800), maxSecondsPerRequest: 60 + Math.floor(random() * 540), maxJobsInFlight: 1 }
      const pricing: PriceList = { effectiveFrom: 'x', creditsPerMinute: { alpha: 1 + Math.floor(random() * 8), beta: 1 + Math.floor(random() * 4) } }
      const provs = { 'prov-a': new FakeProvider({ id: 'prov-a', rates: { alpha: { millsPerSecond: random() * 2, minimumMills: Math.floor(random() * 60) }, beta: { millsPerSecond: random() * 0.5, minimumMills: Math.floor(random() * 20) } } }) }
      const r = { alpha: ['prov-a'], beta: ['prov-a'] }
      if ((await validatePricing({ plans: [plan], list: pricing, routes: r, providers: provs, settings: s })).length > 0) continue
      accepted++
      // spend every credit on whichever request has the highest worst-case cost per credit
      let worst = 0
      for (const piece of ['alpha', 'beta']) {
        for (let seconds = 1; seconds <= plan.maxSecondsPerRequest; seconds++) {
          worst = Math.max(worst, provs['prov-a'].costOf(piece, seconds) / creditsFor(pricing, piece, seconds)!)
        }
      }
      expect(worst * plan.grantCredits).toBeLessThan(plan.priceMills)
      expect(worst * plan.grantCredits).toBeLessThanOrEqual((s.maxCostShareBps / 10_000) * netRevenueMills(plan, s) + 1e-6)
    }
    expect(accepted).toBeGreaterThan(20)
  })
})
