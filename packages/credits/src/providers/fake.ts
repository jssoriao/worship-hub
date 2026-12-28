/** A provider for tests: a rate card (mills per started second, with a minimum), jobs that finish when told to. */
import type { PieceId } from '../types.ts'
import type { Billing, Provider, ProviderStatus, SubmitArgs } from '../provider.ts'
import { startedSeconds } from '../units.ts'

export interface FakeRate {
  millsPerSecond: number
  minimumMills: number
}

export class FakeProvider implements Provider {
  readonly id: string
  readonly pieces: ReadonlySet<PieceId>
  readonly billing: Billing
  /** every distinct submit, in order (a repeated jobId is not added again) */
  readonly submitted: SubmitArgs[] = []
  private readonly rates: Readonly<Record<PieceId, FakeRate>>
  private readonly jobs = new Map<string, { providerJobId: string; status: ProviderStatus }>()
  private balance: number | null

  constructor(args: { id: string; rates: Readonly<Record<PieceId, FakeRate>>; billing?: Billing; balanceMills?: number | null }) {
    this.id = args.id
    this.rates = args.rates
    this.pieces = new Set(Object.keys(args.rates))
    this.billing = args.billing ?? { kind: 'metered' }
    this.balance = args.balanceMills ?? null
  }

  worstCaseMills(piece: PieceId, seconds: number): number {
    const rate = this.rates[piece]
    if (!rate) throw new Error(`${this.id} cannot produce ${piece}`)
    return Math.max(rate.minimumMills, rate.millsPerSecond * startedSeconds(seconds))
  }

  async submit(args: SubmitArgs): Promise<{ providerJobId: string }> {
    const known = this.jobs.get(args.jobId)
    if (known) return { providerJobId: known.providerJobId }
    if (this.worstCaseMills(args.piece, args.seconds) > args.maxMills) throw new Error('cost cap is below what this request can cost')
    const providerJobId = `fake_${this.jobs.size + 1}`
    this.jobs.set(args.jobId, { providerJobId, status: { state: 'running' } })
    this.submitted.push(args)
    return { providerJobId }
  }

  async status(providerJobId: string): Promise<ProviderStatus> {
    for (const job of this.jobs.values()) if (job.providerJobId === providerJobId) return job.status
    throw new Error(`unknown provider job ${providerJobId}`)
  }

  async balanceMills(): Promise<number> {
    if (this.balance === null) throw new Error(`${this.id} has no prepaid balance`)
    return this.balance
  }

  /** Test helpers: finish or fail a job, change the balance. */
  succeed(jobId: string, actualMills: number, files: { name: string; url: string }[] = []): void {
    this.mustFind(jobId).status = { state: 'succeeded', files, actualMills }
    if (this.balance !== null) this.balance -= actualMills
  }
  fail(jobId: string, reason = 'failed'): void {
    this.mustFind(jobId).status = { state: 'failed', reason }
  }
  setBalance(mills: number): void {
    this.balance = mills
  }
  private mustFind(jobId: string) {
    const job = this.jobs.get(jobId)
    if (!job) throw new Error(`unknown job ${jobId}`)
    return job
  }
}
