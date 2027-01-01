# Worship Hub for Android

Kotlin, Jetpack Compose and Material 3. Android 10 (API 29) and up. The screens, words and rules are the ones in
`docs/native-apps.md`, shared with the iOS app.

## Modules

- `api`: the client, generated from `contracts/openapi.json` at build time (OpenAPI Generator, `kotlin` with OkHttp and
  kotlinx.serialization). The generator reads OpenAPI 3.1 only in part, so `api/build.gradle.kts` smooths a copy of the spec
  first (`const`, empty `additionalProperties`, `propertyNames`, `default: {}`) and maps numbers to `Double`. Song files
  whose arrays mean something per position (`analysis.json`, stem manifests) stay plain JSON and are read by hand.
- `music`: chords, keys, Nashville numbers, ChordPro charts and the analysis sheet, ported from the web's rules. Plain
  Kotlin. Its tests read `contracts/golden/chords.json` and must answer the same as the web for every case.
- `kit`: the API as the app uses it (sign-in, churches, songs, services), the bearer token and the errors people see.
  Plain Kotlin, tested against a fake server.
- `app`: the Android app.
## Songs on this device
No account needed. Each song is a folder in the app's files directory, `files/device/<id>/` (`song.json`, `stems/`,
`chart.pro`; the beats are inside `song.json`), managed by kit `DeviceLibrary`; the app's cache never holds them. Importing (`screens/Import.kt`,
kit `ZipImport`, `ImportRules`, `ImportBudget`) takes a folder or audio files from the system picker, or a zip opened or
shared to the app; every name, size and signature is checked (limits in `docs/native-apps.md`) and the copy is staged and
moved into place. The About sheet of a device song opens Edit Song Info, the chart entries (Edit or Write, Replace or Add, Remove), beat and chords rows and Delete Song. The ChordPro
editor (`screens/ChartEditor.kt`; text rules in `music/ChartText.kt`, `ChartFile.kt`) edits device songs only: church songs are read-only (`kit/ChartEditPolicy.kt`). Chords come only from a chords JSON file (`music/ChordsFile.kt`, kept as `analysis.json`). Beats come only from a beat-grid JSON file (`music/BeatFile.kt`, the zip or folder import, or "Add Beat File..." in `screens/BeatFileUi.kt`). Storage lists device songs apart from the church stems in the cache. A beat file is read by `BeatFile` (one reader, `BeatFileFormat` objects for formats; at most 2 MiB, strict UTF-8 JSON, `schemaVersion` 1); an import finds one at the top level or in a `stems` folder of a zip or folder, and the result is stored in `song.json`. There is no beat editor. The whole app is excluded from backup (`allowBackup=false`), so device songs do not come back after a reinstall. The differences from iOS are listed in `docs/native-apps.md`, "Android and the shared standalone rules".
`MainActivity` (the launcher and the zip share filters) and `PlaybackService` (Media3's session filter, so the system controls reach it; other apps' controllers may only play, pause and seek) are the only exported components.

Every stem must land on the same sample as the others. `DecodedStem` decodes with the system's codecs and places each
block by its time: an MP3 through its own frame index (only the encoder's delay from the LAME tag is dropped: Android's
decoder already leaves out its own), other formats through the system's reader, whose AAC times already leave out the
encoder's priming (so the decoder is told there is none and trims nothing). Checked with a click track in WAV, MP3, M4A
and FLAC: all four land on the sample ffmpeg's decode gives, read straight or after a seek (`checkseek 1`).

## Build and test

Needs JDK 21 and the Android SDK (`sdk.dir` in a gitignored `local.properties`, or `ANDROID_HOME`). The Gradle wrapper
fetches Gradle itself.

    ./gradlew test                  # every unit test, golden cases included
    ./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk

CI (`.github/workflows/android.yml`) runs both on pull requests that touch `apps/android`, `contracts` or the web API, on
the maintainer's Mac only (the self-hosted runner of the iOS check, which keeps the SDK and Gradle's caches), and only while it
is switched on: `scripts/runner on|off` (both apps) or `scripts/runner android on|off` sets the repo variable `ANDROID_CI`.
Otherwise the check is skipped (see `docs/native-apps.md`, "This Mac as the CI runner"). The runner's user reads the JDK and the SDK from
`/opt/homebrew/opt/openjdk@21` and `/opt/homebrew/share/android-commandlinetools`.

## Against the local Worker (emulator)

1. In `apps/web`: `pnpm dev:api --var DEV_LOGIN:on` (after `pnpm build` once).
2. A token: `POST http://127.0.0.1:8787/api/auth/dev/sign-in` with `{"churchId": "...", "role": "member"}` (church ids:
   `GET /api/dev/people`); the token is the `set-auth-token` header of the answer.
