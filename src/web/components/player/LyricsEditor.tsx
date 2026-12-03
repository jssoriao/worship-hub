import { useMemo, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { NativeSelect } from '@/components/ui/native-select'
import { Textarea } from '@/components/ui/textarea'
import type { SongAnalysis } from '../../lib/analysis'
import { hasDoubt, sectionLines } from '../../lib/analysis-edit'
import { useIsMobileLayout } from '../../lib/layout-context'
import type { TextError } from '../../lib/lyrics-text'
import { MobileSheet } from '../MobileSheet'
import { CopyFrom } from './CopyFrom'
import { EditPopover } from './EditPopover'
interface Props {
  /** the song as it is in the draft (its lines to check, its sections) */
  analysis: SongAnalysis
  /** the text in the box, and the text the draft reads as (they differ while there is text to apply) */
  text: string
  applied: string
  onText: (text: string) => void
  /** why the text was refused */
  errors: TextError[]
  onApply: () => void
  /** play from a moment of the song until `end`, to hear a line */
  onListen: (t: number, end: number) => void
  /** the line's words are right as they are (clears its doubts) */
  onApprove: (index: number) => void
  /** copy the lyrics of section `from` onto section `to` (indexes in the analysis' sections) */
  onCopyLyrics: (from: number, to: number) => void
}
/**
 * Edit mode of the Lyrics view: the rows of the view as ChordPro text (words, line breaks, headings, and the brackets
 * that say where each chord sits; no timing). Apply puts the text in the draft; the song's chords are not changed here,
 * so each bracket must be the chord the song has at that place.
 */
export function LyricsEditor({ analysis, text, applied, onText, errors, onApply, onListen, onApprove, onCopyLyrics }: Props) {
  const mobile = useIsMobileLayout()
  const box = useRef<HTMLTextAreaElement>(null)
  const pending = text !== applied
  const doubtful = useMemo(() => analysis.lines.flatMap((l, index) => (hasDoubt(l) ? [{ index, line: l }] : [])), [analysis.lines])
  const [checking, setChecking] = useState(false)
  const [copying, setCopying] = useState(false)
  const showLine = (n: number) => {
    const el = box.current
    if (!el) return
    const rows = text.split('\n')
    const from = rows.slice(0, n - 1).reduce((sum, r) => sum + r.length + 1, 0)
    el.focus()
    el.setSelectionRange(from, from + (rows[n - 1]?.length ?? 0))
    const lineHeight = parseFloat(getComputedStyle(el).lineHeight) || 20
    el.scrollTop = Math.max(0, (n - 3) * lineHeight)
  }
  const apply = (
    <Button type="button" size={mobile ? 'lg' : 'sm'} disabled={!pending} onClick={onApply} className={mobile ? 'min-h-11 flex-1' : ''}>
      Apply
    </Button>
  )
  const doubts = <DoubtPanel lines={doubtful} locked={pending} onListen={onListen} onApprove={onApprove} />
  return (
    <div className="mx-auto mt-3 max-w-6xl pb-32">
      <div className="flex flex-col gap-3 lg:flex-row lg:items-start">
        <div className="min-w-0 flex-1">
          <Textarea
            ref={box}
            aria-label="Lyrics text"
            aria-invalid={errors.length > 0}
            value={text}
            spellCheck={false}
            onChange={(e) => onText(e.target.value)}
            placeholder={'{comment: Verse}\n[G]First line of the [D]song'}
            className="field-sizing-fixed h-[46dvh] resize-none rounded-xl bg-background font-mono text-sm leading-relaxed mobile:text-base lg:h-[52dvh]"
          />
          <div className="mt-2 flex flex-wrap items-center gap-2">
            {apply}
            {doubtful.length > 0 && mobile && (
              <Button type="button" variant="outline" size="lg" className="min-h-11" onClick={() => setChecking(true)}>
                Check words ({doubtful.length})
              </Button>
            )}
            <CopyLyrics analysis={analysis} locked={pending} open={copying} onOpen={setCopying} onCopy={onCopyLyrics} />
          </div>
          {errors.length > 0 && (
            <ul role="alert" className="mt-2 space-y-1 text-sm text-red-300">
              {errors.map((e, k) => (
                <li key={k}>
                  <button type="button" onClick={() => showLine(e.line)} className="rounded text-left outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring mobile:min-h-11">
                    Line {e.line}: {e.message}
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
        {doubtful.length > 0 && !mobile && <aside aria-label="Words to check" className="surface-glass w-full shrink-0 rounded-xl border p-2 lg:sticky lg:top-24 lg:w-80">{doubts}</aside>}
      </div>
      {mobile && (
        <MobileSheet open={checking} onClose={() => setChecking(false)} title="Check words">
          {doubts}
        </MobileSheet>
      )}
    </div>
  )
}
/** The lines the speech-to-text was unsure of: hear each, then approve it (the words themselves are fixed in the text). */
function DoubtPanel({ lines, locked, onListen, onApprove }: { lines: { index: number; line: SongAnalysis['lines'][number] }[]; locked: boolean; onListen: (t: number, end: number) => void; onApprove: (index: number) => void }) {
  if (lines.length === 0) return <p className="text-sm text-muted-foreground">All checked</p>
  return (
    <div className="space-y-2">
      <p className="text-xs font-semibold uppercase tracking-wide text-amber-200">
        {lines.length} {lines.length === 1 ? 'line' : 'lines'} to check
      </p>
      <ul className="max-h-[60dvh] space-y-2 overflow-y-auto">
        {lines.map(({ index, line }) => (
          <li key={index} className="rounded-lg border border-amber-400/40 bg-amber-400/10 p-2 text-sm">
            <p className="mb-1.5">
              {line.words.map((w, k) => (
                <span key={k} className={w.doubt !== undefined ? 'underline decoration-amber-400 decoration-wavy decoration-2 underline-offset-4' : ''}>
                  {w.w}{' '}
                </span>
              ))}
            </p>
            <div className="flex gap-2">
              <Button type="button" variant="outline" size="xs" className="mobile:min-h-11 mobile:px-4" onClick={() => onListen(Math.max(0, line.t - 0.5), line.end + 0.8)}>
                Listen
              </Button>
              <Button type="button" variant="outline" size="xs" disabled={locked} className="mobile:min-h-11 mobile:px-4" onClick={() => onApprove(index)}>
                Approve
              </Button>
            </div>
          </li>
        ))}
      </ul>
      {locked && <p className="text-xs text-muted-foreground">Apply the text first</p>}
    </div>
  )
}
/** "Copy lyrics": the words of one section onto another with the same number of lines. */
function CopyLyrics({ analysis, locked, open, onOpen, onCopy }: { analysis: SongAnalysis; locked: boolean; open: boolean; onOpen: (open: boolean) => void; onCopy: (from: number, to: number) => void }) {
  const [to, setTo] = useState('')
  const counts = analysis.sections.map((_, k) => sectionLines(analysis, k).length)
  // a section can be a target when another one has the same number of lines
  const targets = analysis.sections.flatMap((s, k) => (counts[k] > 0 && counts.some((n, j) => j !== k && n === counts[k]) ? [{ value: k, label: s.label }] : []))
  if (targets.length === 0) return null
  const target = to === '' ? null : Number(to)
  const close = () => (onOpen(false), setTo(''))
  return (
    <div className="relative">
      <Button type="button" variant="outline" size="sm" disabled={locked} className="mobile:min-h-11 mobile:px-4" onClick={() => onOpen(true)}>
        Copy lyrics
      </Button>
      {open && (
        <div className="absolute bottom-full left-0 z-20 mb-1 w-[min(22rem,calc(100vw-2rem))]">
          <EditPopover title="Copy lyrics onto a section" initial="" onSave={close} onCancel={close} hideField>
            <NativeSelect aria-label="Onto section" value={to} onChange={(e) => setTo(e.target.value)} wrapperClassName="w-full">
              <option value="">Onto which section</option>
              {targets.map((t) => (
                <option key={t.value} value={t.value}>
                  {t.label}
                </option>
              ))}
            </NativeSelect>
            {target !== null && (
              <CopyFrom
                what="lyrics"
                noun="section"
                options={analysis.sections.flatMap((s, k) => {
                  const theirs = sectionLines(analysis, k)
                  if (k === target || theirs.length === 0 || theirs.length !== counts[target]) return []
                  return [{ value: k, label: `${s.label}: ${analysis.lines[theirs[0]].words.map((w) => w.w).join(' ').slice(0, 30)}…` }]
                })}
                onCopy={(from) => (onCopy(from, target), close())}
              />
            )}
          </EditPopover>
        </div>
      )}
    </div>
  )
}
