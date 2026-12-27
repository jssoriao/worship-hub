import { useEffect, useMemo, useRef } from 'react'
import { Button } from '@/components/ui/button'
import { KeyTag } from './KeyTag'
import { indexAt, keyMarkerAt, type ChordLevel, type SongAnalysis } from '../../lib/analysis'
import { resolveRows, sectionIndexAt } from '../../lib/lyric-layout'
import { segmentsOf } from '../../lib/lyric-rows'
import { inLoop, sectionItems, type LoopItem } from '../../lib/loop-context'
interface Props {
  analysis: SongAnalysis
  level: ChordLevel
  position: number
  onSeek: (t: number) => void
  /** keep the line being sung in view */
  follow: boolean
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
export function LyricsView({ analysis, level, position, onSeek, follow, onStartEdit, loop = null, picking = false, anchor = null, onPick, end = 0 }: Props) {
  const rows = useMemo(() => resolveRows(analysis, level), [analysis, level])
  const loopItems = useMemo(() => sectionItems(analysis.sections, end), [analysis.sections, end])
  const lines = useMemo(() => rows.flatMap((r, i) => (r.kind === 'line' ? [{ i, t: r.t }] : [])), [rows])
  const at = indexAt(lines, position)
  const activeRow = at >= 0 ? lines[at].i : -1
  const rowRefs = useRef<(HTMLElement | null)[]>([])
  useEffect(() => {
    if (!follow || activeRow < 0) return
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    rowRefs.current[activeRow]?.scrollIntoView({ block: 'center', behavior: reduce ? 'auto' : 'smooth' })
  }, [activeRow, follow])
  if (analysis.lines.length === 0 && !analysis.layout?.length)
    return (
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
      {rows.map((r, i) => {
        if (r.kind === 'section') {
          // the loop a heading picks: the section holding its time
          const exact = analysis.sections.findIndex((x) => x.label === r.label && Math.abs(x.t - r.t) < 1e-3)
          const k = exact >= 0 ? exact : sectionIndexAt(analysis, r.t)
          const section = analysis.sections[k]
          const item = section ? loopItems.find((x) => Math.abs(x.a - section.t) < 1e-3) : undefined
          const looped = !!item && inLoop(loop, item.a)
          return (
            <div key={i}>
              <h3 className={`pt-4 text-xs font-semibold uppercase tracking-[0.2em] ${looped ? 'text-highlight' : 'text-muted-foreground'}`}>
                {picking && item && onPick ? (
                  // choosing a loop: a big target, not the small heading text
                  <button
                    type="button"
                    onClick={() => onPick(item)}
                    aria-label={`Section ${r.label}: pick for the loop`}
                    className={`flex min-h-11 w-full items-center rounded-lg border px-3 uppercase tracking-[0.2em] outline-none focus-visible:ring-2 focus-visible:ring-ring ${anchor && inLoop(anchor, item.a) ? 'border-highlight bg-primary/25 text-white' : 'border-highlight/50 bg-primary/10 text-highlight'}`}
                  >
                    {r.label}
                  </button>
                ) : (
                  r.label
                )}
              </h3>
            </div>
          )
        }
        if (r.kind === 'chords')
          return (
            <button key={i} type="button" onClick={() => onSeek(r.t)} className="flex flex-wrap gap-x-4 text-left text-sm font-semibold text-highlight/80 outline-none hover:text-highlight focus-visible:ring-2 focus-visible:ring-ring">
              {r.chords.map((c, k) => (
                <span key={k}>
                  <KeyTag marker={keyMarkerAt(analysis, r.starts[k])} className="mr-1" />
                  {c}
                </span>
              ))}
            </button>
          )
        const current = i === activeRow
        return (
          <button
            key={i}
            ref={(el) => {
              rowRefs.current[i] = el
            }}
            type="button"
            onClick={() => onSeek(r.t)}
            aria-current={current ? 'true' : undefined}
            className={`flex w-full flex-wrap gap-x-[0.35em] py-1 text-left outline-none transition-colors focus-visible:ring-2 focus-visible:ring-ring ${current ? 'text-white' : 'text-muted-foreground'}`}
          >
            {r.tokens.map((tk, k) => {
              const sung = current && position >= tk.t
              return (
                <span key={k} className={`inline-flex ${sung ? 'text-highlight' : ''}`}>
                  {segmentsOf(tk).map((seg) => (
                    <span key={seg.from} className="inline-flex flex-col">
                      <span className={`h-5 whitespace-nowrap pr-1 text-sm font-semibold leading-5 lg:h-6 lg:text-base lg:leading-6 ${current ? 'text-highlight' : 'text-highlight/60'}`}>{seg.chords.map((c) => (
                          <span key={c.t}>
                            <KeyTag marker={keyMarkerAt(analysis, c.t)} className="mr-1" />
                            {c.name}{' '}
                          </span>
                        ))}</span>
                      <span className="whitespace-pre text-xl leading-snug sm:text-2xl lg:text-3xl">{seg.text}</span>
                    </span>
                  ))}
                </span>
              )
            })}
          </button>
        )
      })}
    </div>
  )
}
