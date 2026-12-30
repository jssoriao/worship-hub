// The icons are made from brand/mark.svg and the app draws the same mark in Wordmark.tsx: the hand shape must be the same file's.
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { expect, it } from 'vitest'
const here = import.meta.dirname
const mark = readFileSync(resolve(here, '../../../brand/mark.svg'), 'utf8')
const component = readFileSync(resolve(here, '../src/web/components/Wordmark.tsx'), 'utf8')
it('Wordmark.tsx draws the hand of brand/mark.svg (change both, then run `node scripts/make-icons.mjs`)', () => {
  const svgHand = /<path id="hand" d="([^"]+)"/.exec(mark)?.[1]
  const tsxHand = /const HAND = '([^']+)'/.exec(component)?.[1]
  expect(svgHand).toBeTruthy()
  expect(tsxHand).toBe(svgHand)
})
it('brand/mark.svg has the arch, three ripples and the star', () => {
  expect(mark).toContain('id="arch"')
  expect(mark).toContain('id="star"')
  expect(mark.match(/<g id="ripples"[\s\S]*?<\/g>/)?.[0].match(/<path /g)).toHaveLength(3)
})
