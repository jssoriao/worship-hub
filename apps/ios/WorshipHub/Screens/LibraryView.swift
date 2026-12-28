import SwiftUI
import WorshipHubKit

/// The church's songs: a sidebar on iPad, a list on iPhone.
struct LibraryView: View {
  @Environment(AppModel.self) private var model
  @State private var selected: Song.ID?
  @State private var search = ""
  @State private var choosingChurch = false

  private var shown: [Song] {
    let words = search.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return model.songs }
    return model.songs.filter { $0.title.localizedStandardContains(words) || ($0.artist?.localizedStandardContains(words) ?? false) }
  }

  var body: some View {
    NavigationSplitView {
      List(shown, selection: $selected) { song in
        SongRow(song: song).tag(song.id)
      }
      .overlay { emptyState }
      .refreshable { await model.loadSongs() }
      .searchable(text: $search, prompt: "Songs")
      .navigationTitle(model.activeChurch?.name ?? "Songs")
      .toolbar { ToolbarItem(placement: .topBarTrailing) { accountMenu } }
    } detail: {
      if let song = model.songs.first(where: { $0.id == selected }) {
        SongDetailView(song: song)
      } else {
        ContentUnavailableView("Choose a Song", systemImage: "music.note.list")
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
      Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { Task { await model.signOut() } }
    } label: {
      Label("Account", systemImage: "person.crop.circle")
    }
  }
}

/// One song in the list: its title, then artist and key.
struct SongRow: View {
  let song: Song

  var body: some View {
    VStack(alignment: .leading, spacing: 2) {
      Text(song.title)
      let facts = [song.artist, song.key].compactMap { $0 }.joined(separator: " · ")
      if !facts.isEmpty { Text(facts).font(.subheadline).foregroundStyle(.secondary) }
    }
  }
}

/// A song: its chart, with Practice (the stems) and the song's facts a tap away.
struct SongDetailView: View {
  let song: Song
  /// semitones a service plays it from the recording
  var serviceShift: Int?
  @State private var showingFacts = false

  var body: some View {
    ChartView(song: song, serviceShift: serviceShift)
      .navigationTitle(song.title)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItemGroup(placement: .topBarTrailing) {
          if song.hasStems {
            NavigationLink { PlayerView(song: song, serviceShift: serviceShift) } label: { Label("Practice", systemImage: "slider.vertical.3") }
          }
          Button { showingFacts = true } label: { Label("About", systemImage: "info.circle") }
        }
      }
      .sheet(isPresented: $showingFacts) {
        NavigationStack {
          List {
            if let artist = song.artist { LabeledContent("Artist", value: artist) }
            if let key = song.key { LabeledContent("Key", value: key) }
            if let bpm = song.bpm { LabeledContent("Tempo", value: "\(bpm.formatted(.number.precision(.fractionLength(0...1)))) bpm") }
            if let meter = song.meter { LabeledContent("Beats per Bar", value: "\(meter)") }
            LabeledContent("Stems", value: song.hasStems ? "Yes" : "None yet")
          }
          .navigationTitle(song.title)
          .navigationBarTitleDisplayMode(.inline)
          .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showingFacts = false } } }
        }
        .presentationDetents([.medium])
      }
  }
}
