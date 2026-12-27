import { useCallback, useMemo, useState, type ReactNode } from 'react'
import { joinPicks } from './loop'
import { LoopContext, type LoopItem, type PickKind } from './loop-context'

/**
 * The loop of the open song, shared by Practice (which plays it), the play bar and Charts (which choose it). It is not
 * remembered: the Practice page clears it when the song changes.
 */
export function LoopProvider({ children }: { children: ReactNode }) {
  const [loop, setLoop] = useState<LoopItem | null>(null)
  const [picking, setPicking] = useState<PickKind | null>(null)
  const [anchor, setAnchor] = useState<LoopItem | null>(null)
  const startPicking = useCallback((kind: PickKind) => {
    setPicking(kind)
    setAnchor(null)
  }, [])
  const cancelPicking = useCallback(() => {
    setPicking(null)
    setAnchor(null)
  }, [])
  const pick = useCallback(
    (item: LoopItem) => {
      if (!anchor) return setAnchor(item)
      setLoop(joinPicks(anchor, item))
      setPicking(null)
      setAnchor(null)
    },
    [anchor],
  )
  const value = useMemo(() => ({ loop, setLoop, picking, anchor, startPicking, cancelPicking, pick }), [loop, picking, anchor, startPicking, cancelPicking, pick])
  return <LoopContext.Provider value={value}>{children}</LoopContext.Provider>
}
