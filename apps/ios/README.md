# Worship Hub for iPhone and iPad

SwiftUI, iOS and iPadOS 26 or later, one app for both. It talks to the same API as the web app (`apps/web`), through a
client generated from `contracts/openapi.json`. What it must do the same way as the Android app: `docs/native-apps.md`.

- `project.yml`: the Xcode project, made with [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`).
  The `.xcodeproj` is not committed.
- `WorshipHub/`: the app (screens, `AppModel`).
- `Packages/WorshipHubKit/`: everything that is not UI. `WorshipHubAPI` is generated at build time by the Swift OpenAPI
  Generator plugin from `openapi.json`, a link to `contracts/openapi.json`; `WorshipHubKit` has the session (Keychain),
  the bearer token middleware and the calls the screens make. It builds and tests on the Mac: `swift test`.

## Run

```sh
cd apps/ios
xcodegen                     # makes WorshipHub.xcodeproj
open WorshipHub.xcodeproj    # the first build asks to trust the OpenAPIGenerator plugin
```

To run on a device, put your signing team in `Config/Local.xcconfig` (not committed): `DEVELOPMENT_TEAM = <team id>`.
A free Apple ID works on your own device (the app then lasts 7 days per install).

From the command line (no Xcode window):

```sh
xcodebuild -project WorshipHub.xcodeproj -scheme WorshipHub -destination 'platform=iOS Simulator,name=iPhone 17' \
  -derivedDataPath build -skipPackagePluginValidation build
cd Packages/WorshipHubKit && swift test
```

## Against the local Worker (simulator)

A Debug build reads two environment variables (Xcode: Product > Scheme > Edit Scheme > Run > Environment, or
`SIMCTL_CHILD_<name>` with `xcrun simctl launch`):

- `WORSHIPHUB_API_URL=http://127.0.0.1:8787`: the local Worker (`pnpm dev:api` in `apps/web`).
- `WORSHIPHUB_TOKEN=<token>`: start signed in, without an emailed code. Run the Worker with `pnpm dev:api --var DEV_LOGIN:on`,
  then take the `set-auth-token` header of
  `curl -i -X POST -H 'content-type: application/json' -d '{"churchId":"<id>","role":"owner"}' http://127.0.0.1:8787/api/auth/dev/sign-in`
  (church ids: `GET /api/dev/people`).

## The iOS check on this Mac

The iOS check (`.github/workflows/ios.yml`) runs on GitHub's Mac runners, which are often busy, or on this Mac while you
work: `scripts/runner` (shared with the Android check), see `docs/native-apps.md`, "This Mac as the CI runner".

## How sign-in works

`POST /api/auth/app/request-code` emails the 6-digit code (no Turnstile: the apps cannot run it; it is limited per address and
per day, see `apps/web/src/api/limits.ts`). `POST /api/auth/sign-in/email-otp` answers with the session token in the
`set-auth-token` header; the app keeps it in the Keychain (this device only) and sends it as `Authorization: Bearer`. The
server may hand out a renewed one on any answer (switching church does), which replaces it. The Keychain outlives the app,
so the first launch after installing starts signed out.

## When the API changes

Run `pnpm contract` in `apps/web` and build: the generated client follows `contracts/openapi.json`, and code that uses a
changed operation stops compiling. `apps/web/src/api/openapi.ts` (`forGenerators`) rewrites two things the generator cannot
read (tuples' `items: false`, and `X or null` that is not a plain type); a request cannot send `null` for such a field.
## Theme (Dark, Light, System)
The app wears the web's two themes. Dark is the default; Appearance (account menu on Songs: Dark, Light, System) is kept on the
device in `UserDefaults` key `worship-hub.theme` and is not cleared at sign-out. A Debug run can force it with the environment
variable `WORSHIPHUB_THEME=dark|light|system` (`SIMCTL_CHILD_WORSHIPHUB_THEME` through `simctl launch`).
- Values: `contracts/theme-tokens.json` is the fixture (the web's `index.css`, resolved to sRGB). `Packages/WorshipHubKit/Sources/WorshipHubTheme/Palette.swift`
  holds the same values as plain Swift; `ThemeTokenTests` fails when any token differs from the fixture, runs the web's contrast
  pairs (text 4.5, other 3) on both themes, and checks the mode names, the launch colour and the logo path reader. To change a colour:
  change the fixture, then `Palette.swift`. Church colours are not used by the app (as before).
- Use: `WorshipHub/Theme/` is the only place a token becomes a colour. A screen writes `Theme.foreground`, `Theme.mutedForeground`,
  `Theme.highlight` (brand as text, readable in both themes), `Theme.destructive`, ...; never `.primary`, `.secondary`, `.red`,
  `Color(...)` or `.tint` as a style. Lists use `.appList()` with `.themedRow()` on rows (`.sheetList()` inside sheets), sheets
  `.presentationBackground { SheetBackground() }`, the main action `.buttonStyle(.primary)`. Navigation and tab bars stay system
  (Liquid Glass); the root view sets the tint and the page behind them.
- Logo and wordmark: `LogoMark` draws the web's hands, star, arch and ripples from `LogoGeometry` in the mark colours of the theme;
  `Wordmark` / `BrandHeader` use Cormorant Bold (`Resources/Fonts`, SIL OFL, listed in `THIRD_PARTY_NOTICES.md`) only for "Worship Hub".
  The app icon is unchanged.
- Check for hard-coded colours (run in `apps/ios`; matches are allowed only in `WorshipHub/Theme/`, `Color.clear`, and the listed exceptions in the task notes):
  `grep -rnE '(^|[^A-Za-z.])Color[.(]|UIColor|\.(red|orange|yellow|green|blue|purple|pink|mint|teal|indigo|cyan|brown|white|black|gray)\b|\.(primary|secondary|tertiary|quaternary)\b|accentColor|\.tint\b|background\.secondary|#colorLiteral|Color\(red' WorshipHub --include='*.swift'`
- Debug launch variables for screenshots: `WORSHIPHUB_SIGNIN=1`, `WORSHIPHUB_STORAGE=1`, plus the existing `WORSHIPHUB_TAB`, `WORSHIPHUB_PRACTICE`, `WORSHIPHUB_PAGE`, `WORSHIPHUB_SHEET`.
- Offline testing: `WORSHIPHUB_SWITCH=<steps>` (comma separated: a church id, `device`, `confirm` for Stop and Switch, `wait` for 2 s) makes
  library choices as taps would; `WORSHIPHUB_OFFLINE_AGE_DAYS=<n>` makes the server's last confirmation n days old (the 14-day lapse).

## TestFlight release

- One time: put your Apple developer team id in `Config/Local.xcconfig` (`DEVELOPMENT_TEAM = <team id>`, not committed), sign in to Xcode
  with the Apple Account of that team (Settings > Accounts), and create the app in App Store Connect with the bundle ID from `project.yml`.
- Each release, from a worktree at `origin/main`: `apps/ios/scripts/release <version>` (same version as Android, see `docs/native-apps.md`).
  It archives, uploads to App Store Connect, writes a "What's new" draft (output folder: `$WH_IOS_DIR`) and tags `ios-v<version>` locally.
  Processing takes 5 to 30 minutes, then add the build to a TestFlight group. Builds expire after 90 days.
- Forking: change `PRODUCT_BUNDLE_IDENTIFIER` in `project.yml` to your own, set your team id in `Config/Local.xcconfig`, then run `xcodegen`.
- The checked-in `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION` are placeholders; the release script sets the real ones.
- Review `scripts/release` (and any change to it) before running it: it signs and uploads under your Apple account.
