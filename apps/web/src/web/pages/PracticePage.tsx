import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { FileMusicIcon, IterationCwIcon } from 'lucide-react'
import { Link, useBlocker, useLocation, useNavigate } from 'react-router'
import { usePlayerSlot } from '../lib/player-slot'
import { audioCache } from '../lib/audio-cache'
import { MAX_TEMPO, MIN_TEMPO, StemEngine, SupersededError, type ClickBeat, type DownloadProgress, type StemInfo } from '../lib/engine'
import { computeMix, families, type MixState } from '../lib/mix'
import { keyName, numberChord, parseKey, shiftKey } from '../lib/chords'
import { MAX_KEY_SHIFT } from '../lib/key-shift'
import { savedTempo, saveTempo, stepTempo } from '../lib/tempo'
import { loadSong as loadSongSettings, saveSong as saveSongSettings } from '../lib/chart-view'
import { describeMusic, fetchLibrary, sourcesFromSong, sourcesFromZip, type LibrarySong, type QualityTier, type SongMusic, type StemSource } from '../lib/sources'
import { useNowPlaying } from '../lib/now-playing-context'
import { sectionItems, useLoop, type LoopItem, type PickKind } from '../lib/loop-context'
import { LoopPanel } from '../components/player/LoopPanel'
import { StemRow } from '../components/StemRow'
import { SongPicker } from '../components/SongPicker'
import { NativeSelect } from '@/components/ui/native-select'
import { Popover } from '../components/Popover'
import { PageHeader } from '../components/PageHeader'
import { Alert } from '@/components/ui/alert'
import { buttonVariants } from '@/components/ui/button'
import { ClickPanel, TempoKeyPanel, ViewPanel } from '../components/player/panels'
import { TransportBar } from '../components/player/TransportBar'
import { BarPaste, ChordGrid, type BarClip } from '../components/player/ChordGrid'
import { EditBar, UnsavedDialog, VersionsDialog } from '../components/player/EditControls'
import { LyricsView } from '../components/player/LyricsView'
import { LyricsEditor } from '../components/player/LyricsEditor'
import { LyricTools } from '../components/player/LyricTools'
import { ShapesView } from '../components/player/ShapesView'
import { StemTimeline, type TimelineStem } from '../components/player/StemTimeline'
import type { Instrument } from '../components/player/ChordShape'
import { fetchAnalysis, fetchAnalysisVersion } from '../lib/analysis-fetch'
import { indexAt, keyAt, numberAnalysis, transposeAnalysis, type ChordLevel, type SongAnalysis } from '../lib/analysis'
import { approveLine, copyBars, retimeLines, copySectionChords, copySectionLyrics, listVersions, removeChordAt, removeSectionAt, retimeWords, saveAnalysis, setChordAt, setKeyAt, setKeyToChord, setSectionAt, type AnalysisVersion } from '../lib/analysis-edit'
import { resolveRows } from '../lib/lyric-layout'
import { lyricChanges } from '../lib/lyric-rows'
import { applyLyricsText, lyricsToText, type TextError } from '../lib/lyrics-text'
import { chartsPath, keyFromAddress, practicePath, resolveSongParam, songFromAddress } from '../lib/address'
import { useChurch } from '../lib/church-context'
import { useIsMobileLayout } from '../lib/layout-context'
import { Hint } from '../components/Hint'

const defaultMix = (): MixState => ({ muted: false, solo: false, volume: 1 })

// Download qualities of a library song (see TIERS in src/cli/lib/song-files.ts).
const TIER_INFO: Record<string, { label: string; hint: string }> = {
  standard: { label: 'Standard', hint: 'Good quality, smaller download.' },
  saver: { label: 'Data saver', hint: 'Smallest download, slightly lower quality.' },
  original: { label: 'Original', hint: 'Full quality (256 kbps) and the largest download. For backing tracks.' },
}
const QUALITY_KEY = 'worship-hub:quality'
/** A key's name moved by some semitones ("A" +2 -> "B"); what it was when it is not a key. */
function shiftedKey(name: string, semitones: number): string {
  const k = parseKey(name)
  return k ? keyName(shiftKey(k, semitones)) : name
}

const CLICK_KEY = 'worship-hub:click'
const PLAYBACK_KEY = 'worship-hub:playback'
const VIEW_KEY = 'worship-hub:practice-view'

type View = 'stems' | 'lyrics' | 'chords' | 'shapes'
interface ViewPrefs {
  view: View
  level: ChordLevel
  instrument: Instrument
  follow: boolean
  /** the Chords view shows the words sung in each beat (off at first) */
  chordLyrics: boolean
  /** chords as Nashville numbers in the song's key (letters at first) */
  numbers: boolean
}
function savedViewPrefs(): ViewPrefs {
  try {
    const v = JSON.parse(localStorage.getItem(VIEW_KEY) ?? 'null') as Partial<ViewPrefs> | null
    return {
      view: v?.view && ['stems', 'lyrics', 'chords', 'shapes'].includes(v.view) ? v.view : 'stems',
      level: v?.level && ['basic', 'simple', 'complex'].includes(v.level) ? v.level : 'simple',
      instrument: v?.instrument === 'piano' ? 'piano' : 'guitar',
      follow: v?.follow !== false,
      chordLyrics: v?.chordLyrics === true,
      numbers: v?.numbers === true,
    }
  } catch {
    return { view: 'stems', level: 'simple', instrument: 'guitar', follow: true, chordLyrics: false, numbers: false }
  }
}

/** The click's settings on this device: off at first. */
/** The key this device last used for a song, as semitones from the recording (-6..+6). */
function savedKey(songId: string): number {
  const t = loadSongSettings(songId).transpose
  const wrapped = t > MAX_KEY_SHIFT ? t - 12 : t < -MAX_KEY_SHIFT ? t + 12 : t
  return Math.max(-MAX_KEY_SHIFT, Math.min(MAX_KEY_SHIFT, wrapped))
}

/** Master volume and repeat on this device: full volume, no repeat at first. */
function savedPlayback(): { volume: number; loop: boolean } {
  try {
    const raw = JSON.parse(localStorage.getItem(PLAYBACK_KEY) ?? 'null') as { volume?: unknown; loop?: unknown } | null
    const volume = typeof raw?.volume === 'number' && raw.volume >= 0 && raw.volume <= 1 ? raw.volume : 1
    return { volume, loop: raw?.loop === true }
  } catch {
    return { volume: 1, loop: false }
  }
}
function savedClick(): { on: boolean; volume: number } {
  try {
    const raw = JSON.parse(localStorage.getItem(CLICK_KEY) ?? 'null') as { on?: unknown; volume?: unknown } | null
    const volume = typeof raw?.volume === 'number' && raw.volume >= 0 && raw.volume <= 1 ? raw.volume : 0.8
    return { on: raw?.on === true, volume }
  } catch {
    return { on: false, volume: 0.8 }
  }
}

/** The song's beats for the click, with the first beat of each bar accented. */
function clickBeats(music: SongMusic | undefined): ClickBeat[] {
  if (!music) return []
  const accents = new Set(music.downbeats)
  return music.beats.map((t, i) => ({ t, accent: accents.has(i) }))
}


