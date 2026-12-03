/** "Key A": where a new key starts (a key marker), in the Chords and Lyrics views. */
export function KeyTag({ marker, className = '' }: { marker?: { key: string }; className?: string }) {
  return marker ? <span className={`rounded bg-primary/25 px-1 text-[11px] font-medium leading-4 text-white ${className}`}>Key {marker.key}</span> : null
}
