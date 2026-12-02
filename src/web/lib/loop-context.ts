import { createContext, useContext } from 'react'
import type { LoopRange } from './loop'

/** A part of the song that can be looped: a beat, or a section (seconds in the recording). */
export type LoopItem = LoopRange & { label: string }
/** What a pick on the page chooses: beats (the Chords view) or sections (Lyrics, Charts). */
export type PickKind = 'beats' | 'sections'

export interface LoopState {
  /** the part playing again and again, or null */
  loop: LoopItem | null
  setLoop: (loop: LoopItem | null) => void
  /** choosing on the page: tap the first and the last beat or section */
  picking: PickKind | null
  /** the first one tapped, while choosing */
  anchor: LoopItem | null
  startPicking: (kind: PickKind) => void
  cancelPicking: () => void
  /** a beat or section tapped while choosing: the first marks the start, the second sets the loop */
  pick: (item: LoopItem) => void
}

export const LoopContext = createContext<LoopState>({
  loop: null,
  setLoop: () => {},
  picking: null,
  anchor: null,
  startPicking: () => {},
  cancelPicking: () => {},
  pick: () => {},
})
export const useLoop = () => useContext(LoopContext)

/** Is time `t` inside the loop (or the pick so far)? */
export const inLoop = (range: LoopRange | null, t: number) => !!range && t >= range.a - 1e-3 && t < range.b - 1e-3

/** The sections of a song as loop items: each runs to where the next one starts (the last to `end`). */
export function sectionItems(sections: { t: number; label: string }[], end: number): LoopItem[] {
  const sorted = [...sections].sort((x, y) => x.t - y.t)
  return sorted.flatMap((s, i) => {
    const b = i + 1 < sorted.length ? sorted[i + 1].t : end
    return b > s.t ? [{ a: s.t, b, label: s.label || 'Section' }] : []
  })
}