/** A song's files on this device. `cached` of `urls.length` are saved; `pinned` means kept on purpose. */
interface OfflineStatus {
  group: string
  urls: string[]
  cached: number
  bytes: number
  pinned: boolean
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))
const megabytes = (bytes: number) => `${Math.round(bytes / 1048576)} MB`

/** The quality this device asked for last. With Data Saver on and no choice yet, the smallest one. */
function preferredTier(): string | undefined {
  try {
    const saved = localStorage.getItem(QUALITY_KEY)
    if (saved) return saved
  } catch {
    // storage blocked: fall through
  }
  return (navigator as { connection?: { saveData?: boolean } }).connection?.saveData ? 'saver' : undefined
}

/**
 * The stem player. The app keeps this page mounted while you look at other pages (see App.tsx), so
 * the song, the mix and the playback carry on while you read a chart.
 */
export default function PracticePage() {
  const nowPlaying = useNowPlaying()
  const engineRef = useRef<StemEngine | null>(null)
  // the loop (shared with the play bar and Charts, loop-context.tsx); a ref for the callbacks that outlive a render
  const { loop, setLoop, picking, anchor, pick, startPicking, cancelPicking } = useLoop()
  const sectionLoopRef = useRef<LoopItem | null>(null)
  useEffect(() => {
    sectionLoopRef.current = loop
  }, [loop])
  const [stems, setStems] = useState<StemInfo[]>([])
  const [mix, setMix] = useState<MixState[]>([])
  const [playing, setPlaying] = useState(false)
  const [pos, setPos] = useState(0)
  const [duration, setDuration] = useState(0)
  const [loading, setLoading] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [title, setTitle] = useState('')
  /** this church's songs with stems; null until the list has loaded */
  const [libraryList, setLibraryList] = useState<LibrarySong[] | null>(null)
  const library = useMemo(() => libraryList ?? [], [libraryList])
  const [notInChurch, setNotInChurch] = useState(false)
  const [songId, setSongId] = useState('')
  const [tiers, setTiers] = useState<QualityTier[]>([])
  const [tier, setTier] = useState<string | null>(null)
  const [buffering, setBuffering] = useState(false)
  const [download, setDownload] = useState<DownloadProgress | null>(null)
  const [offline, setOffline] = useState<OfflineStatus | null>(null)
  const [saving, setSaving] = useState(false)
  const sourcesRef = useRef<StemSource[]>([])
  const [music, setMusic] = useState<SongMusic | undefined>(undefined)
  /** the music of the song being loaded, until it has loaded */
  const nextMusic = useRef<SongMusic | undefined>(undefined)
  const [click, setClick] = useState(savedClick)
  const [playback, setPlayback] = useState(savedPlayback)
  // read when the song ends, from the engine's callback
  const loopRef = useRef(playback.loop)
  // the key the stems sound in, in semitones from the recording; remembered per song on this device
  const [key, setKey] = useState(0)
  const keyRef = useRef(0)
  // the tempo, as a rate of the recording's (1.1 = 10 % faster); remembered per song on this device
  const [tempo, setTempo] = useState(1)
  const tempoRef = useRef(1)
  // chords, beats, sections and timed lyrics, when the song has been analysed
  const [analysis, setAnalysis] = useState<SongAnalysis | null>(null)
  const [prefs, setPrefs] = useState<ViewPrefs>(savedViewPrefs)
  // editing (admins and the owner): changes collect in a draft until saved
  const church = useChurch()
  const mobile = useIsMobileLayout()
  const mayEdit = church.can({ content: ['edit'] })
  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState<SongAnalysis | null>(null)
  // a failed save or a version that would not open; nothing else is written in the edit bar
  const [editError, setEditError] = useState('')
  const [savingEdit, setSavingEdit] = useState(false)
  // the Versions window: open, and what it lists (null while loading)
  const [versionsOpen, setVersionsOpen] = useState(false)
  const [versions, setVersions] = useState<AnalysisVersion[] | null>(null)
  // "Save your changes?" is open (Esc, or another page or song asked to leave)
  const [asking, setAsking] = useState(false)
  const shown = draft ?? analysis
  // what is read while playing: chords and key as they sound (editing shows the recording's own)
  const heard = useMemo(() => (shown && !editing ? transposeAnalysis(shown, key) : shown), [shown, editing, key])
  // what the Stems, Lyrics and Chords views show: letters, or Nashville numbers (also while editing: a number typed in a
  // chord box is turned back into a chord in the song's key, see `chordTyped`). Shapes always draws letters: a diagram
  // needs the chord itself.
  const canNumber = !!shown && parseKey(shown.key) !== null
  const showNumbers = prefs.numbers && canNumber
  const display = useMemo(() => (heard && showNumbers ? numberAnalysis(heard) : heard), [heard, showNumbers])
  /** What a chord box saves: with numbers shown, a number ("6m7", "5/7") becomes the chord in the song's key; a chord name stays. */
  const chordTyped = (text: string, t: number) => {
    // the key in force at that chord (a marker may have changed it)
    const songKey = showNumbers && shown ? parseKey(keyAt(shown, t)) : null
    return (songKey && numberChord(text, songKey)) ?? text
  }
  // Lyrics edit mode: the rows as text. `lyricsText` is what is in the box, `builtText` what the draft reads as; `seenText`
  // is the last `builtText` the box was set from, so the box follows the draft (Tap, Versions) unless it has changes of its own
  const textOf = (a: SongAnalysis) => lyricsToText(resolveRows(showNumbers ? numberAnalysis(a) : a, prefs.level), a)
  const builtText = useMemo(() => (editing && display && prefs.view === 'lyrics' ? lyricsToText(resolveRows(display, prefs.level), display) : ''), [editing, display, prefs.view, prefs.level])
  const [lyricsText, setLyricsText] = useState('')
  const [seenText, setSeenText] = useState('')
  const [textErrors, setTextErrors] = useState<TextError[]>([])
  if (builtText !== seenText) {
    if (lyricsText === seenText) setLyricsText(builtText)
    setSeenText(builtText)
  }
  const textPending = lyricsText !== seenText
  // there is something to save or to lose: a changed draft, or text not applied yet
  const unsaved = draft !== null || textPending
  /** The draft with the text in the box applied; null (and the reasons shown) when the text is refused. */
  const applyText = (): SongAnalysis | null => {
    if (!shown || !display) return null
    const res = applyLyricsText(shown, lyricChanges(display, prefs.level), lyricsText, (a) => lyricChanges(showNumbers ? numberAnalysis(a) : a, prefs.level))
    if (!res.ok) {
      setTextErrors(res.errors)
      setEditError(`Line ${res.errors[0].line}: ${res.errors[0].message}`)
      return null
    }
    setTextErrors([])
    setEditError('')
    setDraft(res.analysis)
    const text = textOf(res.analysis)
    setLyricsText(text)
    setSeenText(text)
    return res.analysis
  }
  const change = (f: (a: SongAnalysis) => SongAnalysis) => {
    if (!shown) return
    setDraft(f(shown))
    setEditError('')
  }
  /** Ends edit mode and drops what was not saved (callers have asked first). */
  // bars copied in the Chords view, waiting to be pasted (edit mode)
  const [barClip, setBarClip] = useState<BarClip | null>(null)
  const endPaste = useCallback(() => setBarClip(null), [])
  const exitEdit = () => {
    setBarClip(null)
    setDraft(null)
    setEditing(false)
    setVersionsOpen(false)
    setVersions(null)
    setEditError('')
    setTextErrors([])
    setLyricsText('')
    setSeenText('')
    setAsking(false)
  }
  /** Esc: leave edit mode, asking first when there are unsaved changes. */
  const leaveEditing = () => (unsaved ? setAsking(true) : exitEdit())
  // Edit mode belongs to the page it was started on: another page, another song or Back asks first when
  // there are unsaved changes (the prompt is the one below), and otherwise just ends it
  const blocker = useBlocker(({ currentLocation, nextLocation }) => unsaved && (currentLocation.pathname !== nextLocation.pathname || currentLocation.search !== nextLocation.search))
  const blocked = blocker.state === 'blocked'
  // closing or reloading the tab with unsaved edits would lose them: let the browser ask first
  useEffect(() => {
    if (!unsaved) return
    const ask = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', ask)
    return () => window.removeEventListener('beforeunload', ask)
  }, [unsaved])
  /** Saves the draft (with the text in the Lyrics box applied first; refused when it does not fit the song); true when it is saved. */
  const saveDraft = async (): Promise<boolean> => {
    const toSave = textPending ? applyText() : draft
    if (!toSave || !songId) return false
    setSavingEdit(true)
    setEditError('')
    try {
      await saveAnalysis(songId, toSave)
      setAnalysis(toSave)
      setDraft(null)
      return true
    } catch (e) {
      setEditError(`Could not save: ${e instanceof Error ? e.message : String(e)}`)
      return false
    } finally {
      setSavingEdit(false)
    }
  }
  /** From "Save your changes?": go on (leave edit mode, and carry on to the page that was asked for). */
  const goOn = () => {
    exitEdit()
    if (blocked) blocker.proceed()
  }
  const stay = () => {
    setAsking(false)
    if (blocked) blocker.reset()
  }
  const showVersions = () => {
    setVersionsOpen(true)
    setVersions(null)
    setEditError('')
    void listVersions(songId).then(setVersions)
  }
  // Esc leaves edit mode, but a box that is open (a chord, a line, a window) takes the Esc first. This listens
  // in the capture phase, before that box handles the key and closes itself, so it can still see that it was open.
  useEffect(() => {
    if (!editing) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented || savingEdit || document.querySelector('[role="dialog"]')) return
      e.preventDefault()
      leaveEditing()
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  })
  useEffect(() => {
    try {
      localStorage.setItem(VIEW_KEY, JSON.stringify(prefs))
    } catch {
      // storage blocked: not remembered
    }
  }, [prefs])

  /** What is saved on this device for the song that is open (null when it cannot be saved). */
  const refreshOffline = useCallback(() => {
    const sources = sourcesRef.current
    const urls = sources.flatMap((s) => (s.url && s.version ? [s.url] : []))
    const group = sources[0]?.cacheGroup
    // only songs whose files all have a fingerprint can be saved (an older manifest has none)
    if (!group || urls.length === 0 || urls.length !== sources.length) return setOffline(null)
    setOffline({ group, urls, ...audioCache.status(group, urls) })
  }, [])

  // one AudioContext for the app's lifetime (iOS limits how many you can create)
  const getEngine = () => {
    if (!engineRef.current) {
      const e = new StemEngine()
      e.onEnded = () => {
        setPos(0)
        // repeat: straight back to the start
        if (loopRef.current) void e.play()
        else setPlaying(false)
      }
      e.onError = (err) => setError(err instanceof Error ? err.message : 'Playback error.')
      // parts of combined stems download when first used
      e.onStemsChange = (infos) => {
        setStems(infos)
        setDuration(e.duration)
      }
      e.onBuffering = setBuffering
      e.onKeyError = () => {
        setKey(0)
        setTempo(1)
        setError('Could not change the key or tempo on this device. Playing as recorded.')
      }
      e.onDownload = (d) => {
        setDownload(d)
        // finished files are saved a moment after they arrive
        if (d.active === 0) setTimeout(refreshOffline, 600)
      }
      engineRef.current = e
      if (import.meta.env.DEV) (window as unknown as { __engine: StemEngine }).__engine = e
    }
    return engineRef.current
  }

  useEffect(() => {
    fetchLibrary(church.id)
      .then((songs) => setLibraryList(songs.filter((s) => s.stems !== false)))
      .catch(() => setLibraryList([]))
  }, [church.id])

  // the click follows its settings, which this device remembers
  useEffect(() => {
    engineRef.current?.setClick(click.on, click.volume)
    try {
      localStorage.setItem(CLICK_KEY, JSON.stringify(click))
    } catch {
      // storage blocked: the setting just is not remembered
    }
  }, [click])

  // master volume and repeat follow their settings, which this device remembers
  useEffect(() => {
    engineRef.current?.setVolume(playback.volume)
    loopRef.current = playback.loop
    try {
      localStorage.setItem(PLAYBACK_KEY, JSON.stringify(playback))
    } catch {
      // storage blocked: the setting just is not remembered
    }
  }, [playback])
  // the key follows its setting, which this device remembers for each song
  useEffect(() => {
    keyRef.current = key
    engineRef.current?.setKey(key)
    if (songId) saveSongSettings(songId, { ...loadSongSettings(songId), transpose: key })
  }, [key, songId])

  useEffect(() => {
    tempoRef.current = tempo
    engineRef.current?.setTempo(tempo)
    if (songId) saveTempo(songId, tempo)
  }, [tempo, songId])
  // playhead ticker
  useEffect(() => {
    if (!playing) return
    let raf = 0
    const tick = () => {
      setPos(engineRef.current?.position ?? 0)
      raf = requestAnimationFrame(tick)
    }
    raf = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(raf)
  }, [playing])

  // tell the nav bar what is playing, so it can show a dot while you are on another page
  const { set: setNowPlaying, setTransport } = nowPlaying
  useEffect(() => {
    setNowPlaying({ title, songId, churchId: church.id, playing })
  }, [setNowPlaying, title, songId, church.id, playing])
  // let the charts follow the playhead and jump to a section
  useEffect(() => {
    setTransport({
      position: () => engineRef.current?.position ?? 0,
      seek: async (t) => {
        // past the end of the loop: the loop ends (as in seekTo)
        const l = sectionLoopRef.current
        if (l && t >= l.b - 1e-3) {
          await engineRef.current?.setLoop(null)
          setLoop(null)
        }
        await engineRef.current?.seek(t)
        setPos(engineRef.current?.position ?? t)
      },
      pause: () => {
        const e = engineRef.current
        if (!e?.isPlaying) return
        e.pause()
        setPos(e.position)
        setPlaying(false)
      },
    })
    return () => setTransport(null)
  }, [setTransport, setLoop])

  // ref mirrors state so rapid taps always build on the latest mix
  const mixRef = useRef<MixState[]>([])
  const updateMix = useCallback((next: MixState[]) => {
    mixRef.current = next
    setMix(next)
    engineRef.current?.applyMix(next)
  }, [])

  /** `restore` reloads the same song (another quality) and puts position, mix and playing back. */
  const loadSong = async (
    songTitle: string,
    getSources: () => Promise<StemSource[]>,
    restore?: { pos: number; playing: boolean; mix: MixState[] },
  ) => {
    setError(null)
    const engine = getEngine() // created inside the user gesture
    engine.setKey(keyRef.current)
    engine.setTempo(tempoRef.current)
    engine.unload()
    if (!restore) {
      setStems([])
      setPos(0)
    }
    setPlaying(false)
    setBuffering(false)
    setDownload(null)
    setLoading('Preparing…')
    try {
      const sources = await getSources()
      sourcesRef.current = sources
      refreshOffline()
      const infos = await engine.load(sources, (d, t, name) =>
        setLoading(name ? `Loading ${d}/${t}: ${name}` : null),
      )
      setStems(infos)
      setMusic(nextMusic.current)
      engine.setBeats(clickBeats(nextMusic.current))
      engine.setClick(click.on, click.volume)
      engine.setVolume(playback.volume)
      updateMix(restore && restore.mix.length === infos.length ? restore.mix : infos.map(defaultMix))
      setDuration(engine.duration)
      setTitle(songTitle)
      if (restore) {
        await engine.seek(restore.pos)
        // the same song in another quality keeps its loop (the engine forgot it when it unloaded)
        if (sectionLoopRef.current) await engine.setLoop(sectionLoopRef.current)
        setPos(engine.position)
        if (restore.playing) {
          setPlaying(true)
          await engine.play()
        }
      }
    } catch (e) {
      if (e instanceof SupersededError) return
      setError(e instanceof Error ? e.message : 'Failed to load song.')
    } finally {
      setLoading(null)
    }
  }

  // On this page the address is the only thing that chooses the song: /practice?song=<id> opens
  // that song, /practice opens none. Picking a song just changes the address (a new history entry,
  // so Back goes to the previous song). The sidebar links here with the song that is open, so
  // coming back from Charts keeps it; reloading or a shared link opens the same song.
  const { pathname, search } = useLocation()
  const playerSlot = usePlayerSlot()
  const navigate = useNavigate()
  const onPracticePage = pathname === '/practice' || pathname.startsWith('/practice/')
  // Charts gets the full mobile play bar too (playing along with a chart); other pages the slim one
  const onChartsPage = pathname === '/charts'
  // Practice stays mounted behind other pages: coming back must not find edit mode still open
  if (editing && !onPracticePage) {
    setEditing(false)
    setDraft(null)
  }
  const wanted = songFromAddress(new URLSearchParams(search).get('song'))
  // the key a service asks for in the address (`&key=`), kept until the song it is for has opened
  const keyAsked = keyFromAddress(new URLSearchParams(search).get('key'))
  const askedKey = useRef<number | null>(null)
  useEffect(() => {
    if (!onPracticePage || keyAsked === null || draft !== null) return
    if (!wanted) return void navigate('/practice', { replace: true }) // a key for no song
    if (songId && songId === wanted) setKey(keyAsked)
    else askedKey.current = keyAsked
    navigate(practicePath(wanted), { replace: true })
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the address asks for a key
  }, [onPracticePage, keyAsked, wanted])
  const onFile = (file: File | undefined) => {
    if (!file) return
    // a zip is not a library song: the address has none (setSongId first, so that is not a "close")
    setSongId('')
    setKey(0)
    setTempo(1)
    if (wanted) navigate('/practice')
    setTiers([])
    setTier(null)
    nextMusic.current = undefined
    setAnalysis(null)
    setDraft(null)
    setEditing(false)
    void loadSong(file.name.replace(/\.zip$/i, ''), () => sourcesFromZip(file))
  }

  /** Fetches the song's manifest for `wanted` quality and remembers which qualities it offers. */
  const librarySources = async (id: string, wanted?: string) => {
    const r = await sourcesFromSong(id, wanted)
    setTiers(r.tiers)
    setTier(r.tier)
    nextMusic.current = r.music
    return r.sources
  }

  /** Loads a library song. Only the address calls this (see below); picking a song changes the address. */
  const openSong = (id: string) => {
    const song = library.find((s) => s.id === id)
    if (!song) return
    setSongId(id)
    // a service asked for its key: that, else what this device last used
    const asked = askedKey.current
    askedKey.current = null
    setKey(asked ?? savedKey(id))
    setTempo(savedTempo(id))
    setAnalysis(null)
    setDraft(null)
    setEditing(false)
    setVersions(null)
    void fetchAnalysis(song.id).then((a) => setAnalysis(a))
    void loadSong(song.title, () => librarySources(song.id, preferredTier()))
  }

  /** Closes the library song: nothing is open. */
  const closeSong = () => {
    engineRef.current?.unload()
    setSongId('')
    setKey(0)
    setTempo(1)
    setStems([])
    setMix([])
    mixRef.current = []
    setPlaying(false)
    setPos(0)
    setDuration(0)
    setTitle('')
    setTiers([])
    setTier(null)
    setMusic(undefined)
    setAnalysis(null)
    setDraft(null)
    setEditing(false)
    setVersions(null)
    setLoading(null)
    setError(null)
    sourcesRef.current = []
    setOffline(null)
  }

  const pickSong = (id: string) => {
    if (id !== wanted) navigate(practicePath(id))
  }
  useEffect(() => {
    if (!onPracticePage) {
      setNotInChurch(false)
      return
    }
    const target = resolveSongParam(wanted, libraryList)
    if (target.kind === 'open') {
      setNotInChurch(false)
      if (target.id !== songId) openSong(target.id)
    } else if (target.kind === 'unknown') {
      // an id from another church (or a stale link): say so and go to a clean /practice
      if (songId) closeSong()
      askedKey.current = null
      setNotInChurch(true)
      navigate('/practice', { replace: true })
    } else if (target.kind === 'none') {
      askedKey.current = null
      if (songId) closeSong()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the address or the library changes
  }, [onPracticePage, wanted, libraryList])

  // switch quality: reload the same song at the same moment, with the same mix, and keep playing
  const onPickQuality = (id: string) => {
    const song = library.find((s) => s.id === songId)
    if (!song || id === tier) return
    try {
      localStorage.setItem(QUALITY_KEY, id)
    } catch {
      // storage blocked: the choice just is not remembered
    }
    const engine = engineRef.current
    const restore = engine && stems.length > 0 ? { pos: engine.position, playing: engine.isPlaying, mix: mixRef.current } : undefined
    void loadSong(song.title, () => librarySources(song.id, id), restore)
  }

  const togglePlay = async () => {
    const engine = engineRef.current
    if (!engine) return
    if (engine.isPlaying) {
      listenUntil.current = null
      engine.pause()
      setPos(engine.position)
      setPlaying(false)
    } else {
      setPlaying(true)
      await engine.play()
    }
  }

  const stop = () => {
    const engine = engineRef.current
    if (!engine) return
    listenUntil.current = null
    engine.stop()
    setPlaying(false)
    setPos(0)
  }
  /** Downloads the whole song (every part) and keeps it on this device, ready to play with no connection. */
  const keepOffline = async () => {
    const engine = engineRef.current
    if (!engine || !offline) return
    setSaving(true)
    setError(null)
    try {
      await audioCache.pin(offline.group) // first, so no cleanup can take it while it downloads
      await engine.loadAll() // every part, completely; each finished file is saved as it lands
      for (let i = 0; i < 40; i++) {
        refreshOffline()
        if (audioCache.status(offline.group, offline.urls).cached === offline.urls.length) break
        await sleep(250)
      }
    } catch (e) {
      setError(`Could not save this song: ${e instanceof Error ? e.message : 'the download failed'}`)
    } finally {
      setSaving(false)
      refreshOffline()
    }
  }

  const removeOffline = async () => {
    if (!offline) return
    await audioCache.remove(offline.group)
    refreshOffline()
  }

  /** A move past the end of the loop ends it (before it, playback runs on into the loop). */
  const leaveLoopFor = async (t: number) => {
    const l = sectionLoopRef.current
    if (!l || t < l.b - 1e-3) return
    await engineRef.current?.setLoop(null)
    setLoop(null)
  }
  // the engine follows the loop; a new song starts without one, and a choice in progress ends
  useEffect(() => {
    const engine = engineRef.current
    if (!engine) return
    void engine.setLoop(loop).then(() => setPos(engine.position))
  }, [loop])
  useEffect(() => {
    setLoop(null)
    cancelPicking()
  }, [songId, title, setLoop, cancelPicking])
  useEffect(() => {
    if (editing) cancelPicking()
  }, [editing, cancelPicking])
  // what is tapped to choose depends on the view and the page: changing either ends the choice
  useEffect(() => {
    cancelPicking()
  }, [prefs.view, pathname, cancelPicking])
  // where "Listen" stops (null = not listening to a line)
  const listenUntil = useRef<number | null>(null)
  const seekTo = async (t: number) => {
    const engine = engineRef.current
    if (!engine) return
    listenUntil.current = null
    await leaveLoopFor(t)
    await engine.seek(t)
    setPos(engine.position)
  }

  /** Starts playing from `t` (to tap along to the lyrics). */
  const playFrom = async (t: number) => {
    await seekTo(t)
    if (!engineRef.current?.isPlaying) await togglePlay()
  }
  const pauseNow = async () => {
    if (engineRef.current?.isPlaying) await togglePlay()
  }
  /** Plays from `t` (starting playback if it is paused) and stops at `end`, to hear a line. */
  const listenFrom = async (t: number, end: number) => {
    await seekTo(t)
    listenUntil.current = end
    if (!engineRef.current?.isPlaying) await togglePlay()
  }
  useEffect(() => {
    if (listenUntil.current === null) return
    if (playing && pos >= listenUntil.current) {
      listenUntil.current = null
      const engine = engineRef.current
      if (!engine?.isPlaying) return
      engine.pause()
      setPos(engine.position)
      setPlaying(false)
    }
  }, [pos, playing])
  const seekFraction = async (f: number) => {
    const engine = engineRef.current
    if (!engine) return
    await engine.seek(f * duration)
    setPos(engine.position)
  }

  const patch = (i: number, p: Partial<MixState>) =>
    updateMix(mixRef.current.map((m, idx) => (idx === i ? { ...m, ...p } : m)))

  const anySolo = mix.some((m) => m.solo)
  const progress = duration > 0 ? pos / duration : 0

  // what is actually heard follows the same rules as the engine (see lib/mix.ts)
  const layout = useMemo(() => stems.map((s) => ({ group: s.group, mix: s.mix })), [stems])
  const family = useMemo(() => families(layout), [layout])
  const { gains, need } = useMemo(
    () => computeMix(layout, mix, stems.map((s) => s.loaded)),
    [layout, mix, stems],
  )

  // group stems by folder, preserving order
  const groups = useMemo(() => {
    const map = new Map<string, number[]>()
    stems.forEach((s, i) => map.set(s.group, [...(map.get(s.group) ?? []), i]))
    return [...map.entries()]
  }, [stems])

  // a part that is covered by its combined stem says so; downloading is shown on the waveform
  const noteFor = (i: number): string | undefined => {
    const f = family.find((fam) => fam.children.includes(i))
    if (f && gains[i] === 0 && gains[f.parent] > 0 && !mix[i]?.muted) return `Heard in ${stems[f.parent].name}`
    return undefined
  }

  // the timeline (wide screens): main stems as rows, parts of a combined stem under it
  const timeline = useMemo(() => {
    const byIndex = new Map<number, TimelineStem>()
    stems.forEach((stem, i) => {
      if (!mix[i]) return
      byIndex.set(i, { index: i, stem, mix: mix[i], audible: gains[i] > 0, waiting: need.includes(i), parts: family.find((f) => f.parent === i)?.children ?? [] })
    })
    const parts = new Set(family.flatMap((f) => f.children))
    const rows = groups.flatMap(([, idxs]) => idxs).filter((i) => !parts.has(i)).flatMap((i) => (byIndex.get(i) ? [byIndex.get(i)!] : []))
    return { rows, byIndex }
  }, [stems, mix, gains, need, family, groups])

  // a combined stem's parts fold under it, closed to start with (as in the timeline); the ones opened are kept for this song
  const [opened, setOpened] = useState<{ song: string; ids: string[] }>({ song: '', ids: [] })
  const openIds = opened.song === songId ? opened.ids : []
  const toggleFold = (id: string) => setOpened({ song: songId, ids: openIds.includes(id) ? openIds.filter((x) => x !== id) : [...openIds, id] })
  const hiddenParts = new Set(family.filter((f) => !openIds.includes(stems[f.parent]?.id)).flatMap((f) => f.children))
  const renderRow = (i: number) => {
    const m = mix[i]
    if (!stems[i] || !m) return null
    const parts = family.find((f) => f.parent === i)
    return (
      <StemRow
        key={stems[i].id}
        stem={stems[i]}
        mix={m}
        audible={gains[i] > 0}
        waiting={need.includes(i)}
        note={noteFor(i)}
        combined={family.some((f) => f.parent === i)}
        part={family.some((f) => f.children.includes(i))}
        compact={mobile}
        fold={parts ? { open: openIds.includes(stems[i].id), onToggle: () => toggleFold(stems[i].id), flagged: parts.children.some((c) => mix[c]?.muted || mix[c]?.solo) } : undefined}
        progress={progress}
        onSeek={seekFraction}
        onPatch={(p) => patch(i, p)}
      />
    )
  }

  const offlineDone = !!offline && offline.pinned && offline.cached === offline.urls.length
  const tierBytes = tiers.find((t) => t.id === tier)?.bytes
  const stemsView = prefs.view === 'stems' || !analysis
  const facts = [
    // tempo and key have their own button in the play bar (with the stems loaded), so they are not repeated here
    describeMusic(music && key !== 0 && music.key ? { ...music, key: shiftedKey(music.key, key) } : music, { key: stems.length === 0, bpm: stems.length === 0 }),
    stems.length > 0 && `${stems.length} stems`,
    anySolo && 'solo active',
    playing && buffering && 'Buffering…',
    !saving && download && download.active > 0 && `Downloading ${Math.round(download.fraction * 100)}%`,
  ]
    .filter(Boolean)
    .join(' · ')
  const barStarts = useMemo(() => (shown ? shown.beats.filter((b) => b.n === 1) : []), [shown])
  const barLabel = barStarts.length > 0 ? `Bar ${Math.max(1, indexAt(barStarts, pos) + 1)} of ${barStarts.length}` : undefined

  const originalKey = parseKey(analysis?.key || music?.key || '')
  // how far the key moved, "+3" or "-2" ("" in the recording's own key)
  const keyMoved = key === 0 ? '' : `${key > 0 ? '+' : ''}${key}`
  const keyText = originalKey ? keyName(shiftKey(originalKey, key)) : keyMoved || 'Key'
  const tempoText = music?.bpm ? `${Math.round(music.bpm * tempo)} bpm` : `${Math.round(tempo * 100)}%`
  // Edit only on the Practice page: elsewhere the play bar follows the song, but there is nothing on screen to edit
  const canEditView = !!shown && mayEdit && onPracticePage && (prefs.view === 'lyrics' || prefs.view === 'chords')
  // the song's chart, one tap from the dock; not while editing (edit mode keeps its hold on navigation)
  const chartLink = songId && !editing ? chartsPath(songId) : undefined
  const clickPanel = <ClickPanel on={click.on} volume={click.volume} onOn={(on) => setClick((c) => ({ ...c, on }))} onVolume={(volume) => setClick((c) => ({ ...c, volume }))} />
  const tempoKeyPanel = (
    <TempoKeyPanel
      tempoText={tempoText}
      tempoChanged={tempo !== 1}
      onTempo={(d) => setTempo(stepTempo(tempo, music?.bpm, d))}
      tempoLowerDisabled={tempo <= MIN_TEMPO + 1e-6}
      tempoHigherDisabled={tempo >= MAX_TEMPO - 1e-6}
      keyText={originalKey && keyMoved ? `${keyText} (${keyMoved})` : keyText}
      keyChanged={key !== 0}
      onKey={(d) => setKey((k) => Math.max(-MAX_KEY_SHIFT, Math.min(MAX_KEY_SHIFT, k + d)))}
      keyLowerDisabled={key <= -MAX_KEY_SHIFT}
      keyHigherDisabled={key >= MAX_KEY_SHIFT}
      onReset={() => {
        setKey(0)
        setTempo(1)
      }}
    />
  )
  const viewPanel = (
    <ViewPanel
      level={prefs.level}
      onLevel={(level) => setPrefs((p) => ({ ...p, level }))}
      instrument={prefs.instrument}
      onInstrument={(instrument) => setPrefs((p) => ({ ...p, instrument }))}
      follow={prefs.follow}
      onFollow={(follow) => setPrefs((p) => ({ ...p, follow }))}
      chordLyrics={prefs.chordLyrics}
      onChordLyrics={(chordLyrics) => setPrefs((p) => ({ ...p, chordLyrics }))}
      numbers={prefs.numbers}
      onNumbers={(numbers) => setPrefs((p) => ({ ...p, numbers }))}
      canNumber={canNumber}
    />
  )
  // the loop: a section with one tap, or Choose on the page (beats in Chords, sections in Lyrics and Charts)
  const loopSections = useMemo(() => (analysis ? sectionItems(analysis.sections, duration) : []), [analysis, duration])
  const pickKind: PickKind | undefined = editing
    ? undefined
    : onChartsPage
      ? 'sections'
      : onPracticePage && prefs.view === 'chords' && analysis && analysis.beats.length > 0
        ? 'beats'
        : onPracticePage && prefs.view === 'lyrics' && loopSections.length > 0
          ? 'sections'
          : undefined
  const [loopOpen, setLoopOpen] = useState(false)
  const canLoop = stems.length > 0 && (loopSections.length > 0 || !!pickKind)
  const loopPanel = (done: () => void) => (
    <LoopPanel sections={loopSections} loop={loop} onLoop={setLoop} pickKind={pickKind} onPick={startPicking} onDone={done} />
  )
  const tools = (
    <>
      {canLoop && (
        <Popover
          label={loop ? `Loop: ${loop.label}` : 'Loop'}
          title="Loop"
          active={!!loop}
          open={loopOpen}
          onOpenChange={setLoopOpen}
          button={<IterationCwIcon aria-hidden="true" className="size-5" />}
        >
          {loopPanel(() => setLoopOpen(false))}
        </Popover>
      )}
      {music && music.beats.length > 0 && (
        <Popover
          label={click.on ? 'Click: on' : 'Click: off'}
          title="Click"
          active={click.on}
          button={
            <svg aria-hidden="true" viewBox="0 0 20 20" className="size-5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" strokeLinecap="round">
              <path d="M7.5 3h5l3.5 14H4z" />
              <path d="M10 13.5 14.5 6" />
              <path d="M6.5 13.5h7" />
            </svg>
          }
        >
          {clickPanel}
        </Popover>
      )}
      {stems.length > 0 && (
        <Popover
          label={`Tempo ${tempoText} · key ${keyText}${originalKey && keyMoved ? ` (${keyMoved})` : ''}`}
          title="Tempo & Key"
          active={key !== 0 || tempo !== 1}
          className="rounded-full border border-input px-3"
          button={
            <span className="flex items-baseline gap-1.5 whitespace-nowrap text-sm tabular-nums">
              <span>{tempoText}</span>
              <span aria-hidden="true" className="text-muted-foreground">·</span>
              <span className="font-semibold">{keyText}</span>
              {originalKey && keyMoved && <span className="text-xs text-highlight">{keyMoved}</span>}
            </span>
          }
        >
          {tempoKeyPanel}
        </Popover>
      )}
      {shown && (
        <Popover
          label="View settings"
          title="View settings"
          button={
            <svg aria-hidden="true" viewBox="0 0 20 20" className="size-5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round">
              <path d="M3 6h9M16 6h1M3 14h3M10 14h7" />
              <circle cx="14" cy="6" r="2" />
              <circle cx="8" cy="14" r="2" />
            </svg>
          }
        >
          {viewPanel}
        </Popover>
      )}
      {chartLink && (
        <Hint text="Open this song's chart">
          <Link to={chartLink} className="flex h-9 items-center gap-1.5 rounded-lg px-2.5 text-sm text-muted-foreground outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring">
            <FileMusicIcon aria-hidden="true" className="size-4" />
            Chart
          </Link>
        </Hint>
      )}
      {canEditView && !editing && (
        <Hint text={prefs.view === 'chords' ? 'Fix chords and sections' : 'Fix the lyrics'}>
          <button
            type="button"
            onClick={() => setEditing(true)}
            className="flex h-9 items-center gap-1.5 rounded-lg px-2.5 text-sm text-muted-foreground outline-none hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring"
          >
            <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round">
              <path d="M13.5 3.5l3 3L7 16H4v-3z" />
            </svg>
            Edit
          </button>
        </Hint>
      )}
    </>
  )
  // Save / Discard / Versions: under the toolbar, and stuck to the top of the window when the page is scrolled
  const editBar =
    shown && editing && (prefs.view === 'lyrics' || prefs.view === 'chords') ? (
      <EditBar
        dirty={unsaved}
        saving={savingEdit}
        error={versionsOpen || asking || blocked ? '' : editError}
        onSave={() => void saveDraft().then((saved) => saved && exitEdit())}
        onDiscard={exitEdit}
        onVersions={showVersions}
        chartReady={!!shown.chartReady}
        onChartReady={(ready) => change((a) => ({ ...a, chartReady: ready || undefined }))}
      >
        {prefs.view === 'chords' ? (
          barClip ? <BarPaste clip={barClip} onDone={endPaste} /> : null
        ) : (
          <LyricTools
            position={pos}
            lines={shown.lines.map((l) => ({ t: l.t, words: l.words.map((w) => w.w) }))}
            blocked={textPending}
            onRetimeLines={(from, taps) => change((a) => retimeLines(a, from, taps))}
            onRetimeWords={(list) => change((a) => list.reduce((b, x) => retimeWords(b, x.index, x.taps), a))}
            onPlayFrom={(t) => void playFrom(t)}
            onPause={() => void pauseNow()}
          />
        )}
      </EditBar>
    ) : null
  // on phones the three controls share one row, so they get smaller there
  const small = `${buttonVariants({ variant: 'outline', size: 'sm' })} max-sm:px-2.5 max-sm:text-xs`
  // nothing chosen or loading: show only a centred search
  const blank = songId === '' && stems.length === 0 && !loading && !error

  const zipButton = (
    <Hint text="Play your own stems from a zip of mp3/wav files">
      <label
        className={`${small} cursor-pointer focus-within:ring-2 focus-within:ring-ring`}
      >
        <svg aria-hidden="true" viewBox="0 0 20 20" className="size-3.5" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
          <path d="M3 6.5A1.5 1.5 0 0 1 4.5 5H8l2 2h5.5A1.5 1.5 0 0 1 17 8.5v6a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 3 14.5z" />
        </svg>
        Open zip
        <input
          type="file"
          accept=".zip,application/zip"
          className="sr-only"
          onChange={(e) => {
            onFile(e.target.files?.[0])
            e.target.value = ''
          }}
        />
      </label>
    </Hint>
  )

  const qualitySelect = songId !== '' && tiers.length > 1 && (
              <>
                <label className="sr-only" htmlFor="quality">
                  Audio quality
                </label>
                <Hint text={tier ? TIER_INFO[tier]?.hint : undefined}>
                  <NativeSelect
                    size="sm"
                    wrapperClassName="!flex-none" className="whitespace-nowrap max-sm:text-xs"
                    id="quality"
                    value={tier ?? ''}
                    disabled={loading !== null}
                    onChange={(e) => onPickQuality(e.target.value)}
                  >
                    {tiers.map((t) => (
                      <option key={t.id} value={t.id}>
                        {TIER_INFO[t.id]?.label ?? t.id}
                        {t.bytes ? ` · ${Math.round(t.bytes / 1048576)} MB` : ''}
                      </option>
                    ))}
                  </NativeSelect>
                </Hint>
              </>
            )
  const offlineButton = songId !== '' && offline && (
              <Hint text={
                  offlineDone
                    ? `Saved on this device (${megabytes(offline.bytes)}); plays with no connection. Tap to remove.`
                    : `Download the whole song${tierBytes ? ` (${megabytes(tierBytes)})` : ''} to play it with no connection.`
                }>
                <button
                  type="button"
                  disabled={saving || loading !== null}
                  onClick={() => {
                    if (!offlineDone) return void keepOffline()
                    if (window.confirm(`Remove this song from the device? It frees ${megabytes(offline.bytes)}.`)) void removeOffline()
                  }}
                  className={`${small} ${offlineDone ? 'border-highlight/50 text-highlight' : ''}`}
                >
                  {saving ? `Saving ${Math.round((download?.fraction ?? 0) * 100)}%` : offlineDone ? 'Offline ✓' : 'Save offline'}
                </button>
              </Hint>
            )

  // the mobile layout has no popovers: the same panels open in sheets, and everything that sat in the toolbar goes into the settings sheet
  const mobileParts = {
    keyText: originalKey && keyMoved ? `${keyText} ${keyMoved}` : keyText,
    keyChanged: key !== 0 || tempo !== 1,
    tempoKey: stems.length > 0 ? tempoKeyPanel : undefined,
    click: music && music.beats.length > 0 ? clickPanel : undefined,
    clickOn: click.on,
    loop: canLoop ? loopPanel : undefined,
    loopOn: !!loop,
    chart: chartLink,
    edit: canEditView && !editing ? () => setEditing(true) : undefined,
    settings: (close: () => void) => (
      <div className="space-y-5">
        {shown && onPracticePage && (
          <section aria-label="View">
            <h3 className="mb-2 text-xs uppercase tracking-wide text-muted-foreground">View</h3>
            {viewPanel}
          </section>
        )}
        {(qualitySelect || offlineButton) && (
          <section aria-label="Song on this device" className="flex flex-wrap items-center gap-2">
            {qualitySelect}
            {offlineButton}
          </section>
        )}
        {onPracticePage && (
        <section aria-label="Song" className="flex flex-wrap items-center gap-2">
          {canEditView && !editing && (
            <button
              type="button"
              onClick={() => {
                close()
                setEditing(true)
              }}
              className={small}
            >
              {prefs.view === 'chords' ? 'Fix chords and sections' : 'Fix the lyrics'}
            </button>
          )}
          {zipButton}
        </section>
        )}
      </div>
    ),
  }
  return (
    <div className={`mx-auto max-w-7xl px-4 pt-3 md:px-6 ${stems.length === 0 ? 'pb-6' : stemsView ? 'pb-48 md:pb-40 lg:pb-3' : 'pb-48 md:pb-40'}`}>
        {/* the title, and once a song is open: the song, its quality, offline, another zip */}
        {/* in edit mode the whole top bar goes (title, sidebar button, song controls): the edit bar takes its place */}
        {!editing && (
        <PageHeader
          title="Practice"
          actions={
            !blank && (
              <>
          {library.length > 0 && <SongPicker songs={library} value={songId} onPick={pickSong} className="w-full min-w-0 sm:w-72 lg:w-80" />}
          <div className="flex w-full items-center gap-1.5 sm:ml-auto sm:w-auto [&>*]:flex-1 sm:[&>*]:flex-none">
            {!mobile && (
              <>
                {qualitySelect}
                {offlineButton}
                {zipButton}
              </>
            )}
          </div>
              </>
            )
          }
        />
        )}
        {notInChurch && wanted === '' && (
          <Alert className="mt-3">That song is not in this church.</Alert>
        )}
        {/* nothing open yet: just the search, centred, with the zip as a quiet alternative */}
        {blank && (
          <div className="mx-auto mt-[18dvh] flex max-w-md flex-col items-center gap-3 text-center">
            <p className="text-lg font-medium text-muted-foreground">What are we practising?</p>
            {library.length > 0 && <SongPicker songs={library} value={songId} onPick={pickSong} className="w-full" />}
            <div className="flex items-center gap-2 text-xs text-muted-foreground">
              {library.length > 0 && <span>or</span>}
              {zipButton}
            </div>
          </div>
        )}


        {loading && <p role="status" className="mt-3 text-sm text-muted-foreground">{loading}</p>}
        {error && (
          <Alert variant="destructive" className="mt-3">
            {error}
          </Alert>
        )}

        {stems.length > 0 && (
          <>
            {stemsView && (
              <div className="hidden lg:block">
                <StemTimeline
                  rows={timeline.rows}
                  byIndex={timeline.byIndex}
                  duration={duration}
                  position={pos}
                  onSeek={(t) => void seekTo(t)}
                  onPatch={patch}
                  analysis={display}
                  level={prefs.level}
                />
              </div>
            )}
            {stemsView && (
              <div className={`mx-auto mt-3 max-w-2xl lg:hidden ${mobile ? 'space-y-2' : 'space-y-3'}`}>
                {groups.map(([group, idxs]) => {
                  // a group with a combined stem leads with that row, so it needs no heading of its own
                  const hasCombined = family.some((f) => idxs.includes(f.parent))
                  return (
                    <div key={group || 'root'}>
                      {group && !hasCombined && <h2 className="mb-1 px-1 text-xs uppercase tracking-wide text-muted-foreground">{group}</h2>}
                      <ul className={mobile ? '' : 'space-y-2'}>{idxs.filter((i) => !hiddenParts.has(i)).map(renderRow)}</ul>
                    </div>
                  )
                })}
              </div>
            )}

            {editBar}
            <VersionsDialog
              open={versionsOpen}
              versions={versions}
              error={editError}
              onClose={() => setVersionsOpen(false)}
              onOpenVersion={(file) =>
                void fetchAnalysisVersion(songId, file).then((a) => {
                  if (!a) return setEditError('Could not open that version')
                  setEditError('')
                  setTextErrors([])
                  setDraft(a)
                  const text = textOf(a)
                  setLyricsText(text)
                  setSeenText(text)
                  setVersionsOpen(false)
                })
              }
            />
            {savingEdit && (
              <div role="status" aria-live="polite" className="fixed inset-0 z-[100] grid place-items-center bg-background/50 backdrop-blur-sm">
                <div className="flex items-center gap-3 rounded-2xl border bg-card px-5 py-3 text-sm shadow-xl shadow-scrim">
                  <span aria-hidden="true" className="size-5 animate-spin rounded-full border-2 border-foreground/30 border-t-foreground" />
                  Saving…
                </div>
              </div>
            )}
            <UnsavedDialog open={asking || blocked} saving={savingEdit} error={editError} onSave={() => void saveDraft().then((saved) => saved && goOn())} onDiscard={goOn} onCancel={stay} />
            {display && prefs.view === 'lyrics' && editing && (
              <LyricsEditor
                analysis={shown ?? display}
                text={lyricsText}
                applied={seenText}
                onText={(text) => {
                  setLyricsText(text)
                  setTextErrors([])
                  setEditError('')
                }}
                errors={textErrors}
                onApply={() => void applyText()}
                onListen={(t, end) => void listenFrom(t, end)}
                onApprove={(i) => change((a) => approveLine(a, i))}
                onCopyLyrics={(from, to) => change((a) => copySectionLyrics(a, from, to))}
              />
            )}
            {display && prefs.view === 'lyrics' && !editing && (
              <LyricsView
                analysis={display}
                level={prefs.level}
                position={pos}
                onSeek={(t) => void seekTo(t)}
                follow={prefs.follow && playing}
                onStartEdit={canEditView ? () => setEditing(true) : undefined}
                loop={loop}
                picking={picking === 'sections'}
                anchor={anchor}
                onPick={pick}
                end={duration}
              />
            )}
            {display && prefs.view === 'chords' && (
              <ChordGrid
                analysis={display}
                level={prefs.level}
                position={pos}
                onSeek={(t) => void seekTo(t)}
                follow={prefs.follow && playing && !editing}
                editing={editing}
                lyrics={prefs.chordLyrics}
                onChord={(t, name) => change((a) => setChordAt(a, t, chordTyped(name, t)))}
                onKey={(t, k) => change((a) => setKeyAt(a, t, k))}
                onKeyOfChord={(t) => change((a) => setKeyToChord(a, t))}
                numbers={showNumbers}
                onRemoveChord={(t) => change((a) => removeChordAt(a, t))}
                onSection={(t, label) => change((a) => (label === null ? removeSectionAt(a, t) : setSectionAt(a, t, label)))}
                onCopySection={(from, to) => change((a) => copySectionChords(a, from, to))}
                clipboard={editing ? barClip : null}
                onCopyBars={setBarClip}
                onPasteBars={(to) => barClip && change((a) => copyBars(a, barClip.from, barClip.count, to))}
                loop={loop}
                picking={picking === 'beats' && !editing}
                anchor={anchor}
                onPick={pick}
                end={duration}
              />
            )}
            {heard && prefs.view === 'shapes' && <ShapesView analysis={heard} level={prefs.level} instrument={prefs.instrument} position={pos} onSeek={(t) => void seekTo(t)} />}

            {playerSlot &&
              createPortal(
                <TransportBar
                  title={title}
                  facts={facts}
                  playing={playing}
                  buffering={buffering}
                  position={pos}
                  duration={duration}
                  onToggle={() => void togglePlay()}
                  onSeek={(t) => void seekTo(t)}
                  onStop={stop}
                  loop={playback.loop}
                  onLoop={(loop) => setPlayback((p) => ({ ...p, loop }))}
                  volume={playback.volume}
                  onVolume={(volume) => setPlayback((p) => ({ ...p, volume }))}
                  bar={barLabel}
                  // no view tabs in edit mode: it belongs to the page it was started on
                  view={analysis && !editing ? prefs.view : undefined}
                  onView={(view) => setPrefs((p) => ({ ...p, view }))}
                  tools={tools}
                  mobile={mobileParts}
                  // away from Practice: the views make no sense, and the title leads back
                  onPracticePage={onPracticePage}
                  slim={!onPracticePage && !onChartsPage}
                />,
                playerSlot,
              )}
          </>
        )}
    </div>
  )
}
