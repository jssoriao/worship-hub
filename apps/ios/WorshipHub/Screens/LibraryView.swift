import SwiftUI
import WorshipHubKit
import WorshipHubTheme

/// The songs of the library on screen: this device's (when nobody is signed in, or chosen) or the active church's. A tap
/// opens the song's page (its chart, and Play). On the device, stems are imported here.
struct LibraryView: View {
  @Environment(AppModel.self) private var model
  @Environment(ThemeSetting.self) private var theme
  @State private var search = ""
  @State private var showingStorage = false
  /// the search field is open, and the list is scrolled past it (then the bar shows a magnifier)
  @State private var searching = false
  @State private var scrolled = false
  private var libraryName: String { model.showingDevice ? "On This Device" : model.activeChurch?.name ?? "Songs" }
  /// the full church list ("All Churches…" in the menu, from 5 churches)
  @State private var choosingChurch = false
  /// the pages open over the list (a song's page)
  @State private var path: [Song] = []
  @State private var pick: ImportPick?
  @State private var renaming: Song?
  @State private var deleting: Song?
  @State private var deletingBroken: DeviceID?
  private var shown: [Song] {
    let words = search.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return model.songs }
    return model.songs.filter { $0.title.localizedStandardContains(words) || ($0.artist?.localizedStandardContains(words) ?? false) }
  }

  var body: some View {
    NavigationStack(path: $path) {
      List {
        ForEach(shown) { song in
          NavigationLink(value: song) { SongRow(song: song, playing: model.player.song?.id == song.id) }
            .themedRow()
            .modifier(DeviceSongActions(song: song, renaming: $renaming, deleting: $deleting))
        }
        if model.showingDevice, search.isEmpty {
          ForEach(model.brokenDevice, id: \.value) { id in
            HStack {
              VStack(alignment: .leading, spacing: 2) {
                Text("Can't open this song")
                Text("Delete it to free the space").font(.subheadline).foregroundStyle(Theme.mutedForeground)
              }
              Spacer()
              Menu {
                Button("Delete…", systemImage: "trash", role: .destructive) { deletingBroken = id }
              } label: {
                Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
              }
              .accessibilityLabel("More for this song")
            }
            .themedRow()
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
              Button("Delete", role: .destructive) { deletingBroken = id }
            }
          }
        }
      }
      .appList()
      .safeAreaInset(edge: .top) { if model.isSignedIn || model.api.hasSession { OfflinePill() } }
      .overlay { emptyState }
      .refreshable { await model.retry() }
      // the search bar at the top; scrolled away, a magnifier in the bar brings it back, ready to type
      .searchable(text: $search, isPresented: $searching, prompt: "Songs")
      .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 60 } action: { _, now in
        withAnimation(.easeInOut(duration: 0.2)) { scrolled = now }
      }
      // the library's name in the bar, smaller than a large title, on two lines when it is long
      .navigationTitle(libraryName)
      .navigationBarTitleDisplayMode(.inline)
      .navigationDestination(for: Song.self) { SongDetailView(song: $0) }
      .toolbar {
        if model.showingDevice {
          ToolbarItem(placement: .topBarTrailing) { ImportMenu(pick: $pick) }
        }
        ToolbarItem(placement: .principal) {
          Text(libraryName).font(.headline).lineLimit(2).multilineTextAlignment(.center).minimumScaleFactor(0.8)
        }
        if scrolled && !searching {
          ToolbarItem(placement: .topBarTrailing) {
            Button { searching = true } label: { Label("Search Songs", systemImage: "magnifyingglass") }
          }
        }
        ToolbarItem(placement: .topBarTrailing) { accountMenu }
      }
      .navigationDestination(isPresented: $showingStorage) { StorageView() }
      .sheet(isPresented: $choosingChurch) {
        NavigationStack { ChurchPickerView(inSheet: true) }.presentationBackground { SheetBackground() }
      }
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_STORAGE=1 opens Storage
        .task { if ProcessInfo.processInfo.environment["WORSHIPHUB_STORAGE"] == "1" { showingStorage = true } }
      #endif
      .onChange(of: model.songPageRequest, initial: true) { _, song in
        guard let song else { return }
        path = [song]
        model.songPageRequest = nil
      }
    }
    .deviceLibraryTools(pick: $pick)
    .deleteSongDialog($deleting)
    .deleteBrokenDialog($deletingBroken)
    .sheet(item: $renaming) { EditDeviceSongSheet(song: $0).themedSheet() }
  }
  @ViewBuilder private var emptyState: some View {
    if model.songs.isEmpty {
      if model.loadingSongs {
        ProgressView().tint(Theme.highlight)
      } else if model.showingDevice {
        if model.brokenDevice.isEmpty { DeviceEmptyState(pick: $pick) }
      } else if let problem = model.problem {
        ContentUnavailableView {
          Label(model.offline ? "Nothing Saved Yet" : "Can't Load Songs", systemImage: "wifi.exclamationmark")
        } description: {
          Text(problem)
        } actions: {
          Button("Try Again") { Task { await model.retry() } }
        }
      } else {
        ContentUnavailableView("No Songs Yet", systemImage: "music.note")
      }
    } else if shown.isEmpty {
      ContentUnavailableView.search(text: search)
    }
  }

  private var accountMenu: some View {
    Menu {
      if let account = model.account {
        Section(account.email) {}
        // the libraries: this device, then the person's churches (one at a time, never mixed)
        Section("Library") { LibraryMenuContent(choosingChurch: $choosingChurch) }
      } else {
        Button("Sign In to a Church", systemImage: "person.crop.circle.badge.plus") { model.requestSwitch(.signIn) }
      }
      Button("Storage", systemImage: "internaldrive") { showingStorage = true }
      Picker("Appearance", selection: Binding(get: { theme.mode }, set: { theme.choose($0) })) {
        ForEach(ThemeMode.allCases) { Text($0.label).tag($0) }
      }
      .pickerStyle(.menu)
      if model.isSignedIn {
        Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { model.confirmingSignOut = true }
      }
    } label: {
      Label("Libraries and Account", systemImage: "person.crop.circle")
    }
  }
}

