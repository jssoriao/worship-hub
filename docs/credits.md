# Credits: paid processing without losing money

Some features cost money each time they run: splitting a song into stems, finding beats and chords, transcribing
lyrics. A church pays for a plan, the plan grants credits each month, and every job spends credits. This document
describes the module that does this (`packages/credits`), the rule that keeps every job at or above break-even, and how
the app uses it.

## Boundary

The module knows nothing about churches, songs or storage. It deals in opaque strings and numbers:

| Module knows | App knows |
|---|---|
| `accountId` (an opaque string) | a church; the app maps church id to account id |
| `piece` (what is produced: `stems`, `beats`, ...) | which song the piece is for and where the files go |
| `seconds` of audio | who may press the button (permissions) |
| `jobId` (idempotency key, chosen by the app) | turning finished files into a song |

Rules that keep the boundary real:

- `packages/credits` imports nothing from `apps/*`. A lint rule enforces it.
- It has its own tables (prefix `credits_`), its own migrations and its own tests. It takes a database handle and a
  clock as arguments; it never reads the environment.
- Everything it exposes is a plain function with serialisable arguments and results, and every call that changes
  state is idempotent. Moving it behind an HTTP API later means wrapping these functions, not redesigning them.
- Provider keys are passed in by the app (Worker secrets); the module never stores them.

## Units

- Money is stored in **mills**: 1 mill = $0.001. Providers bill in fractions of a cent (per started second), so cents
  would hide margin.
- A **credit** is a whole number. Customers see credits, never money.
- Time is UTC. A billing period is a UTC calendar month.

## Concepts

- **Plan**: a name, a monthly price (mills), a monthly grant (credits), and limits (`maxSecondsPerRequest`,
  `maxJobsInFlight`). An account without a plan is on the default plan, which grants nothing.
- **Piece**: one thing a job produces, in terms a church understands. The catalogue is provider-neutral.
- **Price list**: for each piece, credits per started minute. It is versioned (`effectiveFrom`); a job keeps the
  version it was quoted with.
- **Provider**: a service that can produce some pieces, reached through an adapter.
- **Quote**: the credits a request would cost and the provider's worst-case cost for it, before anything is held.
- **Reservation**: credits held for a job before it starts.
- **Settlement**: the reservation turned into a final charge when the job ends, or released when it fails.

## Ledger

Balance comes from an append-only table, `credits_entries`. Nothing is updated or deleted.

| kind | amount | meaning |
|---|---|---|
| `grant` | + | the plan's monthly credits; carries an `expiresAt` at the end of the period |
| `adjust` | +/- | a manual change by the platform admin, with a reason |
| `reserve` | - | held for a job |
| `release` | + | a reservation given back (job failed, cancelled, or cost less than reserved) |
| `expire` | - | unused grant credits removed at period end |

An account's available credits are the sum of its entries that have not expired. Grants are spent oldest first, so
what is about to expire is used before anything else. Credits do not roll over.

`credits_jobs` records each job: account, piece, seconds, provider, quote (credits and worst-case mills), status
(`reserved`, `running`, `succeeded`, `failed`, `cancelled`), provider job id, actual cost in mills, timestamps. The
ledger entries of a job reference its id.

## The break-even rule

Every credit must be worth more to us than the most it can cost us. Three quantities define it:

- **Net revenue per credit** of a plan: `(price - paymentFees - overheadShare) / grant`. Payment fees and the share of
  storage and infrastructure that the plan has to carry come from settings, not code.
- **Worst-case cost per credit** of a piece: the provider's worst-case cost for one minute, divided by the credits the
  price list charges for that minute. The worst case is the provider's own upper bound, not the average.
- **Cost share** (`maxCostShare`, a platform setting between 0 and 1): the largest part of a credit's net revenue that
  provider cost may use.

A price list and a plan set are **valid** only if, for every plan and every piece the plan can spend on:

```
worstCaseCostPerCredit(piece) <= maxCostShare * netRevenuePerCredit(plan)
```

and `maxCostShare < 1`. Then a plan used to its last credit costs less than it earns, whatever mix of pieces is
bought. This is checked:

- when a price list or plan is saved (an invalid one is rejected, naming the plan and piece that fail);
- when a provider's rates change (the adapter reports its current worst case; an invalid result pauses that provider
  until the price list is fixed);
- in a test that builds every plan and piece in the code defaults and fails the build when one could lose money.

