import { ExternalLinkIcon, RefreshCwIcon } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Alert } from '@/components/ui/alert'
import { Badge } from '@/components/ui/badge'
import { Button, buttonVariants } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { PageHeader } from '../components/PageHeader'
import { markHealthSeen } from '../lib/platform'
import { loadErrors, loadStorage, type ErrorGroup, type ErrorList, type StorageReport } from '../lib/platform-api'
const KINDS: Record<string, string> = { mail: 'Sign-in email', database: 'Database', storage: 'Files (R2)', other: 'Other' }
const KIND_ORDER = ['mail', 'database', 'storage', 'other']
// the dashboard fills in the account for `:account`; the Worker is `worship-hub` (wrangler.jsonc)
const DASH = 'https://dash.cloudflare.com/?to=/:account/workers/services/view/worship-hub/production'
const LINKS = [
  { href: `${DASH}/metrics`, label: 'Requests and errors' },
  { href: `${DASH}/observability/logs`, label: 'Workers Logs' },
]
function size(bytes: number): string {
  if (bytes >= 1e9) return `${(bytes / 1e9).toFixed(2)} GB`
  if (bytes >= 1e6) return `${(bytes / 1e6).toFixed(1)} MB`
  if (bytes >= 1e3) return `${Math.round(bytes / 1e3)} KB`
  return `${bytes} B`
}
const when = (iso: string) => new Date(iso).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' })
const message = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)
function ErrorRow({ g }: { g: ErrorGroup }) {
  return (
    <li className="flex flex-wrap items-baseline gap-x-3 gap-y-1 px-3 py-2.5">
      <p className="min-w-0 flex-1 basis-60 font-mono text-xs break-all">{g.route}</p>
      <p className="text-xs text-muted-foreground">
        {g.churchName ?? (g.churchId ? 'a removed church' : 'no church')}
        {g.churchId && <span className="font-mono"> · {g.churchId}</span>}
      </p>
      <p className="text-xs text-muted-foreground">
        {g.status ? `${g.status} ` : ''}
        {g.detail}
      </p>
      <p className="text-xs text-muted-foreground tabular-nums">
        {g.count === 1 ? when(g.last) : `${when(g.first)} to ${when(g.last)}`}
      </p>
      <Badge variant="secondary" className="tabular-nums" aria-label={`${g.count} times`}>
        {g.count}×
      </Badge>
    </li>
  )
}
function Errors({ list }: { list: ErrorList }) {
  const kinds = [...new Set([...KIND_ORDER, ...list.groups.map((g) => g.kind)])].filter((k) => list.groups.some((g) => g.kind === k))
  if (kinds.length === 0) return <Card className="mt-2 px-3 py-4 text-sm text-muted-foreground">No unexpected errors in the last 30 days.</Card>
  return (
    <div className="mt-2 grid gap-4">
      {kinds.map((kind) => {
        const rows = list.groups.filter((g) => g.kind === kind)
        const total = rows.reduce((n, g) => n + g.count, 0)
        return (
          <section key={kind} aria-label={KINDS[kind] ?? kind}>
            <h3 className="flex items-baseline gap-2 px-1 text-sm font-medium">
              {KINDS[kind] ?? kind}
              <span className="text-xs font-normal text-muted-foreground tabular-nums">
                {total} {total === 1 ? 'error' : 'errors'}
              </span>
            </h3>
            <Card className="mt-1.5 gap-0 py-0">
              <ul className="divide-y divide-border">
                {rows.map((g) => (
                  <ErrorRow key={`${g.route}|${g.churchId}`} g={g} />
                ))}
              </ul>
            </Card>
          </section>
        )
      })}
    </div>
  )
}
function Storage({ report, counting }: { report: StorageReport; counting: boolean }) {
  return (
    <>
      <p className="mt-1 px-1 text-sm text-muted-foreground">
        {size(report.totalBytes)} in all
        {report.sharedBytes > 0 && `, of which ${size(report.sharedBytes)} of stems used by more than one church (counted once)`}
        {counting && ' · counting…'}
        {!counting && report.pending > 0 && ` · ${report.pending} still to count`}
        {report.failed > 0 && ` · ${report.failed} could not be counted`}
      </p>
      <Card className="mt-2 gap-0 py-0">
        <ul className="divide-y divide-border">
          {report.churches.map((c) => (
            <li key={c.id} className="flex flex-wrap items-baseline gap-x-4 gap-y-1 px-3 py-2.5">
              <div className="min-w-0 flex-1 basis-48">
                <p className="truncate text-sm font-medium">{c.name}</p>
                <p className="font-mono text-xs break-all text-muted-foreground">{c.id}</p>
              </div>
              <p className="text-sm tabular-nums">
                {c.songs.active} {c.songs.active === 1 ? 'song' : 'songs'}
                {c.songs.archived > 0 && <span className="text-muted-foreground"> + {c.songs.archived} archived</span>}
              </p>
              <p className="text-sm tabular-nums">
                {size(c.ownBytes)} <span className="text-xs text-muted-foreground">own</span>
              </p>
              <p className="text-sm tabular-nums">
                {size(c.libraryBytes)} <span className="text-xs text-muted-foreground">stems used</span>
              </p>
              {c.sharedWith.length > 0 && (
                <p className="w-full text-xs text-muted-foreground">
                  Shares stems with {c.sharedWith.map((s) => `${s.name || s.id} (${s.audio} ${s.audio === 1 ? 'song' : 'songs'}, ${size(s.bytes)})`).join(', ')}
                </p>
              )}
            </li>
          ))}
          {report.churches.length === 0 && <li className="px-3 py-4 text-sm text-muted-foreground">No churches.</li>}
        </ul>
      </Card>
    </>
  )
}
/**
 * The platform admin's page (users.platform_admin; the Worker checks it on every call, this page is only reached from a link
 * that is hidden for everyone else): unexpected errors of the last 30 days grouped by kind, the storage each church uses with the
 * stems it shares, and links to Cloudflare for request graphs and the full logs.
 */
