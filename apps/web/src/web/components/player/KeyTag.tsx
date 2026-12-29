/**
 * "Key A": where a new key starts (a key marker). `player` is the chip of the Chords and Lyrics views; `sheet` is
 * for a chart, in the sheet's own chord colour and size.
 */
export function KeyTag({ marker, className = '', tone = 'player' }: { marker?: { key: string }; className?: string; tone?: 'player' | 'sheet' }) {
  if (!marker) return null
  const look =
    tone === 'sheet'
      ? 'mr-[0.4em] bg-(--chord)/15 px-[0.4em] text-[0.8em] font-bold leading-tight text-(--chord)'
      : 'bg-primary/25 px-1 text-[11px] font-medium leading-4 text-foreground'
  return <span className={`rounded ${look} ${className}`}>Key {marker.key}</span>
}
