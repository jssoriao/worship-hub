import type { LoopItem, PickKind } from '../../lib/loop-context'

interface Props {
  /** the song's sections, to loop one with a tap */
  sections: LoopItem[]
  loop: LoopItem | null
  onLoop: (loop: LoopItem | null) => void
  /** what the page lets you tap to choose a loop (beats in the Chords view, sections in Lyrics and Charts), if anything */
  pickKind?: PickKind
  onPick?: (kind: PickKind) => void
  /** after a choice: the popover or sheet closes */
  onDone: () => void
}

const fmt = (s: number) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`
const row =
  'flex w-full items-center justify-between gap-3 rounded-lg px-3 py-1.5 text-left outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring mobile:min-h-11'

/**
 * The loop's panel (a popover on desktop, a sheet on mobile): the loop playing and Stop, a section to loop with one
 * tap, and Choose on the page for a range (first and last beat or section).
 */
export function LoopPanel({ sections, loop, onLoop, pickKind, onPick, onDone }: Props) {
  const same = (s: LoopItem) => !!loop && Math.abs(loop.a - s.a) < 1e-3 && Math.abs(loop.b - s.b) < 1e-3
  return (
    <div className="space-y-3">
      {loop && (
        <div className="flex items-center justify-between gap-3">
          <p className="min-w-0 truncate text-highlight">{loop.label}</p>
          <button
            type="button"
            onClick={() => (onLoop(null), onDone())}
            className="shrink-0 rounded-full border border-input px-3 py-1 text-sm outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring mobile:min-h-11 mobile:px-4"
          >
            Stop loop
          </button>
        </div>
      )}
      {pickKind && onPick && (
        <button
          type="button"
          onClick={() => (onPick(pickKind), onDone())}
          className="w-full rounded-full bg-brand-gradient px-3 py-1.5 text-sm font-medium text-primary-foreground outline-none focus-visible:ring-2 focus-visible:ring-ring mobile:min-h-11"
        >
          {pickKind === 'beats' ? 'Choose beats' : 'Choose sections'}
        </button>
      )}
      {sections.length > 0 ? (
        <ul aria-label="Sections" className="-mx-1 max-h-64 overflow-y-auto mobile:max-h-[50dvh]">
          {sections.map((s) => (
            <li key={`${s.a}-${s.label}`}>
              <button type="button" aria-pressed={same(s)} onClick={() => (onLoop(s), onDone())} className={`${row} ${same(s) ? 'text-highlight' : ''}`}>
                <span className="min-w-0 truncate">{s.label}</span>
                <span className="shrink-0 text-xs tabular-nums text-muted-foreground">{fmt(s.a)}</span>
              </button>
            </li>
          ))}
        </ul>
      ) : (
        !pickKind && <p className="text-muted-foreground">No sections</p>
      )}
    </div>
  )
}
