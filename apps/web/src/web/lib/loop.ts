/**
 * The rules of a loop (one part of the song played again and again), kept apart from the engine so they can be tested.
 *
 * Playback runs on "play time": seconds of the recording since play started, counted straight on (it does not jump
 * back). With a loop from `a` to `b`, play time up to `b` is the recording as it is; after that it goes round
 * a..b: play time b + 1 is a + 1 again.
 *
 *   srcAt(12, { a: 4, b: 10 }) -> 6
 */
export interface LoopRange {
  /** start, seconds in the recording */
  a: number
  /** end (not included) */
  b: number
}
/** One run through part of the recording: from play time `at`, the recording from `src` to `end`. */
export interface LoopPiece {
  at: number
  src: number
  end: number
}
/** A loop shorter than this is not one (a tap that did not move, a beat of a very fast song) */
export const MIN_LOOP_SEC = 0.2

/** Where in the recording play time `v` is. Play must have started before `b`. */
export function srcAt(v: number, loop: LoopRange | null): number {
  if (!loop || v < loop.b) return v
  const len = loop.b - loop.a
  return loop.a + ((v - loop.b) % len)
}

/**
 * The pieces that play from play time `at`, starting in the recording at `src` (before the loop's end), until play
 * time `until`: the rest of the way to the end of the loop, then the loop again and again.
 */
export function loopPieces(at: number, src: number, loop: LoopRange, until: number): LoopPiece[] {
  const out: LoopPiece[] = []
  let v = at
  let s = Math.min(src, loop.b)
  if (loop.b - loop.a < MIN_LOOP_SEC) return out
  while (v < until) {
    out.push({ at: v, src: s, end: loop.b })
    v += loop.b - s
    s = loop.a
  }
  return out
}

/** Clicks of the beats (song times) in play times v0..v1 of these pieces, as [play time, beat index]. */
export function beatsIn(pieces: LoopPiece[], beats: { t: number }[], v0: number, v1: number): [number, number][] {
  const out: [number, number][] = []
  for (const p of pieces) {
    const w0 = Math.max(v0, p.at)
    const w1 = Math.min(v1, p.at + (p.end - p.src))
    if (w1 <= w0) continue
    const s0 = p.src + (w0 - p.at)
    const s1 = p.src + (w1 - p.at)
    for (let i = firstAtOrAfter(beats, s0); i < beats.length && beats[i].t < s1; i++) out.push([p.at + (beats[i].t - p.src), i])
  }
  return out
}

/** Index of the first item whose `t` is at or after `t`. Items sorted by t. */
function firstAtOrAfter(items: { t: number }[], t: number): number {
  let lo = 0
  let hi = items.length
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (items[mid].t < t) lo = mid + 1
    else hi = mid
  }
  return lo
}

/**
 * A loop made of two picks (beats or sections, in either order), each a span of the song: from the start of the
 * earlier to the end of the later. Its label names the first and the last, or only one when both are the same.
 */
export function joinPicks(first: LoopRange & { label: string }, second: LoopRange & { label: string }): LoopRange & { label: string } {
  const [x, y] = first.a <= second.a ? [first, second] : [second, first]
  const same = x.a === y.a && x.b === y.b
  return { a: x.a, b: Math.max(x.b, y.b), label: same ? x.label : `${x.label} – ${y.label}` }
}
