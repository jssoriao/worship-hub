import { ArrowRightIcon, RadioIcon } from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router'
import { buttonVariants } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import { practicePath, serviceKeyShift } from '../../lib/address'
import { useChurch } from '../../lib/church-context'
import { readyLabel, useKeepReady } from '../../lib/keep-ready'
import { saveNextService, savedNextService } from '../../lib/next-service-cache'
import { formatDate, formatTime, serviceName, today, whenLabel } from '../../lib/services'
import { getNextService, type ServiceFull } from '../../lib/services-api'

/**
 * The church's next service, for the top of Home: when it is, its setlist in order (each song one tap from
 * Practice, in the key the service asks for), and quick links to the service and to its songs. Today counts as
 * upcoming. One request (services/next); the copy saved by the last visit shows meanwhile (next-service-cache.ts).
 * Nothing is shown when there is no upcoming service (or it cannot be loaded): the page simply has no card.
 */
export function UpcomingService() {
  const church = useChurch()
  // what this visit loaded, tied to the church it was loaded for; until then the copy saved by the last visit
  const [loaded, setLoaded] = useState<{ church: string; service: ServiceFull | null } | undefined>(undefined)
  const saved = useMemo(() => savedNextService(church.id, today()), [church.id])
  useEffect(() => {
    let live = true
    getNextService(church.id, today())
      .then(({ service }) => {
        if (!live) return
        saveNextService(church.id, service)
        setLoaded({ church: church.id, service })
      })
      // offline or failing: keep the saved copy if there is one, else no card
      .catch(() => live && setLoaded((now) => (now?.church === church.id ? now : { church: church.id, service: savedNextService(church.id, today()) ?? null })))
    return () => {
      live = false
    }
  }, [church.id])
  const service = loaded && loaded.church === church.id ? loaded.service : saved
  // the songs' charts are kept on this device, so the live view opens with no network
  const ready = useKeepReady(service ?? null)
  if (service === undefined) return <Skeleton aria-hidden="true" className="h-40 rounded-2xl" />
  if (!service) return null
  const now = today()
  // assignments are listed apart from the order; songs and plain lines are numbered, headers are not
  const order = service.items.filter((item) => item.kind !== 'assignment')
  const assignments = service.items.filter((item) => item.kind === 'assignment')
  const numbers = order.map((item, i) => (item.kind !== 'header' ? order.slice(0, i + 1).filter((l) => l.kind !== 'header').length : 0))
  return (
    <Card className="gap-4 border-highlight/30 p-5 sm:p-6">
      <div className="flex flex-wrap items-start gap-x-4 gap-y-3">
        <div className="min-w-0 flex-1">
          <p className="text-xs font-medium tracking-wide text-highlight uppercase mobile:text-sm">Next service · {whenLabel(service.date, now)}</p>
          <h2 className="mt-1 truncate text-xl font-semibold tracking-tight mobile:text-2xl">{serviceName(service)}</h2>
          <p className="text-sm text-muted-foreground mobile:text-base">
            {formatDate(service.date)}
            {service.time ? ` · ${formatTime(service.time)}` : ''}
            {readyLabel(ready) && ` · ${readyLabel(ready)}`}
          </p>
        </div>
        <div className="flex w-full gap-2 sm:w-auto">
          <Link to={`/live?service=${encodeURIComponent(service.id)}`} className={`${buttonVariants()} mobile:h-11 mobile:flex-1`}>
            <RadioIcon aria-hidden="true" />
            Go live
          </Link>
          <Link to={`/services/${service.id}`} className={`${buttonVariants({ variant: 'outline' })} mobile:h-11 mobile:flex-1`}>
            Service
            <ArrowRightIcon aria-hidden="true" />
          </Link>
          <Link to={`/services/${service.id}?tab=songs`} className={`${buttonVariants({ variant: 'outline' })} mobile:h-11 mobile:flex-1`}>
            Setlist
          </Link>
        </div>
      </div>
      {order.length === 0 ? (
        <p className="text-sm text-muted-foreground">No setlist yet.</p>
      ) : (
        <ol className="divide-y divide-border/60 border-t border-border/60">
          {order.map((item, i) => {
            if (item.kind === 'header') {
              return (
                <li key={item.id} className="pt-3 pb-1 text-xs font-medium tracking-wide text-muted-foreground uppercase mobile:text-sm">
                  {item.title}
                </li>
              )
            }
            const key = item.key || item.songKey
            const row = (
              <>
                <span className="w-5 shrink-0 text-xs text-muted-foreground tabular-nums mobile:text-sm">{numbers[i]}</span>
                <span className="min-w-0 flex-1 truncate text-sm mobile:text-base">{item.title}</span>
                {key && <span className="shrink-0 rounded-full border border-input px-2 py-0.5 text-xs mobile:text-sm">{key}</span>}
              </>
            )
            const className = 'flex min-h-9 items-center gap-3 py-1 mobile:min-h-12'
            return (
              <li key={item.id}>
                {item.kind === 'song' && item.songId && !item.archived ? (
                  <Link to={practicePath(item.songId, serviceKeyShift(item.songKey, item.key))} className={`${className} rounded-md outline-none hover:bg-accent/40 focus-visible:ring-2 focus-visible:ring-ring`}>
                    {row}
                  </Link>
                ) : (
                  <div className={`${className} text-muted-foreground`}>{row}</div>
                )}
              </li>
            )
          })}
        </ol>
      )}
      {assignments.length > 0 && (
        <div>
          <p className="text-xs font-medium tracking-wide text-muted-foreground uppercase mobile:text-sm">Assignments</p>
          <ul className="mt-1 divide-y divide-border/60">
            {assignments.map((item) => (
              <li key={item.id} className="flex min-h-9 items-baseline gap-3 py-1 text-sm mobile:min-h-12 mobile:items-center mobile:text-base">
                <span className="w-32 shrink-0 truncate text-muted-foreground">{item.title}</span>
                <span className="min-w-0 flex-1">{item.people.length > 0 ? item.people.map((p) => p.name).join(', ') : <span className="text-muted-foreground">Nobody yet</span>}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </Card>
  )
}
