/**
 * Pricing and the break-even rule (docs/credits.md): a price list and a plan set are valid only when, for every plan
 * and every piece the plan can spend on, the provider's worst-case cost per credit stays within `maxCostShare` of the
 * plan's net revenue per credit. Then a plan spent to its last credit costs less than it earns, whatever the mix.
 * Everything is integer arithmetic (no floats), so the check is exact.
 */
import type { PieceId, Plan, PriceList, Routes, Settings } from './types.ts'
import type { Provider } from './provider.ts'
import { BPS, startedMinutes } from './units.ts'

/** Credits charged for `seconds` of `piece`, or null when the piece is not for sale. */
export function creditsFor(list: PriceList, piece: PieceId, seconds: number): number | null {
  const perMinute = list.creditsPerMinute[piece]
  return Number.isInteger(perMinute) && perMinute > 0 ? perMinute * startedMinutes(seconds) : null
}

/** What a plan nets each month after payment fees and the overhead it carries, in mills (can be zero or negative). */
export function netRevenueMills(plan: Plan, settings: Settings): number {
  if (plan.priceMills === 0) return 0
  const percentFee = Math.ceil((plan.priceMills * settings.paymentFeeBps) / BPS)
  return plan.priceMills - percentFee - settings.paymentFeeFixedMills - settings.overheadMills
}

export interface Violation {
  plan: string
  piece: PieceId
  provider: string
  /** the request length at which it fails (0 when the problem is not about a length) */
  seconds: number
  reason: string
}

/** Problems with the settings themselves. */
export function settingsProblems(settings: Settings): string[] {
  const out: string[] = []
  const whole = (n: number) => Number.isInteger(n) && n >= 0
  if (!Number.isInteger(settings.maxCostShareBps) || settings.maxCostShareBps < 1 || settings.maxCostShareBps >= BPS) out.push('maxCostShareBps must be a whole number from 1 to 9999')
  if (!whole(settings.paymentFeeBps) || settings.paymentFeeBps >= BPS) out.push('paymentFeeBps must be a whole number from 0 to 9999')
  if (!whole(settings.paymentFeeFixedMills)) out.push('paymentFeeFixedMills must be a whole number of mills, 0 or more')
  if (!whole(settings.overheadMills)) out.push('overheadMills must be a whole number of mills, 0 or more')
  return out
}

/**
 * Every way the plans, price list and routes could lose money. Empty means valid. Checks, for each plan that grants
 * credits and each routed piece: the piece is priced, the plan nets something, and for every request length up to the
 * plan's maximum the provider's worst-case cost times the plan's credits is within the allowed share of its net revenue
 * times the credits charged. (Cross-multiplied, so no division and no rounding.)
 */
export async function validatePricing(args: {
  plans: readonly Plan[]
  list: PriceList
  routes: Routes
  providers: Readonly<Record<string, Pick<Provider, 'capabilities' | 'worstCaseCurve'>>>
  settings: Settings
}): Promise<Violation[]> {
  const { plans, list, routes, providers, settings } = args
  const out: Violation[] = []
  // each provider is asked once per piece and length, however many plans there are
  const abilities = new Map<string, Promise<Set<PieceId>>>()
  const capabilitiesOf = (id: string, provider: Pick<Provider, 'capabilities'>) => {
    if (!abilities.has(id)) abilities.set(id, provider.capabilities().then((c) => new Set(c.pieces)))
    return abilities.get(id)!
  }
  const curves = new Map<string, Promise<number[]>>()
  const curveOf = (id: string, provider: Pick<Provider, 'worstCaseCurve'>, piece: PieceId, max: number) => {
    const k = `${id}|${piece}|${max}`
    if (!curves.has(k)) curves.set(k, provider.worstCaseCurve(piece, max))
    return curves.get(k)!
  }
  for (const problem of settingsProblems(settings)) out.push({ plan: '*', piece: '*', provider: '*', seconds: 0, reason: problem })
  if (out.length > 0) return out
  for (const plan of plans) {
    if (plan.grantCredits === 0) continue
    if (!Number.isInteger(plan.grantCredits) || plan.grantCredits < 0) {
      out.push({ plan: plan.id, piece: '*', provider: '*', seconds: 0, reason: 'grantCredits must be a whole number' })
      continue
    }
    const net = netRevenueMills(plan, settings)
    if (net <= 0) {
      out.push({ plan: plan.id, piece: '*', provider: '*', seconds: 0, reason: `grants ${plan.grantCredits} credits but nets ${net} mills after fees and overhead` })
      continue
    }
    for (const [piece, ids] of Object.entries(routes)) {
      for (const id of ids) {
        const provider = providers[id]
        if (!provider) {
          out.push({ plan: plan.id, piece, provider: id, seconds: 0, reason: 'routed to an unknown provider' })
          continue
        }
        const can = await capabilitiesOf(id, provider)
        if (!can.has(piece)) {
          out.push({ plan: plan.id, piece, provider: id, seconds: 0, reason: 'provider cannot produce this piece' })
          continue
        }
        if (creditsFor(list, piece, 60) === null) {
          out.push({ plan: plan.id, piece, provider: id, seconds: 0, reason: 'piece is routed but has no price' })
          continue
        }
        const curve = await curveOf(id, provider, piece, plan.maxSecondsPerRequest)
        for (let seconds = 1; seconds <= plan.maxSecondsPerRequest; seconds++) {
          const credits = creditsFor(list, piece, seconds)!
          const cost = curve[seconds - 1]
          // cost / credits <= share * net / grant   <=>   cost * grant * BPS <= shareBps * net * credits
          if (cost * plan.grantCredits * BPS > settings.maxCostShareBps * net * credits) {
            out.push({ plan: plan.id, piece, provider: id, seconds, reason: `costs up to ${cost} mills for ${credits} credits, more than ${settings.maxCostShareBps} bps of what a credit nets` })
            break // the first failing length is enough to name
          }
        }
      }
    }
  }
  return out
}
