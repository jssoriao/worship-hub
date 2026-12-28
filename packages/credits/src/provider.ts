/**
 * A service that produces some pieces. A provider can be in this process (the fake used in tests) or behind a binding to
 * another Worker, so every call that may cross a boundary is async. The contract is written down in docs/providers.md.
 */
import type { PieceId } from './types.ts'

/** Where the input audio is: an object key in the bucket the app and the provider share. */
export interface InputRef {
  key: string
}

/** A result file the provider has put in the shared bucket, under the `outputPrefix` of the job. */
export interface ResultFile {
  name: string
  /** the object key in the shared bucket (always starts with the job's `outputPrefix`) */
  key: string
  bytes?: number
}

export type ProviderStatus =
  | { state: 'running' }
  | { state: 'succeeded'; files: ResultFile[]; actualMills: number }
  | { state: 'failed'; reason: string }

export type Billing = { kind: 'metered' } | { kind: 'bundle'; monthlyMills: number }

export interface Capabilities {
  /** what it can produce */
  pieces: readonly PieceId[]
  billing: Billing
}

export interface SubmitArgs {
  /** also the provider's idempotency key: submitting the same job twice must not start it twice */
  jobId: string
  piece: PieceId
  input: InputRef
  /** where to put the result files in the shared bucket (the app chooses the layout) */
  outputPrefix: string
  seconds: number
  /** the provider must not charge more than this (the reserved worst-case cost) */
  maxMills: number
}

export interface Provider {
  /** the name the app routes by (a setting); not a secret and not tied to any service */
  id: string
  capabilities(): Promise<Capabilities>
  /** the most this request can cost, in mills: an upper bound, never an average */
  worstCaseMills(piece: PieceId, seconds: number): Promise<number>
  /** worst-case costs for 1..maxSeconds seconds in one call: index i is the cost of i + 1 seconds (the pricing check needs every length) */
  worstCaseCurve(piece: PieceId, maxSeconds: number): Promise<number[]>
  submit(args: SubmitArgs): Promise<{ providerJobId: string }>
  status(providerJobId: string): Promise<ProviderStatus>
  /** the prepaid balance in mills, for providers that have one */
  balanceMills?(): Promise<number>
}
