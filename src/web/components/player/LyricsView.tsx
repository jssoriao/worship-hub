import { useEffect, useMemo, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { CopyFrom } from './CopyFrom'
import { EditPopover } from './EditPopover'
import { indexAt, type ChordLevel, type SongAnalysis } from '../../lib/analysis'
import { buildRows } from '../../lib/lyric-rows'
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
export function LyricsView({ analysis, level, position, onSeek, follow, editing = false, onLine, onDeleteLine, onJoinLine, onApproveLine, onListen, onCopyLyrics, onTapWords, onStartEdit, loop = null, picking = false, anchor = null, onPick, end = 0 }: Props) {
  const [open, setOpen] = useState<number | null>(null)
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
        const isOpen = editing && (open === r.index || reviewLine === r.index)
        const checking = reviewLine === r.index
        // after this line is dealt with: the next one to check, or just close it
        const next = (from: number) => (checking ? setCursor(from) : setOpen(null))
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
                <span key={k} className="inline-flex flex-col">
                  <span className={`h-5 whitespace-nowrap pr-1 text-sm font-semibold leading-5 lg:h-6 lg:text-base lg:leading-6 ${current ? 'text-highlight' : 'text-highlight/60'}`}>{tk.chords.join(' ')}</span>
                  <span className={`text-xl leading-snug sm:text-2xl lg:text-3xl ${sung ? 'text-highlight' : ''} ${editing && tk.doubt ? 'underline decoration-amber-400 decoration-wavy decoration-2 underline-offset-4' : ''}`}>{tk.w}</span>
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
