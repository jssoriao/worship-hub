// Builds every app icon from the vector mark in brand/mark.svg (nothing else is needed):
//   node scripts/make-icons.mjs
// Writes:
//   brand/app-icon.png              the icon, full bleed, 1024 px (what stores and docs show; the apps give it their own shape)
//   brand/app-icon-foreground.png   the mark alone on transparent, 1024 px (the iOS layer)
//   brand/icon.png                  the icon as a rounded tile on transparent (docs)
//   apps/web/src/web/public/        favicon-32.png, icon-192.png, icon-512.png, icon-maskable-512.png, apple-touch-icon.png
//   apps/ios/.../AppIcon.icon/Assets/art.png                       the iOS foreground layer (the navy is the icon's fill)
//   apps/android/.../drawable-nodpi/ic_launcher_background.png     the adaptive icon's navy
//   apps/android/.../drawable-nodpi/ic_launcher_foreground.png     the adaptive icon's mark (drawn smaller: launchers crop to a circle)
//   apps/android/.../drawable-nodpi/ic_launcher_monochrome.png     the one-colour layer Android 13+ tints for themed icons
import { mkdirSync, readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import sharp from 'sharp'

const root = fileURLToPath(new URL('../../../', import.meta.url))
const at = (path) => `${root}${path}`
const mark = readFileSync(at('brand/mark.svg'), 'utf8')
// the mark's own pieces, read from the file so there is one source
const body = mark.slice(mark.indexOf('<defs>'), mark.lastIndexOf('</svg>'))
const withoutRipples = body.replace(/<g id="ripples"[\s\S]*?<\/g>/, '')
const flat = (color) =>
  body
    .replace(/<defs>[\s\S]*?<\/defs>/, '')
    .replace(/<circle id="halo"[^>]*\/>/, '')
    .replace(/url\(#gold\)/g, color)
    .replace(/fill="#fff3c8"/, `fill="${color}"`)

const NAVY = '#0a162c'
/** The mark, `width` px wide, centred on a `size` px square; `art` is the mark's inner SVG. */
const placed = (art, size, width, up = 0) => {
  const height = (width * 530) / 512
  return `<svg x="${(size - width) / 2}" y="${(size - height) / 2 - up}" width="${width}" height="${height}" viewBox="0 20 512 530" fill="none">${art}</svg>`
}
const backdrop = (size) =>
  `<defs><radialGradient id="bg" cx="50%" cy="34%" r="75%"><stop offset="0" stop-color="#16315c"/><stop offset=".55" stop-color="#0d1f3d"/><stop offset="1" stop-color="${NAVY}"/></radialGradient></defs>` +
  `<rect width="${size}" height="${size}" fill="url(#bg)"/>`
const svg = (size, inner, radius = 0) => `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}">${radius ? `<clipPath id="r"><rect width="${size}" height="${size}" rx="${radius}"/></clipPath><g clip-path="url(#r)">${inner}</g>` : inner}</svg>`
const png = (source, size) => sharp(Buffer.from(source), { density: 288 }).resize(size, size).png({ compressionLevel: 9 })

mkdirSync(at('brand'), { recursive: true })
mkdirSync(at('apps/web/src/web/public'), { recursive: true })

// full-bleed icon: the mark ~74% wide (the hand tips stay inside iOS's rounded square)
const full = (size, width = 760, art = body) => svg(size, backdrop(size) + placed(art, size, (width * size) / 1024, (14 * size) / 1024))
await png(full(1024), 1024).toFile(at('brand/app-icon.png'))
await png(svg(1024, placed(body, 1024, 780, 14)), 1024).toFile(at('brand/app-icon-foreground.png'))
await png(svg(1024, backdrop(1024) + placed(body, 1024, 760, 14), 230), 1024).toFile(at('brand/icon.png'))

// web
const pub = at('apps/web/src/web/public/')
await png(full(32, 760, withoutRipples), 32).toFile(`${pub}favicon-32.png`)
await png(full(192), 192).toFile(`${pub}icon-192.png`)
await png(full(512), 512).toFile(`${pub}icon-512.png`)
await png(full(180), 180).toFile(`${pub}apple-touch-icon.png`)
// maskable: any mask shape may crop to the central 80%, so the mark stays well inside it
await png(full(512, 520), 512).toFile(`${pub}icon-maskable-512.png`)

// iOS: the foreground layer only; the navy is the icon's fill (AppIcon.icon/icon.json)
await png(svg(1024, placed(body, 1024, 780, 14)), 1024).toFile(at('apps/ios/WorshipHub/AppIcon.icon/Assets/art.png'))

// Android: the adaptive icon layer is 108 dp and launchers show the central 66 dp (a circle at most), so the mark is smaller
const droid = at('apps/android/app/src/main/res/drawable-nodpi/')
mkdirSync(droid, { recursive: true })
await png(svg(512, backdrop(512)), 512).toFile(`${droid}ic_launcher_background.png`)
await png(svg(512, placed(body, 512, 262, 8)), 512).toFile(`${droid}ic_launcher_foreground.png`)
await png(svg(512, placed(flat('#ffffff'), 512, 262, 8)), 512).toFile(`${droid}ic_launcher_monochrome.png`)
console.log('icons written')
