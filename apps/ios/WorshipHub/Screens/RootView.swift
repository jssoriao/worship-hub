import SwiftUI

/// The screen for where the app is: starting, signed out, choosing a church, or the library.
struct RootView: View {
  @Environment(AppModel.self) private var model

  var body: some View {
    switch model.phase {
    case .starting: ProgressView()
    case .signedOut: SignInView()
    case .choosingChurch: NavigationStack { ChurchPickerView() }
    case .ready:
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_PRACTICE=<song id> opens straight into Practice
        if let id = ProcessInfo.processInfo.environment["WORSHIPHUB_PRACTICE"], let song = model.songs.first(where: { $0.id == id }) {
          NavigationStack { PlayerView(song: song) }
        } else {
          LibraryView()
        }
      #else
        LibraryView()
      #endif
    }
  }
}