/// One song in the list: its title, then artist and key; a mark while it is the open song.
struct SongRow: View {
  let song: Song
  var playing = false

  var body: some View {
    // laid out like a song in a service's order: the name (and what else it has) on the left, the key on the right
    HStack {
      VStack(alignment: .leading, spacing: 2) {
        HStack(spacing: 6) {
          if playing { Image(systemName: "waveform").foregroundStyle(Theme.highlight).accessibilityLabel("Open in the player") }
          Text(song.title)
        }
        let facts = [song.artist, song.isOnDevice && !song.hasStems ? "Chart only" : nil].compactMap { $0 }.joined(separator: " · ")
        if !facts.isEmpty { Text(facts).font(.subheadline).foregroundStyle(Theme.mutedForeground) }
      }
      Spacer()
      if let key = song.key {
        Text(key).font(.subheadline.monospaced()).foregroundStyle(Theme.mutedForeground).fixedSize().accessibilityLabel("Key \(key)")
      }
    }
  }
}

/// A song: its chart, with Play (into the player at the bottom) and the song's facts a tap away.
struct SongDetailView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  /// the song as it was when the page opened; `song` is its current state (a rename shows at once)
  let opened: Song
  var song: Song { model.songs.first { $0.id == opened.id } ?? opened }
  init(song: Song, serviceShift: Int? = nil) {
    opened = song
    self.serviceShift = serviceShift
  }
  /// semitones a service plays it from the recording
  var serviceShift: Int?
  @State private var showingFacts = false
  // a device song's Edit sheet and delete question, opened from the About sheet's rows
  @State private var editingDevice = false
  @State private var writingChart = false
  @State private var deletingDevice: Song?

  var body: some View {
    DeviceAwareChartView(song: song, serviceShift: serviceShift)
      .background { AppBackground() }
      .navigationTitle(song.title)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        // the whole name, on two lines when it is long
        ToolbarItem(placement: .principal) {
          Text(song.title).font(.headline).lineLimit(2).multilineTextAlignment(.center).minimumScaleFactor(0.8)
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
          if song.hasStems {
            Button {
              model.player.open(song, key: SongPrefs.key(song.id) != 0 ? nil : serviceShift)
              model.showingPlayer = true
            } label: { Label("Play", systemImage: "play.fill") }
          }
          Button { showingFacts = true } label: { Label("About", systemImage: "info.circle") }
        }
      }
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_ABOUT=1 opens the About sheet
        .task { if ProcessInfo.processInfo.environment["WORSHIPHUB_ABOUT"] == "1" { showingFacts = true } }
      #endif
      // a device song deleted from its About sheet: the sheet and the page go with it
      .onChange(of: model.songs.contains { $0.id == opened.id }) { _, present in
        if !present, opened.isOnDevice {
          showingFacts = false
          dismiss()
        }
      }
      .sheet(isPresented: $showingFacts) {
        NavigationStack {
          List {
            Section {
              Text(song.title).font(.title3.weight(.semibold))
              if let artist = song.artist { LabeledContent("Artist", value: artist) }
              if let key = song.key { LabeledContent("Key", value: key) }
              if let bpm = song.bpm { LabeledContent("Tempo", value: "\(bpm.formatted(.number.precision(.fractionLength(0...1)))) bpm") }
              if let meter = song.meter { LabeledContent("Beats per Bar", value: "\(meter)") }
              LabeledContent("Stems", value: song.hasStems ? "Yes" : "None yet")
            } header: {
              ListHeader(title: "Song")
            }
            .themedRow()
            if song.isOnDevice { DeviceSongSection(song: song, editing: $editingDevice, writing: $writingChart, deleting: $deletingDevice) }
          }
          .sheetGroupedList()
          .sheet(isPresented: $editingDevice) { EditDeviceSongSheet(song: song).themedSheet() }
          .sheet(isPresented: $writingChart) { if model.canEditChart(song) { ChartEditorView(song: song).themedSheet() } }
          .deleteSongDialog($deletingDevice)
          #if DEBUG
            // testing in the simulator: WORSHIPHUB_EDIT_SONG=1 (with WORSHIPHUB_ABOUT=1) presses Edit, as the button does
            .task {
              guard song.isOnDevice, ProcessInfo.processInfo.environment["WORSHIPHUB_EDIT_SONG"] == "1" else { return }
              try? await Task.sleep(for: .seconds(1))
              editingDevice = true
            }
            // WORSHIPHUB_EDIT_CHART=1 (with WORSHIPHUB_ABOUT=1) presses Edit Chart / Write a Chart
            .task {
              guard song.isOnDevice, ProcessInfo.processInfo.environment["WORSHIPHUB_EDIT_CHART"] == "1" else { return }
              try? await Task.sleep(for: .seconds(1))
              writingChart = true
            }
          #endif
          .navigationTitle("About")
          .navigationBarTitleDisplayMode(.inline)
          .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showingFacts = false } } }
        }
        // a device song's About holds its files and actions: full height; a church song's is short
        .presentationDetents(song.isOnDevice ? [.large] : [.medium, .large])
        .presentationBackground { SheetBackground() }
      }
  }
}
