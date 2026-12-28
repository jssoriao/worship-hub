# Providers: the contract between the app and a provider

A provider produces pieces (stems, beats, chords, ...) from audio and bills for them. The credits module
(`packages/credits`, see `credits.md`) talks to providers only through the `Provider` interface in
`packages/credits/src/provider.ts`. A provider can run in the same process (the fake used in tests) or in its own
Worker, reached through a service binding. This document is the contract both sides keep.

## Shape

The app's Worker holds a service binding with a neutral name (for example `STEMS_PROVIDER`) to a Worker that
implements the calls below as methods of a `WorkerEntrypoint` (Cloudflare RPC). A service binding has no public URL:
only Workers of the same account that are given the binding can call it. A small adapter in the app, the remote
provider, turns the binding into a `Provider`. Which binding serves which routes is configuration, not code.

The provider Worker owns everything about the service it talks to: its credentials (Worker secrets), its API, its rate
card and its file handling. None of that appears in the app's repository.

## Calls

```ts
capabilities(): Promise<{ pieces: string[]; billing: { kind: 'metered' } | { kind: 'bundle'; monthlyMills: number } }>
worstCaseMills(piece: string, seconds: number): Promise<number>
worstCaseCurve(piece: string, maxSeconds: number): Promise<number[]>
submit(args: SubmitArgs): Promise<{ providerJobId: string }>
status(providerJobId: string): Promise<ProviderStatus>
balanceMills?(): Promise<number>
```

- **`worstCaseMills`**: the most the request can cost, in mills, for `seconds` of audio. An upper bound, never an
  average: the provider rounds up and includes minimum charges. The app reserves exactly this amount.
- **`worstCaseCurve`**: the same for every length from 1 to `maxSeconds` in one call (index `i` is the cost of
  `i + 1` seconds). The pricing check needs every length, and one call per length would be hundreds of calls.
- **`submit`**: starts a job.
  - `jobId` is the idempotency key. Submitting the same `jobId` again returns the same `providerJobId` and starts
    nothing new, so a retry after a timeout never pays twice.
  - `maxMills` is a hard cost cap. The provider passes it to the service as its own cap where the service has one, and
    refuses the job (throws) when the request could cost more.
  - `input.key` is an object in the shared bucket that holds the audio; the provider reads it there.
  - `outputPrefix` is the key prefix where the provider must put every result file. The app chooses the layout, so
    the provider never needs to know about songs, libraries or churches.
- **`status`**: `running`, or `succeeded` with the result files and the actual cost in mills, or `failed` with a
  reason. A failed job costs nothing; the app releases its reserved credits.
- **`balanceMills`**: only for providers with a prepaid balance. The app stops accepting jobs when the balance does
  not cover the worst case of a new one.

## Files

Results are copied into the shared bucket by the provider before `status` reports `succeeded`, under `outputPrefix`.
A `ResultFile` is `{ name, key, bytes? }` where `key` is the object key in that bucket and always starts with the
job's `outputPrefix`. The app never receives a link to the provider's own storage, so a provider whose links expire
quickly needs no special handling in the app.

The app treats the files as untrusted input: it checks type and size, and re-encodes audio into the tiers the
player uses before a song is published.

## Errors and timing

- A call that fails because the provider is unreachable is retried by the app with the same arguments; `submit` is
  safe to retry because of the idempotency key.
- A job that is not finished by its deadline is settled as failed by the app's sweep (see `credits.md`).
- The provider may use its own webhooks, queues or cron internally. The app only polls `status`.

## Adding a provider

1. Implement the calls above in a Worker (or in `packages/credits/src/providers/` for one that runs in-process).
2. Add it to the routes setting for the pieces it serves, with the app's price list covering them.
3. Run the pricing check (`validatePricing`): it fails when the provider's worst-case cost for any length would let a
   plan lose money, and names the plan, piece and length.

## Tests

The fake provider (`packages/credits/src/providers/fake.ts`) implements the whole contract in memory: idempotent
`submit`, the cost cap, running, succeeded and failed states, and a prepaid balance. Every provider is tested against
the same expectations, with recorded responses for the service it wraps.
