/** Made-up plans, prices and rates for tests only. They are not the real ones (those are settings in the database). */
import { FakeProvider } from '../src/providers/fake.ts'
import type { Plan, PriceList, Routes, Settings } from '../src/types.ts'

export const settings: Settings = { maxCostShareBps: 4000, paymentFeeBps: 300, paymentFeeFixedMills: 300, overheadMills: 1000 }

export const plans: Plan[] = [
  { id: 'free', name: 'Free', priceMills: 0, grantCredits: 0, maxSecondsPerRequest: 600, maxJobsInFlight: 1 },
  { id: 'small', name: 'Small', priceMills: 10_000, grantCredits: 100, maxSecondsPerRequest: 600, maxJobsInFlight: 2 },
  { id: 'big', name: 'Big', priceMills: 30_000, grantCredits: 400, maxSecondsPerRequest: 600, maxJobsInFlight: 4 },
]

export const list: PriceList = { effectiveFrom: '2030-01-01', creditsPerMinute: { alpha: 3, beta: 1 } }

export const routes: Routes = { alpha: ['prov-a'], beta: ['prov-a', 'prov-b'] }

export const providerA = () =>
  new FakeProvider({ id: 'prov-a', rates: { alpha: { millsPerSecond: 1, minimumMills: 30 }, beta: { millsPerSecond: 0.1, minimumMills: 5 } } })
export const providerB = () => new FakeProvider({ id: 'prov-b', rates: { beta: { millsPerSecond: 0.2, minimumMills: 8 } } })

export const providers = () => ({ 'prov-a': providerA(), 'prov-b': providerB() })
