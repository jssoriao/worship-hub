# Brand

The app icon: two raised hands that form a W, a light between them, and a cross, painted in warm gold on deep blue.

- `icon.png`: the icon as a tile on a transparent background (docs, the web).
- `app-icon.png`: the square art (1024 x 1024) the apps use. The tile's frame is left out (iOS and Android give icons their
  own shape); the art keeps its full width, and the room above and below is a blurred copy of it.

Where the apps take it from:

- iOS: `apps/ios/WorshipHub/AppIcon.icon` (Icon Composer), with `app-icon.png` as its one layer.
- Android: `apps/android/app/src/main/res/drawable-nodpi/ic_launcher_art.png` (512 px), placed in the part of the adaptive icon
  launchers show (`drawable/ic_launcher_foreground.xml`), on the art's dark navy.

A new icon: replace `app-icon.png` and those two copies, then rebuild both apps.
