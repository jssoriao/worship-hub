import SwiftUI

/// The screen for where the app is: starting, signed out, choosing a church, or the library.
struct RootView: View {
  @Environment(AppModel.self) private var model

  var body: some View {
    switch model.phase {
    case .starting: ProgressView()
    case .signedOut: SignInView()
    case .choosingChurch: NavigationStack { ChurchPickerView() }
    case .ready: LibraryView()
    }
  }
}
