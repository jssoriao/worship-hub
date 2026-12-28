/**
 * Units. Money is whole mills (1 mill = $0.001): providers bill in fractions of a cent, so cents would hide margin.
 * A credit is a whole number. A billing period is a UTC calendar month. See docs/credits.md.
 */
export const MILLS_PER_DOLLAR = 1000
export const BPS = 10_000

/** Whole mills for a dollar amount (rounded to the nearest mill). */
export const mills = (dollars: number): number => Math.round(dollars * MILLS_PER_DOLLAR)
export const dollarsOf = (millsAmount: number): string => `$${(millsAmount / MILLS_PER_DOLLAR).toFixed(3)}`

/** Seconds of audio, rounded up to whole seconds (never below 1). */
export const startedSeconds = (seconds: number): number => Math.max(1, Math.ceil(seconds))
/** Minutes of audio billed as started minutes (never below 1). */
export const startedMinutes = (seconds: number): number => Math.max(1, Math.ceil(seconds / 60))

/** The first moment of the UTC calendar month `now` is in. */
export const monthStartUtc = (now: Date): Date => new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), 1))
/** The first moment of the next UTC calendar month. */
export const nextMonthStartUtc = (now: Date): Date => new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + 1, 1))
/** "2026-11" */
export const monthLabel = (now: Date): string => `${now.getUTCFullYear()}-${String(now.getUTCMonth() + 1).padStart(2, '0')}`
