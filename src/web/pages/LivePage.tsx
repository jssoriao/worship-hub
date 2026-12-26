import { ChevronLeftIcon, ChevronRightIcon, WifiOffIcon, XIcon } from 'lucide-react'
import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import ChartPages from '../components/ChartPages'
import { useKeepReady, songsOf, type ServiceSong } from '../lib/keep-ready'
import { serviceName } from '../lib/services'
import { getService, type ServiceFull } from '../lib/services-api'
import { useChart } from '../lib/use-chart'
import NotFoundPage from './NotFoundPage'

/** Whether the device has a network right now (it can still be a router with no internet; this only knows the link). */
function useOnline(): boolean {
  const [online, setOnline] = useState(() => navigator.onLine)
  useEffect(() => {
    const on = () => setOnline(true)
    const off = () => setOnline(false)
    window.addEventListener('online', on)
    window.addEventListener('offline', off)
    return () => {
      window.removeEventListener('online', on)
      window.removeEventListener('offline', off)
    }
  }, [])
  return online
}

/** Keeps the screen from going dark while this page is open (where the browser allows it). */
function useAwake() {
  useEffect(() => {
    let lock: WakeLockSentinel | null = null
    let gone = false
    const ask = () => {
      if (gone || document.visibilityState !== 'visible') return
      void navigator.wakeLock?.request('screen').then((l) => (gone ? void l.release() : (lock = l)), () => {})
    }
    ask()
    // the lock is let go when the page is hidden: take it again when it is back
    document.addEventListener('visibilitychange', ask)
    return () => {
      gone = true
      document.removeEventListener('visibilitychange', ask)
      void lock?.release().catch(() => {})
    }
  }, [])
}

const nav = 'grid h-12 min-w-12 shrink-0 place-items-center rounded-xl border border-input px-3 outline-none hover:bg-card focus-visible:ring-2 focus-visible:ring-ring disabled:opacity-30'

/**
 * The live view of a service (/live?service=<id>&n=<song>): the set list's charts, one at a time, filling the screen,
 * in the key the service plays each song in. Nothing plays here. A swipe past the last sheet goes to the next song,
 * and the buttons along the bottom jump to any song at once. Everything it needs is kept on this device whenever the
 * service is open with a network (keep-ready.ts), so it opens with none.
 */