Fixed provider costs (a provider that bills a monthly subscription instead of per use) are not per credit. They appear
in the report below and must be covered by the sum of plan revenue; the module warns when they are not.

The free plan grants no credits. A trial is a platform-funded grant (`adjust` with a reason) against a platform
budget, never a plan with a negative margin.

## Job flow

1. **Quote** `quote(accountId, request)`: reads the plan, the price list and the provider's worst-case cost. Refuses a
   request over `maxSecondsPerRequest`. Changes nothing.
2. **Reserve** `reserve(accountId, jobId, request)`: in one transaction under a lock, checks that the account has
   enough credits, is under `maxJobsInFlight`, that the provider is enabled and its prepaid balance (when it has one)
   covers the worst-case cost, and that the platform-wide spend ceiling is not reached. Then writes the `reserve`
   entry and the job. Calling it again with the same `jobId` returns the same reservation.
3. **Submit**: the adapter sends the job with `jobId` as the idempotency key and the reserved worst-case cost as the
   provider's cost cap, so the provider cannot charge more than was reserved.
4. **Progress**: the provider's webhook or a poll moves the job to `running`, then to an end state.
5. **Results**: the app copies the produced files into its own storage, before the provider's links expire.
6. **Settle** `settle(jobId, outcome)`: on success, stores the actual cost and keeps the charge (the credits were
   already taken at reserve; any difference between quote and a cheaper outcome is released). On failure or
   cancellation, writes a `release` for the whole reservation. A job stuck in `reserved` or `running` past a
   deadline is settled as failed by a periodic sweep, which also writes the `expire` entries.

Because the price is locked at reserve time and the provider is capped at the reserved cost, a job's credits charged
never fall below its provider cost times the margin the price list guarantees.

## Providers

```ts
interface Provider {
  id: string
  /** what it can produce, with the options each piece accepts */
  pieces: ReadonlySet<PieceId>
  /** how it bills: per use, or a fixed monthly fee */
  billing: { kind: 'metered' } | { kind: 'bundle'; monthlyMills: number }
  /** upper bound of what this request can cost, in mills (never an average) */
  worstCaseMills(piece: PieceId, seconds: number): number
  submit(args: { jobId: string; piece: PieceId; input: InputRef; seconds: number; maxMills: number }): Promise<{ providerJobId: string }>
  status(providerJobId: string): Promise<ProviderStatus>   // running | succeeded (files, actualMills) | failed (reason)
  /** the prepaid balance in mills, when the provider has one */
  balanceMills?(): Promise<number>
}
```

Adapters live in `packages/credits/src/providers/`, one file each, with a fake provider for tests. A provider's rate
card is code in its adapter (it is what that provider charges, not our price). Which provider serves a piece is a
setting (`routes: piece -> ordered list of provider ids`); the first enabled provider that can serve the request is
used, and a provider that is paused or out of balance is skipped.

## Limits

- Per request: `maxSecondsPerRequest`.
- Per account: `maxJobsInFlight`, and the credit balance.
- Per platform: a spend ceiling over all accounts for the month, and each provider's prepaid balance.
- The app adds its own request rate limits on its endpoints; the module does not rate limit calls.

## Reporting

`report(period)` returns, for the platform and per account: credits granted, spent, released, expired; provider spend
(sum of actual cost) per provider; revenue of the plans in force; fixed provider fees; margin; and the jobs whose
actual cost was above their quote (cost drift). A negative margin for the platform or a drift above a threshold is
flagged.

## What the app does

- Maps a church to an `accountId` (its organization id) and sets its plan.
- Calls `quote`, `reserve`, `settle` and shows the account's credits and jobs.
- Provides the input (a reference to the uploaded audio) and takes the files from a finished job into R2 and the
  song's manifests.
- Decides who may run jobs (a permission named for the feature, not for a provider).
- Runs the periodic sweep and the provider webhooks (Worker cron and routes).

## Tests

- **Margin invariant:** every plan in the defaults, spent to its last credit on the worst-case mix of pieces, costs
  less than its price.
- **Concurrency:** many simultaneous reservations never spend more than the balance.
- **Idempotency:** reserving, submitting and settling twice with the same `jobId` changes nothing the second time.
- **Failure:** a failed or cancelled job restores the account's credits; a timed-out job is swept.
- **Expiry:** grants expire at period end, oldest first, and are not carried over.
- **Providers:** the fake provider drives every status; each real adapter is tested against recorded responses.
