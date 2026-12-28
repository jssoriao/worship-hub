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
          NavigationStack { SongDetailView(song: song) }
        } else {
          MainTabs()
        }
      #else
        MainTabs()
      #endif
    }
  }
}

/// Songs and services: a tab bar on iPhone, a sidebar on iPad.
struct MainTabs: View {
  enum Page: String { case songs, services }
  #if DEBUG
    // testing in the simulator: WORSHIPHUB_TAB=services opens on that tab
    @State private var page = Page(rawValue: ProcessInfo.processInfo.environment["WORSHIPHUB_TAB"] ?? "") ?? .songs
  #else
    @State private var page = Page.songs
  #endif

  var body: some View {
    TabView(selection: $page) {
      Tab("Songs", systemImage: "music.note.list", value: Page.songs) { LibraryView() }
      Tab("Services", systemImage: "calendar", value: Page.services) { ServicesView() }
    }
    .tabViewStyle(.sidebarAdaptable)
  }
}