3. Install and start the debug build pointed at the Mac (`10.0.2.2` from the emulator):

       adb install -r app/build/outputs/apk/debug/app-debug.apk
       adb shell am start -S -n dev.jssoriao.worshiphub.debug/dev.jssoriao.worshiphub.app.MainActivity \
         --es apiUrl http://10.0.2.2:8787 --es token "'<token>'"

   `apiUrl` is remembered until another is given (`--es apiUrl ""` goes back to the live site); `tab services` opens on
   Services. For one launch: `import <zip or folder path inside the app's folders>` imports it as a device song, `impulse <folder>` logs where `impulse.wav` and `impulse.m4a` land (must agree within 2 frames), `practice <song id or first>` opens the song in the player (`sheet 0` keeps the sheet
   closed), `seek <seconds>`, `autoplay 1`, and `checkseek 1`, which logs for every stem how far a seeked decode is from a
   straight one (it must be 0). The player logs what it does: `adb logcat -s player`. Release builds ignore these extras and always use the live site. Only debug builds may use plain HTTP, and
   only to `10.0.2.2`, `127.0.0.1` and `localhost`.

## Theme

Dark (the default), Light and System, the same words and order as the web, chosen in the account menu (Appearance, a bottom
sheet) and kept on the device (`SharedPreferences` `settings`/`theme`; sign-out does not clear it). The phone's wallpaper
accent (dynamic colour) is not used on purpose: both themes are one shared brand palette (navy, gold, copper).

- Tokens: `ui/Palette.kt` is the only file with colour literals, copied from `contracts/theme-tokens.json` (made from the web
  `index.css`). `ThemeTokensTest` fails when they differ, runs the web's contrast pairs in both themes (text 4.5, non-text 3)
  and checks the Material roles built from them (`ui/Roles.kt`, turned into a colour scheme by `ui/Theme.kt`).
- Rules for a new screen: take colours only from `MaterialTheme.colorScheme` or `WorshipHubTheme.colors` (`ui/WorshipHubColors.kt`:
  `highlight`, `ring`, `solo`, `success`, `warning`, sheet colours, mark colours). Brand text, chords and active icons use
  `highlight` (gold `primary` fails as text on Light). Bottom-sheet rows use `sheetRowColors()`. Fixed bars use the
  theme's surfaces; edge to edge and the system bar icons are set per theme in `ui/SystemBars.kt`.
- Logo mark (`ui/LogoMark.kt`, the web's path and gradients, own mark colours per theme) and the serif wordmark
  (`ui/Wordmark.kt`, Cormorant Bold in `res/font/`, SIL OFL, listed in `THIRD_PARTY_NOTICES.md`). The font is used only there. The
  launcher icon is unchanged.
- Check for raw colours (from `apps/android`); allowed: `ui/Palette.kt`, `res/values/colors.xml` (the Dark page colour for the window
  before Compose draws, checked by the test), the launcher resources, hex masks in `Contrast.kt` and `StemEngine.kt`:

      grep -rnE 'Color\(0x|Color\.(Red|Green|Blue|Yellow|White|Black|Gray|Cyan|Magenta|DarkGray|LightGray)|android\.graphics\.Color|#[0-9a-fA-F]{6,8}\b|0x[Ff][0-9A-Fa-f]{7}|colorResource|R\.color' app/src/main --include='*.kt' --include='*.xml'

- Debug builds: `--es theme dark|light|system` on `am start` sets the setting. Screenshots: run the app on the emulator
  (`adb exec-out screencap -p > shot.png`); a tablet is `adb shell wm size 1600x2560; adb shell wm density 320` (then `wm size reset;
  wm density reset`).
- Church colours are not used yet (see `docs/native-apps.md`).

## Releases

An APK the team installs directly, for now (shared by a link; Google Play later).

    apps/android/scripts/release 0.2.0

builds the signed, shrunk release APK from `main` as it is on GitHub (HEAD must be `origin/main`, nothing changed) into
`~/Downloads/worship-hub/apks/worship-hub-<version>.apk`, writes a "What's new" draft next to it
(`worship-hub-<version>.txt`, the app's commits since the last release) and tags HEAD `android-v<version>` (pushed by hand:
`git push origin android-v<version>`). The version is chosen by hand (see `docs/native-apps.md`, "Versions") and must be
higher than the last tag's; the build number is the number of commits on HEAD, which only goes up along `main`. The account
menu shows both, "Version 0.2.0 (157)". The signing key is `~/.android-keys/worship-hub-release.jks`
(outside the repo), its password the Keychain item `worship-hub-android-signing`; the first run creates the key. Keep a backup
of both together: phones only install an update signed with the same key, so a lost key means everyone reinstalls.

`./gradlew :app:assembleMinified` is the release build shrunk the same way but with the debug launch options and the debug key,
to check against the local Worker that R8 left nothing out (it installs next to the others as `dev.jssoriao.worshiphub.minified`).
