import { useEffect, useRef, useState } from 'react'
import { useThemeMode } from '../lib/theme-context'

interface Props {
  peaks: number[]
  /** 0..1 playback progress */
  progress: number
  height?: number
  dim?: boolean
  onSeek?: (fraction: number) => void
}

export function Waveform({ peaks, progress, height = 48, dim = false, onSeek }: Props) {
  const ref = useRef<HTMLCanvasElement>(null)
  // the colours are read from the page's tokens, so a theme change draws it again
  const { theme } = useThemeMode()
  // The canvas is drawn at its on-screen width, which changes when the window is resized and is 0
  // while the page is hidden. Watching it redraws the waveform as soon as it has a real size.
  const [width, setWidth] = useState(0)

  useEffect(() => {
    const canvas = ref.current
    if (!canvas) return
    const watch = new ResizeObserver(() => setWidth(canvas.clientWidth))
    watch.observe(canvas)
    return () => watch.disconnect()
  }, [])

  useEffect(() => {
    const canvas = ref.current
    if (!canvas || width === 0) return
    const dpr = window.devicePixelRatio || 1
    const w = width
    const h = height
    canvas.width = Math.floor(w * dpr)
    canvas.height = Math.floor(h * dpr)
    const g = canvas.getContext('2d')!
    g.scale(dpr, dpr)
    g.clearRect(0, 0, w, h)
    // the played part in the church's brand colour (the --highlight token), the rest neutral
    const style = getComputedStyle(canvas)
    const brand = style.getPropertyValue('--highlight').trim() || '#f8d08e'
    const neutral = style.getPropertyValue('--muted-foreground').trim() || '#b9c2d3'
    const n = peaks.length
    const barW = w / n
    const mid = h / 2
    for (let i = 0; i < n; i++) {
      const played = (i + 0.5) / n <= progress
      g.fillStyle = played ? brand : neutral
      g.globalAlpha = played ? (dim ? 0.45 : 1) : dim ? 0.3 : 0.65
      const bh = Math.max(1, peaks[i] * h * 0.95)
      g.fillRect(i * barW, mid - bh / 2, Math.max(1, barW - 0.5), bh)
    }
  }, [peaks, progress, height, dim, width, theme])

  return (
    <canvas
      ref={ref}
      style={{ width: '100%', height }}
      className={onSeek ? 'cursor-pointer touch-none' : ''}
      onPointerDown={(e) => {
        if (!onSeek) return
        const r = e.currentTarget.getBoundingClientRect()
        onSeek(Math.min(Math.max((e.clientX - r.left) / r.width, 0), 1))
      }}
    />
  )
}
