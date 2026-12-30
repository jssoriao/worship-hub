import SwiftUI
import WorshipHubKit
import WorshipHubTheme

/// The songs of the library on screen: this device's (when nobody is signed in, or chosen) or the active church's. A tap
/// opens the song's page (its chart, and Play). On the device, stems are imported here.
struct LibraryView: View {
  @Environment(AppModel.self) private var model
  @Environment(ThemeSetting.self) private var theme
  @State private var search = ""
  @State private var choosingChurch = false
  @State private var showingStorage = false
  /// the pages open over the list (a song's page)
  @State private var path: [Song] = []
  // importing stems: pick, then name the song
  @State private var picking = false
  @State private var picked: [URL] = []
  @State private var naming = false
  @State private var title = ""
  @State private var removing: Song?
  private var shown: [Song] {
    let words = search.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return model.songs }
    return model.songs.filter { $0.title.localizedStandardContains(words) || ($0.artist?.localizedStandardContains(words) ?? false) }
  }

  var body: some View {
    NavigationStack(path: $path) {
      List(shown) { song in
        NavigationLink(value: song) { SongRow(song: song, playing: model.player.song?.id == song.id) }
          .themedRow()
          .swipeActions {
            if song.isOnDevice {
              Button("Remove", role: .destructive) { removing = song }
            }
          }
      }
      .appList()
      .overlay { emptyState }
      .refreshable { await model.loadSongs() }
      .searchable(text: $search, prompt: "Songs")
      .navigationTitle(model.showingDevice ? "On This Device" : model.activeChurch?.name ?? "Songs")
      .navigationDestination(for: Song.self) { SongDetailView(song: $0) }
      .toolbar {
        if model.showingDevice {
          ToolbarItem(placement: .topBarTrailing) {
            Button { picking = true } label: { Label("Import Stems", systemImage: "plus") }
          }
        }
        ToolbarItem(placement: .topBarTrailing) { accountMenu }
      }
      .navigationDestination(isPresented: $showingStorage) { StorageView() }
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
    .sheet(isPresented: $choosingChurch) {
      NavigationStack { ChurchPickerView(inSheet: true) }.presentationBackground { SheetBackground() }
    }
    // a folder of stems (its subfolders are groups) or audio files, as one song
    .fileImporter(isPresented: $picking, allowedContentTypes: [.folder, .audio], allowsMultipleSelection: true) { result in
      guard case .success(let urls) = result, !urls.isEmpty else { return }
      picked = urls
      title = urls.count == 1 ? urls[0].deletingPathExtension().lastPathComponent : ""
      naming = true
    }
    .alert("Name the Song", isPresented: $naming) {
      TextField("Title", text: $title)
      Button("Import") { Task { await model.importSong(picked, title: title) } }
      Button("Cancel", role: .cancel) { picked = [] }
    }
    .confirmationDialog(
      "Remove \"\(removing?.title ?? "")\" and its stems from this device?",
      isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
      titleVisibility: .visible
    ) {
      Button("Remove", role: .destructive) {
        if let song = removing { Task { await model.removeDeviceSong(song) } }
      }
    }
  }

  @ViewBuilder private var emptyState: some View {
    if model.songs.isEmpty {
      if model.loadingSongs {
        ProgressView().tint(Theme.highlight)
      } else if model.showingDevice {
        ContentUnavailableView {
          Label("No Songs Yet", systemImage: "music.note")
        } description: {
          if let problem = model.problem { Text(problem) }
        } actions: {
          Button("Import Stems") { picking = true }.buttonStyle(.primary).frame(maxWidth: 240)
        }
      } else if let problem = model.problem {
        ContentUnavailableView {
          Label("Can't Load Songs", systemImage: "wifi.exclamationmark")
        } description: {
          Text(problem)
        } actions: {
          Button("Try Again") { Task { await model.loadSongs() } }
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
        Section {
          if !model.onDevice {
            Button("On This Device", systemImage: "iphone") { Task { await model.openDevice() } }
          }
          if model.onDevice, let church = model.activeChurch {
            Button(church.name, systemImage: "building.2") { Task { await model.choose(church) } }
          }
          if model.churches.count > 1 || (model.onDevice && model.activeChurch == nil) {
            Button("Switch Church", systemImage: "building.2") { choosingChurch = true }
          }
        }
      } else {
        Button("Sign In to a Church", systemImage: "person.crop.circle.badge.plus") { model.showingSignIn = true }
      }
      Button("Storage", systemImage: "internaldrive") { showingStorage = true }
      Picker("Appearance", selection: Binding(get: { theme.mode }, set: { theme.choose($0) })) {
        ForEach(ThemeMode.allCases) { Text($0.label).tag($0) }
      }
      .pickerStyle(.menu)
      if model.isSignedIn {
        Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { Task { await model.signOut() } }
      }
    } label: {
      Label("Account", systemImage: "person.crop.circle")
    }
  }
}

/// One song in the list: its title, then artist and key; a mark while it is the open song.
struct SongRow: View {
  let song: Song
  var playing = false

  var body: some View {
    VStack(alignment: .leading, spacing: 2) {
      HStack(spacing: 6) {
        if playing { Image(systemName: "waveform").foregroundStyle(Theme.highlight).accessibilityLabel("Open in the player") }
        Text(song.title)
      }
      let facts = [song.artist, song.key].compactMap { $0 }.joined(separator: " · ")
      if !facts.isEmpty { Text(facts).font(.subheadline).foregroundStyle(Theme.mutedForeground) }
    }
  }
}

/// A song: its chart, with Play (into the player at the bottom) and the song's facts a tap away.
struct SongDetailView: View {
  @Environment(AppModel.self) private var model
  let song: Song
  /// semitones a service plays it from the recording
  var serviceShift: Int?
  @State private var showingFacts = false

  var body: some View {
    ChartView(song: song, serviceShift: serviceShift)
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
      .sheet(isPresented: $showingFacts) {
        NavigationStack {
          List {
            Section { Text(song.title).font(.title3.weight(.semibold)) }
            if let artist = song.artist { LabeledContent("Artist", value: artist) }
            if let key = song.key { LabeledContent("Key", value: key) }
            if let bpm = song.bpm { LabeledContent("Tempo", value: "\(bpm.formatted(.number.precision(.fractionLength(0...1)))) bpm") }
            if let meter = song.meter { LabeledContent("Beats per Bar", value: "\(meter)") }
            LabeledContent("Stems", value: song.hasStems ? "Yes" : "None yet")
          }
          .sheetList()
          .navigationTitle("About")
          .navigationBarTitleDisplayMode(.inline)
          .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showingFacts = false } } }
        }
        .presentationDetents([.medium])
        .presentationBackground { SheetBackground() }
      }
  }
}