export default function LivePage() {
  const [params, setParams] = useSearchParams()
  const serviceId = params.get('service') ?? ''
  const [service, setService] = useState<ServiceFull | null>(null)
  const [state, setState] = useState<'loading' | 'missing' | 'failed'>('loading')
  const online = useOnline()
  useAwake()
  useEffect(() => {
    if (!serviceId) return
    let live = true
    setState('loading')
    getService(serviceId).then(
      (r) => live && setService(r.service),
      (e: unknown) => live && setState((e as { status?: number })?.status === 404 ? 'missing' : 'failed'),
    )
    return () => {
      live = false
    }
  }, [serviceId])
  const ready = useKeepReady(service && service.id === serviceId ? service : null)
  const songs = useMemo(() => (service && service.id === serviceId ? songsOf(service) : []), [service, serviceId])
  const asked = Number(params.get('n'))
  const at = Math.min(Math.max(Number.isInteger(asked) ? asked : 0, 0), Math.max(0, songs.length - 1))
  const go = (n: number) => {
    const to = Math.min(Math.max(n, 0), songs.length - 1)
    if (to === at) return
    setParams({ service: serviceId, n: String(to) }, { replace: true })
  }
  const song: ServiceSong | undefined = songs[at]
  const { chart, loading, error } = useChart(song?.songId ?? null, song?.title ?? '')
  // the chip of the song on screen stays in view
  const strip = useRef<HTMLDivElement>(null)
  useEffect(() => {
    strip.current?.querySelector<HTMLElement>('[aria-current=true]')?.scrollIntoView({ inline: 'center', block: 'nearest', behavior: 'auto' })
  }, [at, songs.length])
  if (!serviceId || state === 'missing') return <NotFoundPage />
  const ok = service && service.id === serviceId
  const key = song ? song.key.trim() || song.songKey : null
  let body
  if (!ok) {
    body =
      state === 'failed' ? (
        <p role="alert" className="m-auto max-w-sm p-6 text-center text-muted-foreground">
          This service is not saved on this device. Open it once with a network, then it works here with none.
        </p>
      ) : (
        <p role="status" className="m-auto text-muted-foreground">
          Loading…
        </p>
      )
  } else if (!song) {
    body = <p className="m-auto p-6 text-center text-muted-foreground">No songs in this service.</p>
  } else if (loading) {
    body = (
      <p role="status" className="m-auto text-muted-foreground">
        Loading the chart…
      </p>
    )
  } else if (error) {
    body = (
      <p role="alert" className="m-auto max-w-sm p-6 text-center text-muted-foreground">
        {online ? `Could not load this chart (${error}).` : 'This chart is not saved on this device. Open the service once with a network to save it.'}
      </p>
    )
  } else if (!chart) {
    body = <p className="m-auto p-6 text-center text-muted-foreground">No chart for this song yet.</p>
  } else {
    body = (
      <ChartPages
        // a new song starts its own view (and its key for this service)
        key={`${song.songId}:${song.key}`}
        chart={chart}
        songId={song.songId}
        title={song.title}
        fallbackKey={song.songKey ?? undefined}
        serviceKey={song.key.trim() || undefined}
        active={-1}
        hasCues={false}
        follow={false}
        onFollow={() => {}}
        playing={false}
        live={{ hasPrev: at > 0, hasNext: at < songs.length - 1, onPrev: () => go(at - 1), onNext: () => go(at + 1) }}
      />
    )
  }
  return (
    <div className="fixed inset-0 z-40 flex flex-col bg-background pt-2 pb-[max(0.5rem,env(safe-area-inset-bottom))] pl-[max(0.75rem,env(safe-area-inset-left))] pr-[max(0.75rem,env(safe-area-inset-right))]">
      <header className="flex items-center gap-3 pb-2">
        <Link to={ok ? `/services/${service.id}` : '/services'} aria-label="Leave live view" className={nav}>
          <XIcon aria-hidden="true" className="size-5" />
        </Link>
        <div className="min-w-0 flex-1">
          <p className="truncate text-base font-semibold">{song ? song.title : ok ? serviceName(service) : 'Live'}</p>
          <p className="truncate text-xs text-muted-foreground">
            {ok && `${serviceName(service)}${songs.length > 0 ? ` · ${at + 1} of ${songs.length}` : ''}`}
            {key ? ` · ${key}` : ''}
          </p>
        </div>
        {!online && (
          <span className="flex items-center gap-1 rounded-full border border-input px-2.5 py-1 text-xs text-muted-foreground">
            <WifiOffIcon aria-hidden="true" className="size-3.5" /> Offline
          </span>
        )}
        {ready && ready.total > 0 && ready.saved < ready.total && (
          <span role="status" className="rounded-full border border-amber-400/60 px-2.5 py-1 text-xs text-amber-200">
            {ready.saved} of {ready.total} saved offline
          </span>
        )}
      </header>
      <div className="flex min-h-0 flex-1 flex-col">{body}</div>
      {songs.length > 1 && (
        <nav aria-label="Songs of the service" className="flex items-center gap-2 pt-2">
          <button type="button" aria-label="Previous song" disabled={at === 0} onClick={() => go(at - 1)} className={nav}>
            <ChevronLeftIcon aria-hidden="true" className="size-6" />
          </button>
          <div ref={strip} className="flex min-w-0 flex-1 gap-2 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
            {songs.map((s, i) => (
              <button
                key={`${s.itemId}`}
                type="button"
                aria-current={i === at ? 'true' : undefined}
                aria-label={`Song ${i + 1}: ${s.title}`}
                onClick={() => go(i)}
                className={`h-12 min-w-12 shrink-0 rounded-xl border px-3 text-sm font-semibold outline-none focus-visible:ring-2 focus-visible:ring-ring ${i === at ? 'bg-brand-gradient border-transparent text-primary-foreground' : 'border-input text-secondary-foreground hover:bg-card'}`}
              >
                {i + 1}
                {/* room for the name on wide screens only */}
                <span className="ml-2 hidden max-w-40 truncate align-bottom font-normal lg:inline-block">{s.title}</span>
              </button>
            ))}
          </div>
          <button type="button" aria-label="Next song" disabled={at >= songs.length - 1} onClick={() => go(at + 1)} className={nav}>
            <ChevronRightIcon aria-hidden="true" className="size-6" />
          </button>
        </nav>
      )}
    </div>
  )
}
