import SwiftUI

/// The screen for where the app is: starting, signed out, choosing a church, or the library.
struct RootView: View {
  @Environment(AppModel.self) private var model

  var body: some View {
    @Bindable var model = model
    screen
      // here, not on one library screen: a removal or a lapse can happen while any screen is up
      .alert(model.switchFailureTitle, isPresented: Binding(get: { model.switchFailure != nil }, set: { if !$0 { model.switchFailure = nil } })) {
        Button("OK") { model.switchFailure = nil }
      } message: {
        Text(model.switchFailure ?? "")
      }
      .confirmationDialog("Sign out? Saved church songs are removed from this device.", isPresented: $model.confirmingSignOut, titleVisibility: .visible) {
        Button("Sign Out", role: .destructive) { Task { await model.signOut() } }
        Button("Cancel", role: .cancel) {}
      } message: {
        Text(model.offline
          ? "You're offline: signing in again needs the internet. Songs on This Device stay."
          : "Songs on This Device stay.")
      }
  }
  @ViewBuilder private var screen: some View {
    switch model.phase {
    case .starting: ProgressView().tint(Theme.highlight).frame(maxWidth: .infinity, maxHeight: .infinity)
    // nobody signed in: this device's songs; signing in to a church is in the account menu
    case .signedOut: MainTabs()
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
      // services belong to a church
      if !model.showingDevice {
        Tab("Services", systemImage: "calendar", value: Page.services) { ServicesView().id(model.account?.activeChurchId ?? "none") }
      }
    }
    .tabViewStyle(.sidebarAdaptable)
    // the tab bar folds into a button on scroll only while the player bar is there to take its place
    .tabBarMinimizeBehavior(model.player.song != nil ? .onScrollDown : .never)
    #if DEBUG
      // testing in the simulator: WORSHIPHUB_TABHOP=1 goes to Services after 6 s and back to Songs 4 s later, as two taps would
      .task {
        guard ProcessInfo.processInfo.environment["WORSHIPHUB_TABHOP"] == "1" else { return }
        try? await Task.sleep(for: .seconds(6))
        page = .services
        try? await Task.sleep(for: .seconds(4))
        page = .songs
      }
    #endif
    .modifier(Docked(enabled: model.player.song != nil))
    .sheet(isPresented: $model.showingPlayer) { PlayerView().presentationBackground { SheetBackground() } }
    .sheet(isPresented: $model.showingSignIn) {
      NavigationStack {
        SignInView()
          .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.showingSignIn = false } } }
      }
      .presentationBackground { SheetBackground() }
    }
    .onChange(of: model.showingDevice) { _, device in if device { page = .songs } }
    .onChange(of: model.songPageRequest) { _, song in if song != nil { page = .songs } }
    #if DEBUG
      // testing in the simulator: WORSHIPHUB_SIGNIN=1 opens the sign-in sheet
      .task { if ProcessInfo.processInfo.environment["WORSHIPHUB_SIGNIN"] == "1" { model.showingSignIn = true } }
      // testing in the simulator: WORSHIPHUB_PRACTICE=<song id or title> (or "first") opens that song in the player
      .task(id: model.songs.count) {
        guard let id = ProcessInfo.processInfo.environment["WORSHIPHUB_PRACTICE"],
          let song = model.songs.first(where: { $0.id == id || $0.title == id || (id == "first" && $0.hasStems) })
        else { return }
        if model.player.song?.id != song.id { model.player.open(song) }
        // WORSHIPHUB_PAGE=chart opens the song's page (its chart) instead of the player
        if ProcessInfo.processInfo.environment["WORSHIPHUB_PAGE"] == "chart" {
          model.openSongPage(song)
        } else {
          model.showingPlayer = ProcessInfo.processInfo.environment["WORSHIPHUB_SHEET"] != "0"
        }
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

