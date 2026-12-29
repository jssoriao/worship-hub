import { useEffect, useMemo, useRef, useState } from 'react'
import { CopyFrom } from './CopyFrom'
import { EditPopover } from './EditPopover'
import { barsOf, chordAt, chordName, halfBeatChord, halfBeatTime, indexAt, keyMarkerAt, type ChordLevel, type SongAnalysis } from '../../lib/analysis'
import { NativeSelect, NativeSelectOption } from '@/components/ui/native-select'
import { Button } from '@/components/ui/button'
import { MARKER_KEYS } from '../../lib/chords'
import { KeyTag } from './KeyTag'
import { Segmented } from './panels'
import { inLoop, type LoopItem } from '../../lib/loop-context'

interface Props {
  analysis: SongAnalysis
  level: ChordLevel
  position: number
  onSeek: (t: number) => void
  follow: boolean
  /** edit mode: tap a beat to set its chord, a bar number for its section */
  editing?: boolean
  /** show under each beat the words sung in it */
  lyrics?: boolean
  onChord?: (t: number, name: string) => void
  /** takes away the chord change that starts at `t` (a chord on the half beat) */
  onRemoveChord?: (t: number) => void
  /** a new key starts at the chord starting at `t` (null: none does any more); `onKeyOfChord`: the chord's own root is the new key */
  onKey?: (t: number, key: string | null) => void
  onKeyOfChord?: (t: number) => void
  onSection?: (t: number, label: string | null) => void
  /** copy the chords of section `from` onto section `to` (indexes in the analysis' sections) */
  onCopySection?: (from: number, to: number) => void
  /** copied bars waiting to be pasted (bar indexes, from 0); while set, a bar number pastes them there */
  clipboard?: BarClip | null
  onCopyBars?: (clip: BarClip) => void
  onPasteBars?: (to: number) => void
  /** the chords are shown as Nashville numbers: the chord box asks for one (the page turns it back into a chord) */
  numbers?: boolean
  /** the loop playing (its beats are marked) */
  loop?: LoopItem | null
  /** choosing a loop: a tap picks a beat instead of playing from it; `anchor` is the first one picked */
  picking?: boolean
  anchor?: LoopItem | null
  onPick?: (beat: LoopItem) => void
  /** the end of the song (where the last beat ends) */
  end?: number
}
/** Bars copied in the Chords view: `count` bars from bar `from` (from 0). */
export interface BarClip {
  from: number
  count: number
}
/** How many bars a copy can take. */
const COPY_COUNTS = [1, 2, 4, 8] as const

/**
 * The song as bars of beat boxes: a chord only where it changes (as on a chord sheet, a held chord is not repeated in
 * later bars), the box of the beat being played lit, section names where they start. Tap a box to
 * play from that beat. A chord that changes between two beats (on the "and") splits its beat's box in two:
 * the chord on the beat on the left, the new one on the right. In edit mode a chord is placed "on the beat"
 * (the default) or on the half beat.
 */
