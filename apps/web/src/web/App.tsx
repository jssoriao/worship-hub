import { useEffect, useMemo, useRef, useState, type PointerEvent } from 'react'
import { ChevronDownIcon, ChevronUpIcon } from 'lucide-react'
import { Route, Routes, useLocation } from 'react-router'
import { SidebarInset, SidebarProvider, useSidebar } from '@/components/ui/sidebar'
import { AppSidebar } from './components/AppSidebar'
import { useChurch } from './lib/church-context'
import { HeaderSlotContext } from './lib/header-slot'
import { PAGES, pageShown } from './lib/pages'
import { usePlatformAdmin } from './lib/platform'
import { useNowPlaying } from './lib/now-playing-context'
import { ChartFullContext, PlayerSlotContext } from './lib/player-slot'
import { useLoop } from './lib/loop-context'
import { LoopProvider } from './lib/loop-provider'
import ArrangePage from './pages/ArrangePage'
import ChartsPage from './pages/ChartsPage'
import HealthPage from './pages/HealthPage'
import LivePage from './pages/LivePage'
import HomePage from './pages/HomePage'
import MembersPage from './pages/MembersPage'
import MidiPage from './pages/MidiPage'
import NotFoundPage from './pages/NotFoundPage'
import PracticePage from './pages/PracticePage'
import ServicePage from './pages/ServicePage'
import ServicesPage from './pages/ServicesPage'
import SongsAdminPage from './pages/SongsAdminPage'

