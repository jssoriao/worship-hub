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

The iOS check (`.github/workflows/ios.yml`) runs on GitHub's Mac runners, which are often busy. While you work, this Mac can
run it instead, as a separate `ghrunner` macOS user (no access to your files; it uses the installed Xcode). Pull requests
from forks never run here, and the repo asks for approval before any outside contributor's workflow runs.

Once:

```sh
sudo sysadminctl -addUser ghrunner -fullName "GitHub runner"
sudo dscl . -passwd /Users/ghrunner "$(openssl rand -base64 24)"         # a password nobody knows: nobody logs in as it
sudo dscl . create /Users/ghrunner IsHidden 1                              # not on the login screen
apps/ios/scripts/runner setup                                              # downloads (87 MB), checks and registers it
```

Then `apps/ios/scripts/runner on` when you start and `apps/ios/scripts/runner off` when you stop (`status` says which).
While it is on, the check waits for this Mac: turn it off before you close the lid for long.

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