export function ChordGrid({ analysis, level, position, onSeek, follow, editing = false, lyrics = false, onChord, onRemoveChord, onKey, onKeyOfChord, onSection, onCopySection, clipboard = null, onCopyBars, onPasteBars, numbers = false, loop = null, picking = false, anchor = null, onPick, end = 0 }: Props) {
  // `empty`: a beat where no chord starts (its box is blank), so there is nothing to change yet; `k`/`half`: which beat of the bar, and whether the chord is on its half beat
  const [open, setOpen] = useState<{ kind: 'chord' | 'section'; bar: number; k?: number; half?: boolean; t: number; value: string; empty?: boolean } | null>(null)
  // the section heading (by bar) whose copy box is open
  const [copying, setCopying] = useState<number | null>(null)
  // the song's chords, for quick picks
  const used = useMemo(() => [...new Set(analysis.chords.map((c) => chordName(c, 'complex')).filter(Boolean))].sort(), [analysis.chords])
  const bars = useMemo(() => {
    const grouped = barsOf(analysis.beats)
    const flat = grouped.flat()
    // walk the beats in order, each with its half beat, remembering the last chord to tell a change from a held chord
    let last = ''
    const slots: { on: string; change: boolean; keyed: string; halfT: number; half?: { name: string; t: number; full: string; keyed: string } }[] = []
    for (let i = 0; i < flat.length; i++) {
      const onChord = chordAt(analysis, flat[i].t + 0.02)
      const on = chordName(onChord, level)
      // a new key starting on a chord that starts in this beat: shown as a change even if the name repeats (1 then 1)
      const marker = onChord && (i === 0 || onChord.t > flat[i - 1].t + 0.05) ? keyMarkerAt(analysis, onChord.t) : undefined
      const change = on !== '' && (on !== last || !!marker)
      if (on) last = on
      const halfChord = halfBeatChord(analysis, flat, i)
      const halfName = chordName(halfChord, level)
      const halfMarker = halfChord ? keyMarkerAt(analysis, halfChord.t) : undefined
      const halfChange = halfName !== '' && (halfName !== last || !!halfMarker)
      if (halfName) last = halfName
      slots.push({ on, change, keyed: marker?.key ?? '', halfT: halfBeatTime(flat, i), half: halfChord && halfChange ? { name: halfName, t: halfChord.t, full: chordName(halfChord, 'complex'), keyed: halfMarker?.key ?? '' } : undefined })
    }
    // the words sung in each beat (a word belongs to the beat it starts in)
    const words: string[][] = flat.map(() => [])
    if (lyrics) {
      for (const line of analysis.lines) {
        for (const w of line.words) {
          const i = indexAt(flat, w.t + 0.05)
          if (i >= 0) words[i].push(w.w)
        }
      }
    }
    const firstOf = grouped.map((_, g) => grouped.slice(0, g).reduce((n, b) => n + b.length, 0))
    return grouped.map((beats, g) =>
      beats.map((b, k) => {
        const s = slots[firstOf[g] + k]
        // a chord shows only where it starts, as on a chord sheet: a bar where it is held looks empty
        return { t: b.t, halfT: s.halfT, half: s.half, name: s.change ? s.on : '', keyed: s.change ? s.keyed : '', words: words[firstOf[g] + k].join(' ') }
      }),
    )
  }, [analysis, level, lyrics])
  const starts = useMemo(() => bars.map((b) => ({ t: b[0].t })), [bars])
  // what the chord box says for a beat: on the beat, or on its half beat. A blank spot opens blank (the chord sounding there
  // came from an earlier beat), and saving it blank changes nothing.
  const boxFor = (bar: number, k: number, half: boolean) => {
    const b = bars[bar][k]
    return {
      kind: 'chord' as const,
      bar,
      k,
      half,
      t: half ? (b.half?.t ?? b.halfT) : b.t,
      value: half ? (b.half?.full ?? '') : b.name ? chordName(chordAt(analysis, b.t + 0.02), 'complex') : '',
      empty: half ? !b.half : !b.name,
    }
  }
  // the section that starts in each bar
  const sectionAt = useMemo(() => {
    const map = new Map<number, string>()
    for (const s of analysis.sections) {
      const i = indexAt(starts, s.t + 0.3)
      if (i >= 0 && !map.has(i)) map.set(i, s.label)
    }
    return map
  }, [analysis.sections, starts])

  // the section that starts in each bar, as an index in analysis.sections
  const sectionIndexAt = useMemo(() => {
    const map = new Map<number, number>()
    analysis.sections.forEach((s, k) => {
      const i = indexAt(starts, s.t + 0.3)
      if (i >= 0 && !map.has(i)) map.set(i, k)
    })
    return map
  }, [analysis.sections, starts])
  // where the section shown at bar `i` starts (it may start a beat or so into the bar), else the bar's first beat: a
  // rename or Remove then finds that section, not a new one at the bar line
  const sectionStart = (i: number) => {
    const k = sectionIndexAt.get(i)
    return k === undefined ? bars[i][0].t : analysis.sections[k].t
  }
  const bar = indexAt(starts, position)
  const beat = bar >= 0 ? indexAt(bars[bar], position) : -1
  const barRefs = useRef<(HTMLElement | null)[]>([])
  useEffect(() => {
    if (!follow || bar < 0) return
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    barRefs.current[bar]?.scrollIntoView({ block: 'center', behavior: reduce ? 'auto' : 'smooth' })
  }, [bar, follow])

  if (bars.length === 0) return <p className="mt-6 text-center text-sm text-muted-foreground">No beats for this song.</p>

  return (
    <div className="mx-auto mt-3 grid max-w-lg gap-1.5 pb-32 lg:max-w-5xl lg:grid-cols-2 lg:gap-x-6">
      {bars.map((beats, i) => [
        // a section name runs across the row, and its first bar starts on the left
        sectionAt.has(i) && (
          <div key={`h${i}`} className="lg:col-span-2">
            <h3 className="pb-0.5 pl-8 pt-2 text-xs font-semibold uppercase tracking-[0.2em] text-muted-foreground">
              {editing && onCopySection ? (
                <button
                  type="button"
                  onClick={() => setCopying(copying === i ? null : i)}
                  aria-label={`Section ${sectionAt.get(i)}: copy chords`}
                  className="rounded uppercase tracking-[0.2em] text-highlight underline decoration-dotted outline-none focus-visible:ring-2 focus-visible:ring-ring"
                >
                  {sectionAt.get(i)}
                </button>
              ) : (
                sectionAt.get(i)
              )}
            </h3>
            {editing && onCopySection && copying === i && (
              <div className="pl-8">
                <EditPopover title={`Section ${sectionAt.get(i)}`} initial="" hideField onSave={() => setCopying(null)} onCancel={() => setCopying(null)}>
                  <CopyFrom
                    what="chords"
                    noun="section"
                    options={analysis.sections.flatMap((s, k) => (k === sectionIndexAt.get(i) ? [] : [{ value: k, label: `${s.label} (bar ${indexAt(starts, s.t + 0.3) + 1})` }]))}
                    onCopy={(from) => (onCopySection(from, sectionIndexAt.get(i)!), setCopying(null))}
                  />
                </EditPopover>
              </div>
            )}
          </div>
        ),
        <div
          key={i}
          className={sectionAt.has(i) ? 'lg:col-start-1' : ''}
          ref={(el) => {
            barRefs.current[i] = el
          }}
        >
          <div className="flex items-stretch gap-1.5">
            {editing && clipboard && onPasteBars ? (
              // pasting: the bar number puts the copied bars here
              <button
                type="button"
                onClick={() => onPasteBars(i)}
                aria-label={`Paste the copied bars at bar ${i + 1}`}
                className={`w-6 shrink-0 self-stretch rounded text-xs font-semibold tabular-nums outline-none focus-visible:ring-2 focus-visible:ring-ring mobile:w-9 ${i >= clipboard.from && i < clipboard.from + clipboard.count ? 'bg-highlight/30 text-foreground' : 'bg-primary/25 text-highlight hover:bg-primary/40'}`}
              >
                {i + 1}
              </button>
            ) : editing ? (
              <button
                type="button"
                onClick={() => setOpen({ kind: 'section', bar: i, t: sectionStart(i), value: sectionAt.get(i) ?? '' })}
                aria-label={`Section at bar ${i + 1}`}
                className="w-6 shrink-0 self-center rounded text-right text-xs tabular-nums text-highlight underline decoration-dotted outline-none focus-visible:ring-2 focus-visible:ring-ring"
              >
                {i + 1}
              </button>
            ) : (
              <span className="w-6 shrink-0 self-center text-right text-xs tabular-nums text-muted-foreground">{i + 1}</span>
            )}
            <div className={`grid flex-1 gap-1 ${i === bar ? '' : i < bar ? 'opacity-50' : ''}`} style={{ gridTemplateColumns: `repeat(${beats.length === 6 ? 6 : Math.min(beats.length, 4)}, minmax(0, 1fr))` }}>
              {beats.map((b, k) => {
                const now = i === bar && k === beat
                const tone = now ? 'border-highlight/70 bg-primary text-primary-foreground' : k === 0 ? 'border-muted-foreground bg-accent' : 'border-transparent bg-accent/70'
                // a beat lasts until the next one (the last until the song ends)
                const beatEnd = beats[k + 1]?.t ?? bars[i + 1]?.[0].t ?? Math.max(end, b.t + 0.5)
                const pickThis = () => onPick?.({ a: b.t, b: beatEnd, label: k === 0 ? `Bar ${i + 1}` : `Bar ${i + 1} beat ${k + 1}` })
                const press = (half: boolean) => (picking ? pickThis() : editing ? setOpen(boxFor(i, k, half)) : onSeek(half ? (b.half?.t ?? b.halfT) : b.t))
                const label = `Bar ${i + 1}, beat ${k + 1}${b.name ? `, ${b.name}` : ''}${editing ? ': edit chord' : picking ? ': pick for the loop' : ''}`
                // in the loop: a ring; the first beat picked: a brighter one
                const mark = anchor && inLoop(anchor, b.t) ? 'ring-2 ring-highlight' : inLoop(loop, b.t) ? 'ring-1 ring-highlight/70' : ''
                const sung = lyrics && (
                  <span aria-hidden={b.words ? undefined : true} className="mt-0.5 block h-4 truncate px-0.5 text-[11px] leading-4 text-muted-foreground mobile:text-xs">
                    {b.words}
                  </span>
                )
                if (b.half) {
                  // a chord changes between this beat and the next: the box splits, the new chord on the right
                  return (
                    <div key={k} className="relative min-w-0">
                    {b.keyed && <KeyTag marker={{ key: b.keyed }} className="pointer-events-none absolute left-1 top-0.5 z-10" />}
                    {b.half.keyed && <KeyTag marker={{ key: b.half.keyed }} className="pointer-events-none absolute right-1 top-0.5 z-10" />}
                    <div className={`flex h-11 overflow-hidden rounded-md border-l-2 text-sm font-semibold transition-colors ${tone} ${mark}`}>
                      <button type="button" onClick={() => press(false)} aria-label={label} className="flex min-w-0 flex-1 items-center justify-center px-0.5 outline-none focus-visible:ring-2 focus-visible:ring-ring">
                        <span className="truncate">{b.name}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => press(true)}
                        aria-label={`Bar ${i + 1}, beat ${k + 1} and, ${b.half.name}${editing ? ': edit chord' : ''}`}
                        className={`flex min-w-0 flex-1 items-center justify-center border-l border-foreground/15 px-0.5 outline-none focus-visible:ring-2 focus-visible:ring-ring ${now ? '' : 'text-highlight'}`}
                      >
                        <span className="truncate">{b.half.name}</span>
                      </button>
                    </div>
                    {sung}
                    </div>
                  )
                }
                return (
                  <div key={k} className="relative min-w-0">
                  {b.keyed && <KeyTag marker={{ key: b.keyed }} className="pointer-events-none absolute left-1 top-0.5 z-10" />}
                  <button
                    type="button"
                    onClick={() => press(false)}
                    aria-label={label}
                    className={`flex h-11 w-full items-center justify-center rounded-md border-l-2 text-lg font-semibold outline-none transition-colors focus-visible:ring-2 focus-visible:ring-ring ${tone} ${mark}`}
                  >
                    {b.name}
                  </button>
                  {sung}
                  </div>
                )
              })}
            </div>
          </div>
          {open && open.bar === i && (
            <div className="pl-8">
              {open.kind === 'chord' ? (
                <EditPopover
                  key={`${open.bar}-${open.k}-${open.half ? 'half' : 'beat'}`}
                  title={`${open.empty ? 'New chord at' : 'Chord from'} bar ${i + 1}, beat ${(open.k ?? 0) + 1}${open.half ? ' and' : ''}`}
                  initial={open.value}
                  placeholder={numbers ? 'e.g. 5/7, 6m7' : 'e.g. D/F#'}
                  suggestions={used}
                  actions={[
                    ...(open.half && !open.empty ? [{ label: 'Remove', onClick: () => (onRemoveChord?.(open.t), setOpen(null)) }] : []),
                    // a bar's first beat can also start (or rename) the section, as the bar number does
                    ...(!open.half && open.k === 0 && onSection
                      ? [{ label: sectionAt.has(i) ? 'Rename section' : 'Start a section', onClick: () => setOpen({ kind: 'section', bar: i, t: sectionStart(i), value: sectionAt.get(i) ?? '' }) }]
                      : []),
                  ]}
                  onSave={(v) => {
                    // saving a blank beat as it is changes nothing; emptying a chord and saving clears it
                    if (!(open.empty && v.trim() === '')) onChord?.(open.t, v)
                    setOpen(null)
                  }}
                  onCancel={() => setOpen(null)}
                >
                  {/* a chord that changes between two beats goes on the half beat, the "and" */}
                  <div className="mt-2">
                    <Segmented
                      label="Where in the beat"
                      value={open.half ? 'half' : 'beat'}
                      options={[
                        ['beat', 'On the beat'],
                        ['half', 'Half beat'],
                      ]}
                      onChange={(v) => setOpen(boxFor(open.bar, open.k ?? 0, v === 'half'))}
                    />
                  </div>
                  {/* the song changes key here: the chords from this one on count from it (Nashville numbers) */}
                  {onKey && !open.empty && (
                    <div className="mt-2 flex flex-wrap items-center gap-1.5">
                      <label className="flex items-center gap-1.5 text-sm text-muted-foreground">
                        <span>Key starts here</span>
                        <NativeSelect
                          size="sm"
                          aria-label="Key starts here"
                          value={keyMarkerAt(analysis, open.t)?.key ?? ''}
                          onChange={(e) => (onKey(open.t, e.target.value || null), setOpen(null))}
                          className="mobile:h-11"
                        >
                          <NativeSelectOption value="">No new key</NativeSelectOption>
                          {MARKER_KEYS.map((k) => (
                            <NativeSelectOption key={k} value={k}>
                              {k}
                            </NativeSelectOption>
                          ))}
                        </NativeSelect>
                      </label>
                      {onKeyOfChord && (
                        <Button variant="outline" size="xs" onClick={() => (onKeyOfChord(open.t), setOpen(null))} className="mobile:h-11">
                          This chord is 1
                        </Button>
                      )}
                    </div>
                  )}
                </EditPopover>
              ) : (
                <EditPopover
                  title={sectionAt.has(i) ? `Section starting at bar ${i + 1}` : `Start a section at bar ${i + 1}`}
                  initial={open.value}
                  placeholder="e.g. Verse 1"
                  suggestions={['Intro', 'Verse', 'Pre-Chorus', 'Chorus', 'Bridge', 'Tag', 'Interlude', 'Outro']}
                  actions={sectionAt.has(i) ? [{ label: 'Remove', onClick: () => (onSection?.(open.t, null), setOpen(null)) }] : []}
                  onSave={(v) => {
                    onSection?.(open.t, v)
                    setOpen(null)
                  }}
                  onCancel={() => setOpen(null)}
                >
                  {onCopyBars && (
                    <div className="mt-2 flex flex-wrap items-center gap-1.5 text-sm">
                      <span className="text-muted-foreground">Copy chords of</span>
                      {COPY_COUNTS.filter((n) => n === 1 || i + n <= bars.length).map((n) => (
                        <button
                          key={n}
                          type="button"
                          onClick={() => (onCopyBars({ from: i, count: n }), setOpen(null))}
                          className="rounded-lg border border-input px-2.5 py-1 outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring mobile:px-3.5 mobile:py-2"
                        >
                          {n} {n === 1 ? 'bar' : 'bars'}
                        </button>
                      ))}
                    </div>
                  )}
                </EditPopover>
              )}
            </div>
          )}
        </div>,
      ])}
    </div>
  )
}

/**
 * While copied bars wait to be pasted (in the edit bar): what was copied, and Done. Esc is Done too (a dialog, so the
 * page's own Esc, leaving edit mode, waits).
 */
export function BarPaste({ clip, onDone }: { clip: BarClip; onDone: () => void }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      onDone()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onDone])
  const bars = clip.count === 1 ? `Bar ${clip.from + 1}` : `Bars ${clip.from + 1}–${clip.from + clip.count}`
  return (
    <div role="dialog" aria-label="Paste bars" className="flex flex-wrap items-center justify-center gap-2 text-sm">
      <span>
        {bars} copied · <span className="text-muted-foreground">tap a bar number to paste</span>
      </span>
      <button type="button" onClick={onDone} className="rounded-lg border border-input px-3 py-1 outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring mobile:py-2">
        Done
      </button>
    </div>
  )
}
