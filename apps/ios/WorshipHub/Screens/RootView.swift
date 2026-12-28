import SwiftUI

/// The screen for where the app is: starting, signed out, choosing a church, or the library.
struct RootView: View {
  @Environment(AppModel.self) private var model

  var body: some View {
    switch model.phase {
    case .starting: ProgressView()
    case .signedOut: SignInView()
    case .choosingChurch: NavigationStack { ChurchPickerView() }
    case .ready: MainTabs()
    }
  }
}

/// Songs and services: a tab bar on iPhone, a sidebar on iPad. The open song is docked above the tab bar on every screen.
struct MainTabs: View {
  @Environment(AppModel.self) private var model
  enum Page: String { case songs, services }
  #if DEBUG
    // testing in the simulator: WORSHIPHUB_TAB=services opens on that tab
    @State private var page = Page(rawValue: ProcessInfo.processInfo.environment["WORSHIPHUB_TAB"] ?? "") ?? .songs
  #else
    @State private var page = Page.songs
  #endif

  var body: some View {
    @Bindable var model = model
    TabView(selection: $page) {
      Tab("Songs", systemImage: "music.note.list", value: Page.songs) { LibraryView() }
      Tab("Services", systemImage: "calendar", value: Page.services) { ServicesView() }
    }
    .tabViewStyle(.sidebarAdaptable)
    .tabBarMinimizeBehavior(.onScrollDown)
    .modifier(Docked(enabled: model.player.song != nil))
    .sheet(isPresented: $model.showingPlayer) { PlayerView() }
    .alert(
      "Download the Next Service?",
      isPresented: Binding(get: { model.offeringService != nil }, set: { if !$0 { model.answerServiceOffer(false) } }),
      presenting: model.offeringService
    ) { _ in
      Button("Download") { model.answerServiceOffer(true) }
      Button("Not Now", role: .cancel) { model.answerServiceOffer(false) }
    } message: { offer in
      Text("\(offer.songs == 1 ? "1 song" : "\(offer.songs) songs") on mobile data, about \(offer.bytes.sizeText).")
    }
    #if DEBUG
      // testing in the simulator: WORSHIPHUB_PRACTICE=<song id> (or "first") opens that song in the player
      .task(id: model.songs.count) {
        guard let id = ProcessInfo.processInfo.environment["WORSHIPHUB_PRACTICE"],
          let song = model.songs.first(where: { $0.id == id || (id == "first" && $0.hasStems) })
        else { return }
        if model.player.song?.id != song.id { model.player.open(song) }
        model.showingPlayer = ProcessInfo.processInfo.environment["WORSHIPHUB_SHEET"] != "0"
      }
    #endif
  }
}

/// The docked player, shown while a song is open.
private struct Docked: ViewModifier {
  let enabled: Bool

  func body(content: Content) -> some View {
    if #available(iOS 26.1, *) {
      content.tabViewBottomAccessory(isEnabled: enabled) { NowPlayingBar() }
    } else if enabled {
      content.tabViewBottomAccessory { NowPlayingBar() }
    } else {
      content
    }
  }
}
