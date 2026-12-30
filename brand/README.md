# Brand
The logo mark: two raised hands around a four-point star, the arch between them (the W), and three ripples under it, in warm gold
on deep navy. It was drawn from the first app icon (painted art) and no longer has the cross of that art.
- `mark.svg`: the mark, the one source. Dark-theme colours. The in-app drawing is `apps/web/src/web/components/Wordmark.tsx` (`LogoMark`,
  with theme colours); a test checks that both use the same hand shape.
- `app-icon.png`: the icon, 1024 x 1024, full bleed on the navy gradient (what stores and docs show; each platform gives it its own shape).
- `app-icon-foreground.png`: the mark alone on transparent (the iOS layer).
- `icon.png`: the icon as a rounded tile on a transparent background (docs).
Everything is made by `node apps/web/scripts/make-icons.mjs` (run in `apps/web`; needs `pnpm install` for `sharp`). It writes these files,
the web icons in `apps/web/src/web/public/` (`favicon-32.png`, `icon-192.png`, `icon-512.png`, `icon-maskable-512.png`, `apple-touch-icon.png`;
`favicon.svg` is drawn by hand from the same shapes), the iOS layer (`apps/ios/WorshipHub/AppIcon.icon/Assets/art.png`, on a navy gradient fill
set in `icon.json`) and the Android adaptive icon layers (`drawable-nodpi/ic_launcher_background.png`, `ic_launcher_foreground.png` and the
one-colour `ic_launcher_monochrome.png` that Android 13+ tints for themed icons; the mark is smaller there because launchers crop to a circle).
A new icon: change `mark.svg`, run the script, rebuild both apps.
