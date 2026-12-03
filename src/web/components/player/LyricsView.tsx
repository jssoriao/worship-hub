import { useEffect, useMemo, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { CopyFrom } from './CopyFrom'
import { EditPopover } from './EditPopover'
import { indexAt, type ChordLevel, type SongAnalysis } from '../../lib/analysis'
import { buildRows, segmentsOf, stepPlace, type Token } from '../../lib/lyric-rows'
import { sectionLines } from '../../lib/analysis-edit'
import { inLoop, sectionItems, type LoopItem } from '../../lib/loop-context'

interface Props {
  analysis: SongAnalysis
  level: ChordLevel
  position: number
  onSeek: (t: number) => void
  /** keep the line being sung in view */
  follow: boolean
  /** edit mode: tap a line to change its words */
  editing?: boolean
  onLine?: (index: number, text: string) => void
  onDeleteLine?: (index: number) => void
  onJoinLine?: (index: number) => void
  /** the line's words are right as they are (clears its doubts) */
  onApproveLine?: (index: number) => void
  /** play from a moment of the song until `end`, to hear a line */
  onListen?: (t: number, end: number) => void
  /** copy the lyrics of section `from` onto section `to` (indexes in the analysis' sections) */
  onCopyLyrics?: (from: number, to: number) => void
  /** open Tap on the words of line `index` (edit mode) */
  onTapWords?: (index: number) => void
  /** with no lyrics yet: start edit mode from the empty page (editors only) */
  onStartEdit?: () => void
  /** edit mode: put the chord starting at `t` over letter `c` of word `w` of line `index` (its timing stays) */
  onPlaceChord?: (index: number, t: number, w: number, c: number) => void
  /** edit mode: the chord starting at `t` (every chord of the line when undefined) goes back to its timing */
  onUnplaceChord?: (index: number, t?: number) => void
  /** the loop playing (its sections are marked) */
  loop?: LoopItem | null
  /** choosing a loop: the section headings become buttons that pick; `anchor` is the first one picked */
  picking?: boolean
  anchor?: LoopItem | null
  onPick?: (section: LoopItem) => void
  /** the end of the song (where the last section ends) */
  end?: number
}

/** Chords over the lyrics, by section; the line being sung is bright and its words light up as they are sung. */
export function LyricsView({ analysis, level, position, onSeek, follow, editing = false, onLine, onDeleteLine, onJoinLine, onApproveLine, onListen, onCopyLyrics, onTapWords, onStartEdit, onPlaceChord, onUnplaceChord, loop = null, picking = false, anchor = null, onPick, end = 0 }: Props) {
  const [open, setOpen] = useState<number | null>(null)
  // moving the chords of one line (edit mode): the line, and the chord picked (by its start time) to go to a letter
  const [moving, setMoving] = useState<{ line: number; t: number | null } | null>(null)
  // a chord dragged with a mouse: the letter under the pointer
  const [hover, setHover] = useState<{ w: number; c: number } | null>(null)
  const drag = useRef<{ t: number; moved: boolean } | null>(null)
  const dragged = useRef(false)
  if (!editing && moving) setMoving(null)
  useEffect(() => {
    if (!moving) return
    // Esc ends moving first (before Practice's Esc, which listens later in the bubble phase)
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      setMoving((m) => (m && m.t !== null ? { ...m, t: null } : null))
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [moving])
  // the section whose heading was tapped (edit mode), as an index in analysis.sections
  const [openSection, setOpenSection] = useState<number | null>(null)
  const rows = useMemo(() => buildRows(analysis, level), [analysis, level])
  const loopItems = useMemo(() => sectionItems(analysis.sections, end), [analysis.sections, end])
  // checking the lines the speech-to-text was unsure of, one after another: `cursor` is the first line still to look at
  const doubtful = useMemo(() => rows.flatMap((r) => (r.kind === 'line' && r.tokens.some((tk) => tk.doubt) ? [r.index] : [])), [rows])
  const [reviewing, setReviewing] = useState(false)
  const [cursor, setCursor] = useState(0)
  const reviewLine = editing && reviewing ? (doubtful.find((i) => i >= cursor) ?? null) : null
  // the end of the list: everything checked, or only the lines that were skipped are left
  const atEnd = editing && reviewing && reviewLine === null
  const allChecked = atEnd && doubtful.length === 0
  const lines = useMemo(() => rows.flatMap((r, i) => (r.kind === 'line' ? [{ i, t: r.t }] : [])), [rows])
  const at = indexAt(lines, position)
  const activeRow = at >= 0 ? lines[at].i : -1
  const rowRefs = useRef<(HTMLElement | null)[]>([])

  // checking: bring the line being checked into view
  useEffect(() => {
    if (reviewLine === null) return
    const row = rows.findIndex((r) => r.kind === 'line' && r.index === reviewLine)
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    rowRefs.current[row]?.scrollIntoView({ block: 'center', behavior: reduce ? 'auto' : 'smooth' })
  }, [reviewLine, rows])

  // moving a line's chords: bring it to the middle of the screen, clear of the play bar and its floating buttons
  const movingLine = moving?.line ?? null
  useEffect(() => {
    if (movingLine === null) return
    const row = rows.findIndex((r) => r.kind === 'line' && r.index === movingLine)
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    rowRefs.current[row]?.scrollIntoView({ block: 'center', behavior: reduce ? 'auto' : 'smooth' })
  }, [movingLine, rows])
  useEffect(() => {
    if (!follow || activeRow < 0) return
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    rowRefs.current[activeRow]?.scrollIntoView({ block: 'center', behavior: reduce ? 'auto' : 'smooth' })
  }, [activeRow, follow])

  if (analysis.lines.length === 0)
    return editing ? (
      <p className="mx-auto mt-3 max-w-4xl pb-32 text-center text-sm text-muted-foreground">No lyrics yet. Add line or All lyrics, above.</p>
    ) : (
      <div className="mt-6 flex flex-col items-center gap-3">
        <p className="text-center text-sm text-muted-foreground">No lyrics for this song.</p>
        {onStartEdit && (
          <Button type="button" onClick={onStartEdit}>
            Add lyrics
          </Button>
        )}
      </div>
    )
  return (
    <div className="mx-auto mt-3 max-w-4xl space-y-1 pb-32">
      {editing && (doubtful.length > 0 || allChecked) && (
        <div className="flex items-center gap-2 rounded-lg border border-amber-400/40 bg-amber-400/10 px-3 py-2 text-sm">
          <span className="mr-auto text-amber-200">
            {allChecked ? 'All checked' : atEnd ? `${doubtful.length} skipped` : `${doubtful.length} ${doubtful.length === 1 ? 'line' : 'lines'} to check`}
          </span>
          {[
            ...(atEnd && !allChecked ? [{ label: 'Check again', go: () => setCursor(0) }] : []),
            {
              label: allChecked ? 'Done' : reviewing ? 'Stop' : 'Check them',
              go: () => {
                setOpen(null)
                setCursor(0)
                setReviewing(!reviewing)
              },
            },
          ].map((b) => (
            <button
              key={b.label}
              type="button"
              onClick={b.go}
              className="rounded-lg border border-amber-400/60 px-3 py-1 text-amber-100 outline-none hover:bg-amber-400/20 focus-visible:ring-2 focus-visible:ring-ring"
            >
              {b.label}
            </button>
          ))}
        </div>
      )}
      {rows.map((r, i) => {
        if (r.kind === 'section') {
          const sectionIndex = analysis.sections.findIndex((s) => s.t === r.t && s.label === r.label)
          const copyable = editing && !!onCopyLyrics && sectionIndex >= 0
          const item = loopItems.find((x) => Math.abs(x.a - r.t) < 1e-3)
          const looped = inLoop(loop, r.t)
          return (
            <div key={i}>
              <h3 className={`pt-4 text-xs font-semibold uppercase tracking-[0.2em] ${looped ? 'text-highlight' : 'text-muted-foreground'}`}>
                {picking && item && onPick ? (
                  // choosing a loop: a big target, not the small heading text
                  <button
                    type="button"
                    onClick={() => onPick(item)}
                    aria-label={`Section ${r.label}: pick for the loop`}
                    className={`flex min-h-11 w-full items-center rounded-lg border px-3 uppercase tracking-[0.2em] outline-none focus-visible:ring-2 focus-visible:ring-ring ${anchor && inLoop(anchor, r.t) ? 'border-highlight bg-primary/25 text-white' : 'border-highlight/50 bg-primary/10 text-highlight'}`}
                  >
                    {r.label}
                  </button>
                ) : copyable ? (
                  <button
                    type="button"
                    onClick={() => (setReviewing(false), setOpen(null), setOpenSection(openSection === sectionIndex ? null : sectionIndex))}
                    aria-label={`Section ${r.label}: copy lyrics`}
                    className="rounded uppercase tracking-[0.2em] text-highlight underline decoration-dotted outline-none focus-visible:ring-2 focus-visible:ring-ring"
                  >
                    {r.label}
                  </button>
                ) : (
                  r.label
                )}
              </h3>
              {copyable && openSection === sectionIndex && (
                <EditPopover key={`s${sectionIndex}`} title={`Section ${r.label}`} initial="" onSave={() => setOpenSection(null)} onCancel={() => setOpenSection(null)} hideField>
                  <CopyFrom
                    what="lyrics"
                    noun="section"
                    emptyNote="No other section has the same number of lines."
                    options={analysis.sections.flatMap((s, k) => {
                      const mine = sectionLines(analysis, sectionIndex)
                      const theirs = sectionLines(analysis, k)
                      if (k === sectionIndex || theirs.length === 0 || theirs.length !== mine.length) return []
                      const first = analysis.lines[theirs[0]].words.map((w) => w.w).join(' ').slice(0, 30)
                      return [{ value: k, label: `${s.label}: ${first}…` }]
                    })}
                    onCopy={(from) => (onCopyLyrics(from, sectionIndex), setOpenSection(null))}
                  />
                </EditPopover>
              )}
            </div>
          )
        }
        if (r.kind === 'chords')
          return (
            <button key={i} type="button" onClick={() => onSeek(r.t)} className="flex flex-wrap gap-x-4 text-left text-sm font-semibold text-highlight/80 outline-none hover:text-highlight focus-visible:ring-2 focus-visible:ring-ring">
              {r.chords.map((c, k) => (
                <span key={k}>{c}</span>
              ))}
            </button>
          )
        const current = i === activeRow
        const past = activeRow >= 0 && i < activeRow
        const text = r.tokens.map((tk) => tk.w).join(' ')
        const check = editing && r.tokens.some((tk) => tk.doubt)
        const isOpen = editing && moving?.line !== r.index && (open === r.index || reviewLine === r.index)
        const checking = reviewLine === r.index
        // after this line is dealt with: the next one to check, or just close it
        const next = (from: number) => (checking ? setCursor(from) : setOpen(null))
        const hasChords = r.tokens.some((tk) => tk.chords.length > 0)
        if (editing && moving?.line === r.index) {
          return (
            <div key={i} ref={(el) => {
              rowRefs.current[i] = el
            }}>
              <ChordMover
                tokens={r.tokens}
                picked={moving.t}
                hover={hover}
                onPick={(t) => {
                  // the click that ends a drag is not a pick
                  if (dragged.current) {
                    dragged.current = false
                    return
                  }
                  setMoving({ line: r.index, t: moving.t === t ? null : t })
                }}
                onLetter={(w, c) => {
                  if (moving.t === null) return
                  onPlaceChord?.(r.index, moving.t, w, c)
                  setMoving({ line: r.index, t: null })
                }}
                onDragStart={(t) => {
                  drag.current = { t, moved: false }
                }}
                onDragOver={(spot) => {
                  if (drag.current) drag.current.moved = true
                  setHover(spot)
                }}
                onDragEnd={(spot) => {
                  const d = drag.current
                  drag.current = null
                  setHover(null)
                  dragged.current = !!d?.moved
                  if (d && d.moved && spot) {
                    onPlaceChord?.(r.index, d.t, spot.w, spot.c)
                    setMoving({ line: r.index, t: null })
                  }
                }}
                onStep={(by) => {
                  if (moving.t === null) return
                  const spot = spotOf(r.tokens, moving.t)
                  if (!spot) return
                  const to = stepPlace(r.tokens, spot.w, spot.c, by)
                  onPlaceChord?.(r.index, moving.t, to.w, to.c)
                }}
                onReset={() => onUnplaceChord?.(r.index, moving.t ?? undefined)}
                onDone={() => setMoving(null)}
              />
            </div>
          )
        }
        return (
          <div key={i}>
          <button
            ref={(el) => {
              rowRefs.current[i] = el
            }}
            type="button"
            onClick={() => {
              if (!editing) return onSeek(r.t)
              setReviewing(false)
              setOpenSection(null)
              setOpen(r.index)
            }}
            aria-label={editing ? `${check ? 'Check' : 'Edit'} line: ${text}` : undefined}
            aria-current={current ? 'true' : undefined}
            className={`flex w-full flex-wrap gap-x-[0.35em] py-1 text-left outline-none transition-colors focus-visible:ring-2 focus-visible:ring-ring ${current ? 'text-white' : past ? 'text-muted-foreground' : 'text-muted-foreground'} ${check ? 'border-l-2 border-amber-400/70 pl-2' : ''}`}
          >
            {r.tokens.map((tk, k) => {
              const sung = current && position >= tk.t
              return (
                <span key={k} className={`inline-flex ${sung ? 'text-highlight' : ''} ${editing && tk.doubt ? 'underline decoration-amber-400 decoration-wavy decoration-2 underline-offset-4' : ''}`}>
                  {segmentsOf(tk).map((seg) => (
                    <span key={seg.from} className="inline-flex flex-col">
                      <span className={`h-5 whitespace-nowrap pr-1 text-sm font-semibold leading-5 lg:h-6 lg:text-base lg:leading-6 ${current ? 'text-highlight' : 'text-highlight/60'}`}>{seg.chords.map((c) => c.name).join(' ')}</span>
                      <span className="whitespace-pre text-xl leading-snug sm:text-2xl lg:text-3xl">{seg.text}</span>
                    </span>
                  ))}
                </span>
              )
            })}
          </button>
          {isOpen && (
            <EditPopover
              key={r.index}
              title={checking ? 'Check this line (put a | where it should break into two lines)' : 'Words of this line (put a | where it should break into two lines)'}
              initial={text}
              actions={[
                ...(onListen ? [{ label: 'Listen', onClick: () => onListen(Math.max(0, r.t - 0.5), r.end + 0.8) }] : []),
                ...(onTapWords ? [{ label: 'Tap the words', onClick: () => (setOpen(null), setReviewing(false), onTapWords(r.index)) }] : []),
                ...(check ? [{ label: 'Approve', onClick: () => (onApproveLine?.(r.index), next(r.index + 1)) }] : []),
                ...(checking ? [{ label: 'Skip', onClick: () => setCursor(r.index + 1) }] : []),
                ...(hasChords && onPlaceChord ? [{ label: 'Move chords', onClick: () => (setOpen(null), setReviewing(false), setMoving({ line: r.index, t: null })) }] : []),
                { label: 'Join with next', onClick: () => (onJoinLine?.(r.index), next(r.index)) },
                { label: 'Delete line', onClick: () => (onDeleteLine?.(r.index), next(r.index)) },
              ]}
              onSave={(v) => {
                onLine?.(r.index, v)
                next(r.index + 1)
              }}
              onCancel={() => (setOpen(null), setReviewing(false))}
            />
          )}
          </div>
        )
      })}
    </div>
  )
}

/** Where the chord starting at `t` sits in a line: its word and letter. */
function spotOf(tokens: Token[], t: number): { w: number; c: number } | null {
  for (let w = 0; w < tokens.length; w++) {
    const c = tokens[w].chords.find((x) => Math.abs(x.t - t) < 0.002)
    if (c) return { w, c: c.at }
  }
  return null
}

/** The letter under a pointer, from the `data-w` / `data-c` the mover puts on each letter. */
function letterAt(x: number, y: number, root: HTMLElement | null): { w: number; c: number } | null {
  const el = document.elementFromPoint(x, y)?.closest<HTMLElement>('[data-c]')
  if (!el || !root?.contains(el)) return null
  return { w: Number(el.dataset.w), c: Number(el.dataset.c) }
}

interface MoverProps {
  tokens: Token[]
  /** the chord picked (its start time), or null */
  picked: number | null
  /** the letter a dragged chord is over */
  hover: { w: number; c: number } | null
  onPick: (t: number) => void
  onLetter: (w: number, c: number) => void
  onDragStart: (t: number) => void
  onDragOver: (spot: { w: number; c: number } | null) => void
  onDragEnd: (spot: { w: number; c: number } | null) => void
  onStep: (by: -1 | 1) => void
  onReset: () => void
  onDone: () => void
}

/**
 * One lyric line while its chords are moved (edit mode): tap a chord, then the letter it should sit over; or drag it
 * there with a mouse. ◀ ▶ move the picked chord one letter (easier than aiming at a letter with a finger). Only where it
 * is drawn changes, never when it is played.
 */
function ChordMover({ tokens, picked, hover, onPick, onLetter, onDragStart, onDragOver, onDragEnd, onStep, onReset, onDone }: MoverProps) {
  const root = useRef<HTMLDivElement>(null)
  // where a mouse drag started: a few pixels of wobble is still a click
  const startX = useRef<number | null>(null)
  const anyPlaced = tokens.some((tk) => tk.chords.some((c) => c.placed))
  const pickedPlaced = picked !== null && tokens.some((tk) => tk.chords.some((c) => c.placed && Math.abs(c.t - picked) < 0.002))
  const small = 'rounded-full border border-input px-3 py-1 text-sm outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring disabled:opacity-40 mobile:min-h-11 mobile:px-4'
  return (
    <div className="rounded-lg border border-highlight/50 bg-primary/10 p-2">
      <div ref={root} className="flex flex-wrap gap-x-[0.35em] py-1">
        {tokens.map((tk, w) => (
          <span key={w} className="inline-flex">
            {segmentsOf(tk).map((seg) => (
              <span key={seg.from} className="inline-flex flex-col">
                {/* the chord buttons stand over their letter without widening it, so the words keep their spacing */}
                <span className="relative h-9 mobile:h-11">
                  <span className="absolute bottom-0 left-0 z-10 flex gap-1">
                  {seg.chords.map((c) => (
                    <button
                      key={c.t}
                      type="button"
                      aria-pressed={picked !== null && Math.abs(picked - c.t) < 0.002}
                      aria-label={`Chord ${c.name}${c.placed ? ', placed by hand' : ''}: move it`}
                      onClick={() => onPick(c.t)}
                      onPointerDown={(e) => {
                        if (e.pointerType !== 'mouse' || e.button !== 0) return
                        e.currentTarget.setPointerCapture(e.pointerId)
                        startX.current = e.clientX
                        onDragStart(c.t)
                      }}
                      onPointerMove={(e) => {
                        if (e.pointerType !== 'mouse' || !e.currentTarget.hasPointerCapture(e.pointerId)) return
                        if (startX.current !== null && Math.abs(e.clientX - startX.current) < 5) return
                        startX.current = null
                        onDragOver(letterAt(e.clientX, e.clientY, root.current))
                      }}
                      onPointerUp={(e) => {
                        if (e.pointerType !== 'mouse') return
                        startX.current = null
                        onDragEnd(letterAt(e.clientX, e.clientY, root.current))
                      }}
                      className={`h-8 cursor-grab rounded-md border px-2 text-sm font-semibold outline-none focus-visible:ring-2 focus-visible:ring-ring active:cursor-grabbing mobile:h-11 mobile:min-w-11 ${picked !== null && Math.abs(picked - c.t) < 0.002 ? 'border-highlight bg-primary text-white' : c.placed ? 'border-highlight/60 text-highlight' : 'border-input text-highlight/80'}`}
                    >
                      {c.name}
                    </button>
                  ))}
                  </span>
                </span>
                <span className="whitespace-pre text-xl leading-snug sm:text-2xl lg:text-3xl">
                  {[...seg.text].map((ch, k) => {
                    const c = seg.from + k
                    const over = hover && hover.w === w && hover.c === c
                    return (
                      <span
                        key={k}
                        data-w={w}
                        data-c={c}
                        onClick={() => onLetter(w, c)}
                        className={`rounded-sm ${picked !== null ? 'cursor-pointer hover:bg-primary/40' : ''} ${over ? 'bg-primary/60 text-white' : ''}`}
                      >
                        {ch}
                      </span>
                    )
                  })}
                </span>
              </span>
            ))}
          </span>
        ))}
      </div>
      <div className="mt-2 flex flex-wrap items-center gap-2">
        <span className="mr-auto text-sm text-muted-foreground">{picked === null ? 'Tap a chord' : 'Tap a letter'}</span>
        <button type="button" aria-label="One letter left" disabled={picked === null} onClick={() => onStep(-1)} className={small}>
          ◀
        </button>
        <button type="button" aria-label="One letter right" disabled={picked === null} onClick={() => onStep(1)} className={small}>
          ▶
        </button>
        <button type="button" disabled={picked !== null ? !pickedPlaced : !anyPlaced} onClick={onReset} className={small}>
          {picked !== null ? 'Reset chord' : 'Reset line'}
        </button>
        <button type="button" onClick={onDone} className={`${small} bg-brand-gradient border-transparent text-primary-foreground`}>
          Done
        </button>
      </div>
    </div>
  )
}
