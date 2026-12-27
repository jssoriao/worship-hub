/** The decisions behind live mode's touch handling (ChartPages): a swipe between songs and the pinch's text steps. */
import { SCALES } from './chart-view'
/** What a finished one-finger swipe asks for: the next or previous song, or nothing. `at` is the sheet it began on. */
export function swipeSong(dx: number, dy: number, at: number, count: number, hasPrev: boolean, hasNext: boolean): 'next' | 'prev' | null {
  if (Math.abs(dx) < 70 || Math.abs(dx) < 1.5 * Math.abs(dy)) return null
  if (dx < 0 && at >= count - 1 && hasNext) return 'next'
  if (dx > 0 && at <= 0 && hasPrev) return 'prev'
  return null
}
/** +1 / -1 when two fingers have moved apart / together enough since `from`, else 0. */
export function pinchStep(from: number, now: number): 1 | -1 | 0 {
  if (!(from > 0)) return 0
  if (now / from > 1.25) return 1
  if (now / from < 0.8) return -1
  return 0
}
/** The text size `by` steps from the step nearest to `now`, kept inside SCALES. */
export function stepScale(now: number, by: 1 | -1): number {
  let i = 0
  SCALES.forEach((s, k) => {
    if (Math.abs(s - now) < Math.abs(SCALES[i] - now)) i = k
  })
  return SCALES[Math.min(SCALES.length - 1, Math.max(0, i + by))]
}