export default function HealthPage() {
  const [errors, setErrors] = useState<ErrorList | null>(null)
  const [errorsFailed, setErrorsFailed] = useState('')
  const [storage, setStorage] = useState<StorageReport | null>(null)
  const [storageFailed, setStorageFailed] = useState('')
  const [counting, setCounting] = useState(true)
  // bumped by Refresh: errors are read again and the storage is counted again
  const [round, setRound] = useState({ n: 0, recount: undefined as number | undefined })
  useEffect(() => {
    let live = true
    loadErrors().then(
      (list) => {
        if (!live) return
        setErrors(list)
        setErrorsFailed('')
        markHealthSeen(list.now)
      },
      (e: unknown) => live && setErrorsFailed(message(e, 'Could not load the errors.')),
    )
    return () => {
      live = false
    }
  }, [round])
  useEffect(() => {
    let live = true
    // a request counts a bounded amount; ask again until nothing is left (or nothing moves)
    void (async () => {
      let before = Infinity
      for (let i = 0; i < 40 && live; i++) {
        const report = await loadStorage(round.recount)
        if (!live) return
        setStorage(report)
        setStorageFailed('')
        if (report.pending === 0 || report.pending >= before) break
        before = report.pending
      }
    })()
      .catch((e: unknown) => live && setStorageFailed(message(e, 'Could not count the storage.')))
      .finally(() => live && setCounting(false))
    return () => {
      live = false
    }
  }, [round.recount])
  return (
    <div className="mx-auto max-w-4xl px-4 pt-3 pb-24 md:px-6">
      <PageHeader
        title="Health"
        actions={
          <Button
            variant="outline"
            size="sm"
            className="mobile:min-h-11"
            onClick={() => {
              setCounting(true)
              setRound((r) => ({ n: r.n + 1, recount: Date.now() }))
            }}
          >
            <RefreshCwIcon aria-hidden="true" />
            Refresh
          </Button>
        }
      />
      <section aria-label="Errors" className="mt-5">
        <h2 className="px-1 text-xs font-semibold tracking-wide text-muted-foreground uppercase">Errors, last 30 days</h2>
        {errorsFailed && (
          <Alert variant="destructive" className="mt-2">
            {errorsFailed}
          </Alert>
        )}
        {!errors && !errorsFailed && (
          <p role="status" className="mt-2 px-1 text-sm text-muted-foreground">
            Loading…
          </p>
        )}
        {errors && <Errors list={errors} />}
      </section>
      <section aria-label="Storage" className="mt-8">
        <h2 className="px-1 text-xs font-semibold tracking-wide text-muted-foreground uppercase">Storage</h2>
        {storageFailed && (
          <Alert variant="destructive" className="mt-2">
            {storageFailed}
          </Alert>
        )}
        {!storage && !storageFailed && (
          <p role="status" className="mt-2 px-1 text-sm text-muted-foreground">
            Counting…
          </p>
        )}
        {storage && <Storage report={storage} counting={counting} />}
      </section>
      <section aria-label="Cloudflare" className="mt-8">
        <h2 className="px-1 text-xs font-semibold tracking-wide text-muted-foreground uppercase">Cloudflare</h2>
        <div className="mt-2 flex flex-wrap gap-2">
          {LINKS.map((l) => (
            <a key={l.href} href={l.href} target="_blank" rel="noreferrer" className={buttonVariants({ variant: 'outline', size: 'sm', className: 'mobile:min-h-11' })}>
              {l.label}
              <ExternalLinkIcon aria-hidden="true" />
            </a>
          ))}
        </div>
      </section>
    </div>
  )
}
