/** A service that produces some pieces. Adapters live in `providers/`; a provider's rate card is code in its adapter. */
import type { PieceId } from './types.ts'

/** Where the input audio is: an opaque reference the app and the adapter agree on (a URL the provider can fetch, an upload id). */
export interface InputRef {
  ref: string
}

export interface ResultFile {
  name: string
  url: string
  bytes?: number
}

export type ProviderStatus =
  | { state: 'running' }
  | { state: 'succeeded'; files: ResultFile[]; actualMills: number }
  | { state: 'failed'; reason: string }

export type Billing = { kind: 'metered' } | { kind: 'bundle'; monthlyMills: number }

export interface SubmitArgs {
  /** also the provider's idempotency key: submitting the same job twice must not start it twice */
  jobId: string
  piece: PieceId
  input: InputRef
  seconds: number
  /** the provider must not charge more than this (the reserved worst-case cost) */
  maxMills: number
}

export interface Provider {
  id: string
  /** what it can produce */
  pieces: ReadonlySet<PieceId>
  billing: Billing
  /** the most this request can cost, in mills: an upper bound, never an average */
  worstCaseMills(piece: PieceId, seconds: number): number
  submit(args: SubmitArgs): Promise<{ providerJobId: string }>
  status(providerJobId: string): Promise<ProviderStatus>
  /** the prepaid balance in mills, for providers that have one */
  balanceMills?(): Promise<number>
}
