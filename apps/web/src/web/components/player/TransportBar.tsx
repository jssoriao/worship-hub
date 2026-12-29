import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Popover } from '../Popover'
import { useChurch } from '../../lib/church-context'
import { practiceLink, useNowPlaying } from '../../lib/now-playing-context'
import { Hint } from '../Hint'
import { useIsMobileLayout } from '../../lib/layout-context'
import { MobileTransport, type MobileParts } from './MobileTransport'
import { useSeekDrag } from './use-seek-drag'
import { useLoop } from '../../lib/loop-context'

export type PlayerView = 'stems' | 'lyrics' | 'chords' | 'shapes'

const VIEWS: [PlayerView, string][] = [
  ['stems', 'Stems'],
  ['lyrics', 'Lyrics'],
  ['chords', 'Chords'],
  ['shapes', 'Shapes'],
]

const fmt = (s: number) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`

interface Props {
  title: string
  /** key, tempo, metre, stems and what is happening (buffering, downloading) */
  facts: string
  playing: boolean
  buffering: boolean
  position: number
  duration: number
  onToggle: () => void
  onSeek: (seconds: number) => void
  /** stop and go back to the start */
  onStop: () => void
  /** play the song again from the start when it ends */
  loop: boolean
  onLoop: (loop: boolean) => void
  /** master volume, 0..1 */
  volume: number
  onVolume: (volume: number) => void
  /** "Bar 12 of 170", when the song has beats */
  bar?: string
  /** the views, when the song has been analysed */
  view?: PlayerView
  onView?: (v: PlayerView) => void
  /** the right-hand controls: tempo and key, the click, settings, edit */
  tools?: ReactNode
  /** false on other pages: the views are hidden and the title leads back to Practice */
  onPracticePage?: boolean
  /** mobile layout only: the slim bar (the song and play) instead of the controls (see MobileTransport) */
  slim?: boolean
  /** what the mobile layout shows in sheets instead of the popovers in `tools` */
  mobile?: MobileParts
}

const SKIP = 5

/**
 * The compact play bar, drawn into the dock at the bottom of the app (App.tsx): the song on the
 * left, playback in the middle, tools on the right, and on Practice the views floating just above
 * it. It stays on every page while a song is open. On phones it takes two rows.
 */
export function TransportBar(props: Props) {
  return useIsMobileLayout() ? <MobileTransport {...props} /> : <DesktopTransport {...props} />
}

function DesktopTransport(props: Props) {
  const { title, facts, playing, buffering, position, duration, onToggle, onSeek, onStop, loop, onLoop, volume, onVolume, bar, view, onView, tools, onPracticePage = true } = props
  const now = useNowPlaying()
  const church = useChurch()
  // while the seek bar is dragged it shows where you are going, and seeks when you let go
  const seekDrag = useSeekDrag(position, onSeek)
  const shownPos = seekDrag.shown
  // while a loop is chosen, its prompt (App.tsx) takes the place of the views
  const picking = useLoop().picking !== null
  const iconBase = 'relative flex size-9 items-center justify-center rounded-full outline-none focus-visible:ring-2 focus-visible:ring-ring'
  const iconBtn = `${iconBase} text-secondary-foreground hover:bg-accent hover:text-accent-foreground`

  return (
    <div className="relative">
      {onPracticePage && view && onView && !picking && (
        // floats over the page just above the bar, taking no room of its own
        <nav aria-label="Views" className="pointer-events-none absolute inset-x-0 bottom-full mb-3 flex justify-center">
          <div className="surface-glass pointer-events-auto flex items-center gap-1 rounded-full border p-1">
            {VIEWS.map(([v, label]) => (
              <button
                key={v}
                type="button"
                aria-pressed={view === v}
                onClick={() => onView(v)}
                className={`rounded-full px-3 py-1.5 text-sm font-medium outline-none focus-visible:ring-2 focus-visible:ring-ring sm:px-4 ${view === v ? 'bg-brand-gradient text-primary-foreground' : 'text-secondary-foreground hover:bg-accent'}`}
              >
                {label}
              </button>
            ))}
          </div>
        </nav>
      )}

      <div role="region" aria-label="Playback" className="surface-glass relative rounded-none border-x-0 border-b-0 border-t">
        {/* the seek line along the top edge; a taller invisible slider on it takes the drags and arrow keys. On a touch
            screen the area a finger hits is taller and a handle shows where the song is, larger while it is dragged */}
        <div className="group absolute inset-x-0 -top-1.5 h-3 focus-within:[&>div]:h-1 pointer-coarse:-top-4 pointer-coarse:h-8">
          <div aria-hidden="true" className="absolute inset-x-0 top-1.5 h-0.5 bg-foreground/20 transition-[height] group-hover:h-1 pointer-coarse:top-4 pointer-coarse:h-1">
            <div className="bg-brand-gradient h-full" style={{ width: `${duration > 0 ? (Math.min(shownPos, duration) / duration) * 100 : 0}%` }} />
          </div>
          <span
            aria-hidden="true"
            className={`pointer-events-none absolute top-[18px] hidden -translate-x-1/2 -translate-y-1/2 rounded-full bg-foreground shadow-[0_0_0_1px_var(--thumb-edge)] transition-[width,height] motion-reduce:transition-none pointer-coarse:block ${seekDrag.props['data-dragging'] === '' ? 'size-8' : 'size-5'}`}
            style={{ left: `${duration > 0 ? (Math.min(shownPos, duration) / duration) * 100 : 0}%` }}
          />
          <input
            type="range"
            min={0}
            max={Math.max(duration, 0.1)}
            step={0.1}
            value={Math.min(shownPos, duration)}
            aria-label="Position"
            aria-valuetext={`${fmt(shownPos)} of ${fmt(duration)}`}
            {...seekDrag.props}
            className="absolute inset-0 w-full cursor-pointer touch-none opacity-0"
          />
        </div>
        {/* one row (song, play buttons, tools) when the bar is wide enough for all three, else the play buttons go on a
            second row. It follows the bar's own width (an open sidebar narrows it), not the window's. The tools'
            column is never narrower than its buttons, so the song title gives way first. */}
        <div className="@container">
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1 px-3 py-2.5 @min-[44rem]:grid @min-[44rem]:grid-cols-[minmax(0,1fr)_auto_minmax(max-content,1fr)] @min-[44rem]:px-4">
          {/* the song */}
          <div className="order-1 min-w-0 flex-1">
            {onPracticePage ? (
              <Hint text={title}>
                <p className="truncate text-sm font-medium text-foreground">
                  {title}
                </p>
              </Hint>
            ) : (
              <Hint text={`Open ${title} in Practice`}>
                <Link to={practiceLink(now, church.id)} className="block truncate rounded-sm text-sm font-medium text-foreground outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring">
                  {title}
                </Link>
              </Hint>
            )}
            <Hint text={facts}>
              <p className="truncate text-xs text-muted-foreground">
                {facts}
              </p>
            </Hint>
          </div>

          {/* playback */}
          <div className="order-3 flex w-full flex-col items-center @min-[44rem]:order-2 @min-[44rem]:w-auto">
            <div className="flex items-center gap-1 sm:gap-2">
              <Popover
                label={`Volume ${Math.round(volume * 100)}%`}
                title="Volume"
                align="center"
                className="size-9 rounded-full px-0"
                button={<VolumeIcon level={volume} />}
              >
                <label className="flex items-center gap-3 text-muted-foreground">
                  <span className="sr-only">Volume</span>
                  <input type="range" min={0} max={1} step={0.01} value={volume} onChange={(e) => onVolume(Number(e.target.value))} className="w-full accent-primary" />
                  <span className="w-9 text-right text-xs tabular-nums text-muted-foreground">{Math.round(volume * 100)}%</span>
                </label>
              </Popover>
              <Hint text={`Back ${SKIP} seconds`}>
                <button type="button" aria-label={`Back ${SKIP} seconds`} onClick={() => onSeek(Math.max(0, position - SKIP))} className={iconBtn}>
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="currentColor">
                    <path d="M9 5v10L2 10zM17 5v10l-7-5z" />
                  </svg>
                </button>
              </Hint>
              <Hint text="Stop and go back to the start">
                <button type="button" aria-label="Stop" onClick={onStop} className={iconBtn}>
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="size-3.5" fill="currentColor">
                    <rect x="4" y="4" width="12" height="12" rx="2" />
                  </svg>
                </button>
              </Hint>
              <button
                type="button"
                aria-label={playing ? 'Pause' : 'Play'}
                onClick={onToggle}
                className="bg-brand-gradient flex size-10 items-center justify-center rounded-full text-primary-foreground shadow-[0_6px_18px_-6px_var(--brand)] outline-none hover:brightness-110 focus-visible:ring-2 focus-visible:ring-ring"
              >
                {playing && buffering ? (
                  <span aria-hidden="true" className="size-4 animate-spin rounded-full border-2 border-foreground/30 border-t-foreground" />
                ) : playing ? (
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="currentColor">
                    <path d="M5 4h3.5v12H5zM11.5 4H15v12h-3.5z" />
                  </svg>
                ) : (
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="ml-0.5 size-4" fill="currentColor">
                    <path d="M5 3.5v13l11-6.5z" />
                  </svg>
                )}
              </button>
              <Hint text={`Forward ${SKIP} seconds`}>
                <button type="button" aria-label={`Forward ${SKIP} seconds`} onClick={() => onSeek(Math.min(duration, position + SKIP))} className={iconBtn}>
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="currentColor">
                    <path d="M11 5v10l7-5zM3 5v10l7-5z" />
                  </svg>
                </button>
              </Hint>
              <Hint text={loop ? 'Repeat: on' : 'Repeat: off'}>
                <button
                  type="button"
                  aria-label="Repeat the song"
                  aria-pressed={loop}
                  onClick={() => onLoop(!loop)}
                  // on: tinted and with a dot under it, so it reads as switched on at a glance
                  className={loop ? `${iconBase} bg-primary/20 text-highlight hover:bg-primary/30` : iconBtn}
                >
                  <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">
                    <path d="M4 9V8a3 3 0 0 1 3-3h9M13.5 2.5 16 5l-2.5 2.5M16 11v1a3 3 0 0 1-3 3H4M6.5 17.5 4 15l2.5-2.5" />
                  </svg>
                  {loop && <span aria-hidden="true" className="absolute bottom-0.5 size-1 rounded-full bg-current" />}
                </button>
              </Hint>
            </div>
            <p className="mt-1.5 text-[11px] tabular-nums text-muted-foreground">
              <span className="font-mono">
                {fmt(shownPos)} / {fmt(duration)}
              </span>
              {bar && <span className="hidden sm:inline"> · {bar}</span>}
            </p>
          </div>

          {/* tools */}
          <div className="order-2 flex shrink-0 items-center justify-end gap-1 @min-[44rem]:order-3">{tools}</div>
        </div>
        </div>
      </div>
    </div>
  )
}

/** A speaker with as many waves as it is loud (a cross when it is silent). */
function VolumeIcon({ level }: { level: number }) {
  return (
    <svg aria-hidden="true" viewBox="0 0 20 20" className="size-5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
      <path d="M3 8v4h3l4 3.5v-11L6 8z" fill="currentColor" stroke="none" />
      {level === 0 ? (
        <path d="M13 8l4 4M17 8l-4 4" />
      ) : (
        <>
          <path d="M13 8a3 3 0 0 1 0 4" />
          {level > 0.5 && <path d="M15 5.5a6.5 6.5 0 0 1 0 9" />}
        </>
      )}
    </svg>
  )
}
