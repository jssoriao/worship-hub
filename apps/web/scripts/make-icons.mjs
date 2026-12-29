// Builds the web icons from the source art (a 1024 px picture of the app icon on a white page, kept outside the repo).
//   node scripts/make-icons.mjs "<path to the source jpg>"
// Writes brand/app-icon-master.png (full-bleed, no white corners) and the PNGs in src/web/public/.
import { mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import sharp from 'sharp'

const source = process.argv[2]
if (!source) throw new Error('Give the path of the source picture')
const root = fileURLToPath(new URL('../../../', import.meta.url))
const pub = fileURLToPath(new URL('../src/web/public/', import.meta.url))
const NAVY = '#0a162c'
mkdirSync(pub, { recursive: true })

// The tile sits inside the white page; take the inside of its rim. The rim is rounded, so the corners of the crop are
// painted over with the navy of the tile.
const crop = { left: 168, top: 172, width: 680, height: 676 }
const tile = await sharp(source).extract(crop).toBuffer()
const mask = Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="${crop.width}" height="${crop.height}"><rect width="${crop.width}" height="${crop.height}" rx="110" fill="#fff"/></svg>`)
const rounded = await sharp(tile).composite([{ input: mask, blend: 'dest-in' }]).png().toBuffer()
const SIZE = 1024
const scaled = await sharp(rounded).resize({ width: SIZE }).png().toBuffer()
const height = (await sharp(scaled).metadata()).height
const master = await sharp({ create: { width: SIZE, height: SIZE, channels: 3, background: NAVY } })
  .composite([{ input: scaled, left: 0, top: Math.round((SIZE - height) / 2) }])
  .png({ compressionLevel: 9, palette: true, quality: 90 })
  .toBuffer()
await sharp(master).toFile(`${root}brand/app-icon-master.png`)

const square = (size) => sharp(master).resize(size, size).png({ compressionLevel: 9, palette: true, quality: 90 })
await square(32).toFile(`${pub}favicon-32.png`)
await square(192).toFile(`${pub}icon-192.png`)
await square(512).toFile(`${pub}icon-512.png`)
await square(180).toFile(`${pub}apple-touch-icon.png`)
// maskable: the art inside the central 80% on a navy field, so any mask shape keeps all of it
const inner = await square(Math.round(512 * 0.8)).toBuffer()
await sharp({ create: { width: 512, height: 512, channels: 3, background: NAVY } })
  .composite([{ input: inner, left: 51, top: 51 }])
  .png({ compressionLevel: 9, palette: true, quality: 90 })
  .toFile(`${pub}icon-maskable-512.png`)
console.log('icons written')