/** While a loop is being chosen on the page: what to tap next, and Cancel (Esc too). It sits just above the play bar. */
function LoopPickBar() {
  const { picking, anchor, cancelPicking } = useLoop()
  useEffect(() => {
    if (!picking) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') cancelPicking()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [picking, cancelPicking])
  if (!picking) return null
  const what = picking === 'beats' ? 'beat' : 'section'
  return (
    <div className="flex justify-center px-3 pb-2">
      <div role="status" className="surface-glass flex items-center gap-3 rounded-full border border-highlight/50 py-1 pr-1 pl-4 text-sm shadow-lg">
        <span>{anchor ? `Tap the last ${what}` : `Tap the first ${what}`}</span>
        <button type="button" onClick={cancelPicking} className="rounded-full border border-input px-3 py-1 outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring mobile:min-h-11 mobile:px-4">
          Cancel
        </button>
      </div>
    </div>
  )
}

/** a drag this far up or down on the handle shows or hides the play bar */
const SWIPE_PX = 24

/**
 * The bottom dock for the play bar: from the sidebar's edge to the right edge of the window. Over a full-screen chart
 * it spans the whole width, hidden, under a handle that shows and hides it (a tap, or a swipe up or down).
 */
function PlayerDock({ onSlot, overChart, songOpen }: { onSlot: (el: HTMLElement | null) => void; overChart: boolean; songOpen: boolean }) {
  const { state, isMobile } = useSidebar()
  const [shown, setShown] = useState(false)
  const swipe = useRef<{ y: number; done: boolean } | null>(null)
  // each full screen starts with the bar out of the way
  const [wasOver, setWasOver] = useState(overChart)
  if (wasOver !== overChart) {
    setWasOver(overChart)
    setShown(false)
  }
  const handle = overChart && songOpen
  const left = handle || isMobile ? '0px' : state === 'expanded' ? 'var(--sidebar-width)' : 'var(--sidebar-width-icon)'
  const down = (e: PointerEvent) => {
    swipe.current = { y: e.clientY, done: false }
  }
  const move = (e: PointerEvent) => {
    const s = swipe.current
    if (!s || s.done) return
    const dy = e.clientY - s.y
    if (Math.abs(dy) < SWIPE_PX) return
    s.done = true
    setShown(dy < 0)
  }
  // a tap toggles on its click (so the click cannot land on a play button that shows up under the finger); after a
  // swipe, which has already chosen, the click that follows is skipped
  const swiped = useRef(false)
  const up = () => {
    swiped.current = !!swipe.current?.done
    swipe.current = null
  }
  return (
    <div data-player-dock="" className={`fixed right-0 bottom-0 transition-[left] duration-200 ease-linear ${handle ? 'z-50' : 'z-20'}`} style={{ left }}>
      {handle && (
        <div className={`flex justify-center ${shown ? 'pb-1' : 'pb-safe'}`}>
          <button
            type="button"
            aria-label={shown ? 'Hide the play bar' : 'Show the play bar'}
            aria-expanded={shown}
            onPointerDown={down}
            onPointerMove={move}
            onPointerUp={up}
            onPointerCancel={() => (swipe.current = null)}
            onClick={() => {
              if (!swiped.current) setShown((v) => !v)
              swiped.current = false
            }}
            className="surface-glass grid h-11 w-20 touch-none place-items-center rounded-full border text-secondary-foreground outline-none focus-visible:ring-2 focus-visible:ring-ring"
          >
            {shown ? <ChevronDownIcon aria-hidden="true" className="size-5" /> : <ChevronUpIcon aria-hidden="true" className="size-5" />}
          </button>
        </div>
      )}
      {!(handle && !shown) && <LoopPickBar />}
      <div ref={onSlot} hidden={handle && !shown} />
    </div>
  )
}

/**
 * The shell: the sidebar, the page for the address, and the play bar docked at the bottom.
 *
 * Practice is the one page that is never unmounted. It stays in the page, hidden, while another
 * page shows, so a song keeps playing (with its mix) while you read a chart; its play bar is drawn
 * into the dock, so it stays in reach on every page. Everything else is mounted only while shown.
 */
export default function App() {
  const { pathname } = useLocation()
  const church = useChurch()
  const mayManage = church.can({ member: ['create'] })
  const platformAdmin = usePlatformAdmin()
  const onPractice = pathname === '/practice' || pathname.startsWith('/practice/')
  const main = useRef<HTMLElement>(null)
  const shownPath = useRef<string | null>(null)
  const [slot, setSlot] = useState<HTMLElement | null>(null)
  const [headerSlot, setHeaderSlot] = useState<HTMLElement | null>(null)
  const [chartFull, setChartFull] = useState(false)
  const headerFor = useMemo(() => ({ shown: { el: headerSlot, shown: true }, practice: { el: headerSlot, shown: onPractice } }), [headerSlot, onPractice])
  const now = useNowPlaying()
  useEffect(() => {
    const name = PAGES.find((p) => (p.to === pathname || (p.to !== '/' && pathname.startsWith(`${p.to}/`))) && pageShown(p, { mayManage, role: church.role, platformAdmin }))?.label ?? (onPractice ? 'Practice' : pathname === '/live' ? 'Live' : 'Not found')
    document.title = pathname === '/' ? 'Worship Hub' : `${name} · Worship Hub`
    // Moving to another page starts it at the top and moves a screen reader to it (a link click
    // would otherwise leave focus on a link that is no longer on screen). Opening the app on a
    // page is not a move.
    const moved = shownPath.current !== null && shownPath.current !== pathname
    shownPath.current = pathname
    if (!moved) return
    window.scrollTo(0, 0)
    main.current?.focus({ preventScroll: true })
  }, [pathname, onPractice, mayManage, church.role, platformAdmin])
  return (
    <PlayerSlotContext.Provider value={slot}>
      <ChartFullContext.Provider value={setChartFull}>
      <LoopProvider>
      <SidebarProvider defaultOpen={!/(?:^|; )sidebar_state=false/.test(document.cookie)}>
        <a
          href="#main"
          className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-md focus:bg-primary focus:px-3 focus:py-2 focus:text-sm focus:text-primary-foreground"
        >
          Skip to content
        </a>
        <AppSidebar />
        {/* room for the dock when a song is open (Practice makes its own) */}
        <SidebarInset id="main" ref={main} tabIndex={-1} className={`min-w-0 bg-transparent outline-none ${now.title && !onPractice ? 'pb-28 md:pb-20' : ''}`}>
          <div ref={setHeaderSlot} className="px-4 pt-3 md:px-6" />
          <HeaderSlotContext.Provider value={headerFor.practice}>
            <div hidden={!onPractice}>
              <PracticePage />
            </div>
          </HeaderSlotContext.Provider>
          {/* a plain block, so pages centred with mx-auto keep their full width (the inset is a flex column) */}
          <HeaderSlotContext.Provider value={headerFor.shown}>
          <div>
          <Routes>
            <Route path="/" element={<HomePage />} />
            <Route path="/charts" element={<ChartsPage />} />
            {/* the set list's charts filling the screen (covers the sidebar and the play bar) */}
            <Route path="/live" element={<LivePage />} />
            {/* owners only for now: it is not ready for everyone (the link is hidden too, pages.ts) */}
            <Route path="/arrange" element={church.role === 'owner' ? <ArrangePage /> : <NotFoundPage />} />
            <Route path="/midi" element={<MidiPage />} />
            <Route path="/services" element={<ServicesPage />} />
            <Route path="/services/:serviceId" element={<ServicePage />} />
            <Route path="/members" element={<MembersPage />} />
            {/* the platform admin only (the link is hidden too, pages.ts); the Worker checks it on every call */}
            <Route path="/platform/health" element={platformAdmin ? <HealthPage /> : <NotFoundPage />} />
            <Route path="/manage-songs" element={church.can({ song: ['archive'] }) ? <SongsAdminPage /> : <NotFoundPage />} />
            {/* shown by the PracticePage above */}
            <Route path="/practice/*" element={null} />
            <Route path="*" element={<NotFoundPage />} />
          </Routes>
          </div>
          </HeaderSlotContext.Provider>
        </SidebarInset>
        <PlayerDock onSlot={setSlot} overChart={chartFull} songOpen={!!now.title} />
      </SidebarProvider>
      </LoopProvider>
      </ChartFullContext.Provider>
    </PlayerSlotContext.Provider>
  )
}
