/** What a job produces, in terms a church understands ("stems", "beats", ...). The catalogue is the app's; the module treats it as opaque. */
export type PieceId = string

/** A plan: what an account pays each month and what that grants. A plan with `grantCredits` 0 grants nothing (the free plan). */
export interface Plan {
  id: string
  name: string
  /** the monthly price, in mills */
  priceMills: number
  /** credits granted at the start of each UTC month; they expire at its end (no rollover) */
  grantCredits: number
  maxSecondsPerRequest: number
  maxJobsInFlight: number
}

/** Credits charged per started minute of audio, for each piece. A piece without an entry is not for sale. */
export interface PriceList {
  /** when this list took effect (ISO date); a job keeps the list it was quoted with */
  effectiveFrom: string
  creditsPerMinute: Readonly<Record<PieceId, number>>
}

/** Platform settings the break-even rule reads. All of them are settings, never code constants of the app. */
export interface Settings {
  /** the largest part of a credit's net revenue that provider cost may use, in basis points (1..9999) */
  maxCostShareBps: number
  /** payment provider's percentage fee, in basis points */
  paymentFeeBps: number
  /** payment provider's fixed fee per charge, in mills */
  paymentFeeFixedMills: number
  /** storage and infrastructure an account's plan has to carry each month, in mills */
  overheadMills: number
}

/** Which providers may serve a piece, in order of preference. */
export type Routes = Readonly<Record<PieceId, readonly string[]>>
