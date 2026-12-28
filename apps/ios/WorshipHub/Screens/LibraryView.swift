import SwiftUI
import WorshipHubKit

/// The church's songs. A tap opens the song's page (its chart, and Play).
struct LibraryView: View {
  @Environment(AppModel.self) private var model
  @State private var search = ""
  @State private var choosingChurch = false
  @State private var showingStorage = false
  /// the pages open over the list (a song's page)
  @State private var path: [Song] = []

  private var shown: [Song] {
    let words = search.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return model.songs }
    return model.songs.filter { $0.title.localizedStandardContains(words) || ($0.artist?.localizedStandardContains(words) ?? false) }
  }

  var body: some View {
    NavigationStack(path: $path) {
      List(shown) { song in
        NavigationLink(value: song) { SongRow(song: song, playing: model.player.song?.id == song.id) }
      }
      .overlay { emptyState }
      .refreshable { await model.loadSongs() }
      .searchable(text: $search, prompt: "Songs")
      .navigationTitle(model.activeChurch?.name ?? "Songs")
      .navigationDestination(for: Song.self) { SongDetailView(song: $0) }
      .toolbar { ToolbarItem(placement: .topBarTrailing) { accountMenu } }
      .navigationDestination(isPresented: $showingStorage) { StorageView() }
      .onChange(of: model.songPageRequest, initial: true) { _, song in
        guard let song else { return }
        path = [song]
        model.songPageRequest = nil
      }
    }
    .sheet(isPresented: $choosingChurch) {
      NavigationStack { ChurchPickerView(inSheet: true) }
    }
  }

  @ViewBuilder private var emptyState: some View {
    if model.songs.isEmpty {
      if model.loadingSongs {
        ProgressView()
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
      if let account = model.account { Section(account.email) {} }
      if model.churches.count > 1 {
        Button("Switch Church", systemImage: "building.2") { choosingChurch = true }
      }
      Button("Storage", systemImage: "internaldrive") { showingStorage = true }
      Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { Task { await model.signOut() } }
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
        if playing { Image(systemName: "waveform").foregroundStyle(.tint).accessibilityLabel("Open in the player") }
        Text(song.title)
      }
      let facts = [song.artist, song.key].compactMap { $0 }.joined(separator: " · ")
      if !facts.isEmpty { Text(facts).font(.subheadline).foregroundStyle(.secondary) }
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
          .navigationTitle("About")
          .navigationBarTitleDisplayMode(.inline)
          .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showingFacts = false } } }
        }
        .presentationDetents([.medium])
      }
  }
}
