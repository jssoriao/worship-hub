import { createContext, useContext } from 'react'

/**
 * Where the Practice page draws its play bar: an element docked to the bottom of the app, outside the
 * (sometimes hidden) Practice page, so the compact player stays on every page while a song is open.
 * Null until the shell has mounted it.
 */
export const PlayerSlotContext = createContext<HTMLElement | null>(null)

export const usePlayerSlot = () => useContext(PlayerSlotContext)
/**
 * A full-screen chart tells the shell it covers the app (true) and when it stops (false). The dock then sits over the
 * chart, hidden, with a handle at the bottom edge that shows and hides the play bar.
 */
export const ChartFullContext = createContext<(full: boolean) => void>(() => {})
export const useChartFull = () => useContext(ChartFullContext)
