/**
 * How a chart is shown. Columns, chord style and text size are the same for every song on this
 * device; key and capo are remembered per song.
 */
import { chordNumber, keyName, numberChord, parseKey, prefersFlats, shiftKey, transposeChord, type Key } from './chords'

export type ColumnsSetting = 'auto' | 1 | 2
export type Paper = 'light' | 'dark'
export interface ViewSettings {
  columns: ColumnsSetting
  numbers: boolean
  /** text size, 1 = normal; 'fit' = the largest that shows the whole chart at once */
  scale: number | 'fit'
  paper: Paper
}
export interface SongSettings {
  /** semitones from the chart's key */
  transpose: number
  capo: number
}

/** The frame of a section on a sheet (also used to measure it, so both must match). */
export const SECTION_CLASS = 'border-l-2 pl-[0.6em]'

const VIEW_KEY = 'worship-hub:chart-view'
/** where the live view keeps its own look (text size, chords or numbers, paper), apart from the Charts page's */
export const LIVE_VIEW_KEY = 'worship-hub:live-view'
const songKey = (id: string) => `worship-hub:chart:${id}`
/** text sizes A− / A+ step through */
export const SCALES = [0.6, 0.7, 0.8, 0.9, 1, 1.15, 1.3, 1.5, 1.75, 2, 2.3]

function read<T>(key: string): Partial<T> {
  try {
    return (JSON.parse(localStorage.getItem(key) ?? 'null') as Partial<T> | null) ?? {}
  } catch {
    return {}
  }
}
function write(key: string, value: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // storage blocked: the setting just is not remembered
  }
}

export function loadView(key: string = VIEW_KEY): ViewSettings {
  const v = read<ViewSettings>(key)
  return {
    columns: v.columns === 1 || v.columns === 2 ? v.columns : 'auto',
    numbers: v.numbers === true,
    scale: typeof v.scale === 'number' && SCALES.includes(v.scale) ? v.scale : 'fit',
    paper: v.paper === 'dark' ? 'dark' : 'light',
  }
}
export const saveView = (v: ViewSettings, key: string = VIEW_KEY) => write(key, v)

export function loadSong(id: string): SongSettings {
  const s = read<SongSettings>(songKey(id))
  const int = (n: unknown, lo: number, hi: number) => (typeof n === 'number' && Number.isInteger(n) && n >= lo && n <= hi ? n : 0)
  return { transpose: int(s.transpose, -11, 11), capo: int(s.capo, 0, 11) }
}
export function saveSong(id: string, s: SongSettings) {
  if (s.transpose === 0 && s.capo === 0) {
    try {
      localStorage.removeItem(songKey(id))
    } catch {
      // ignore
    }
  } else write(songKey(id), s)
}

/**
 * What a chart shows for its chords and key, given the settings. `show(chord, key)` takes the key a chord counts from
 * (a chart with key changes: the key in force, as the chart writes it); without it the chart's own key.
 */
export function chordDisplay(chartKey: string, song: SongSettings, view: ViewSettings) {
  const original: Key | null = parseKey(chartKey)
  // the key it sounds in, and the shapes played with a capo
  const sounding = original ? shiftKey(original, song.transpose) : null
  const shapes = sounding ? shiftKey(sounding, -song.capo) : null
  const shapeShift = song.transpose - song.capo
  const show = (chord: string, key?: string) => {
    const from = (key ? parseKey(key) : null) ?? original
    const spelled = from && from !== original ? shiftKey(shiftKey(from, song.transpose), -song.capo) : shapes
    // each chord is shown by the setting, whether it was typed as a letter or as a number; "5-G" is two chords, one dash apart;
    // text that is neither (a chord that cannot be read) stays as typed
    const one = (part: string) => {
      if (view.numbers && from) return chordNumber(part, from)
      // a number typed in the text is a chord in the key it counts from, then it moves like any other
      const named = from ? (numberChord(part, from) ?? part) : part
      return transposeChord(named, shapeShift, prefersFlats(spelled, named))
    }
    return chord.split('-').map(one).join('-')
  }
  /** The name of a key change's new key as it sounds now (moved with the chart's key). */
  const tag = (key: string) => {
    const k = parseKey(key)
    return k ? keyName(shiftKey(k, song.transpose)) : key
  }
  return { original, sounding, shapes, show, tag, canNumber: original !== null }
}
