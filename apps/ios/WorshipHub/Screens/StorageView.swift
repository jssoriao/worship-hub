import SwiftUI
import WorshipHubKit

/// What is on the device: each song's stems and files, how big, when they came; and the download choices.
struct StorageView: View {
  @Environment(AppModel.self) private var model
  @State private var rows: [Row] = []
  /// what is on the phone: a stem two songs share counts once
  @State private var total: Int64 = 0
  @State private var quality = OfflinePrefs.quality
  @State private var onMobileData = OfflinePrefs.stemsOnMobileData
  @State private var confirmingRemoveAll = false
  @State private var deviceRows: [AppModel.DeviceRow] = []
  @State private var deletingSong: Song?
  @State private var deletingBroken: DeviceID?

  struct Row: Identifiable {
    let id: String
    let title: String
    let stems: SongStorage?
    let files: [SavedStore.SavedFile]
    /// the churches whose list holds this song (more than one when churches share it)
    var churchNames: [String] = []
    var bytes: Int64 { (stems?.bytes ?? 0) + files.reduce(0) { $0 + $1.bytes } }
    var updated: Date? { ([stems?.downloaded] + files.map(\.savedAt)).compactMap { $0 }.max() }
  }


  var body: some View {
    List {
      DeviceStorageSection(rows: deviceRows, deleting: $deletingSong, deletingBroken: $deletingBroken)
      if !rows.isEmpty || model.isSignedIn {
      Section {
        LabeledContent("Church downloads", value: "\(total.sizeText) of \(StemFiles.limit.sizeText)").themedRow()
        Picker("Quality", selection: $quality) {
          ForEach(OfflinePrefs.Quality.allCases) { Text($0.label).tag($0) }
        }
        .themedRow()
        Toggle("Stems on Mobile Data", isOn: $onMobileData).tint(Theme.brand).themedRow()
      } header: {
        StorageHeader(title: "Church Downloads", systemImage: "arrow.down.circle")
      } footer: {
        Text("Auto: Data Saver on mobile data, Standard on Wi-Fi.").foregroundStyle(Theme.mutedForeground)
      }
      Section {
        if rows.isEmpty { Text("Nothing saved").foregroundStyle(Theme.mutedForeground).themedRow() }
        ForEach(rows) { row in
          VStack(alignment: .leading, spacing: 2) {
            HStack {
              Text(row.title).lineLimit(1)
              Spacer()
              Text(row.bytes.sizeText).font(.subheadline.monospacedDigit()).foregroundStyle(Theme.mutedForeground)
              Menu {
                Button("Remove", systemImage: "trash", role: .destructive) { Task { await remove(row.id) } }
              } label: {
                Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
              }
              .accessibilityLabel("More for \(row.title)")
            }
            Text(detail(row)).font(.caption).foregroundStyle(Theme.mutedForeground)
          }
          .themedRow()
          .swipeActions {
            Button("Remove", role: .destructive) { Task { await remove(row.id) } }
          }
        }
      } header: {
        StorageHeader(title: "Church Songs", systemImage: "music.note.list", total: rows.isEmpty ? nil : total)
      }
      if !rows.isEmpty {
        Section {
          Button("Remove All", role: .destructive) { confirmingRemoveAll = true }.foregroundStyle(Theme.destructive).themedRow()
        }
      }
      }
    }
    .groupedAppList()
    .deleteSongDialog($deletingSong)
    .deleteBrokenDialog($deletingBroken)
    // a delete started here, or anywhere else, refreshes the device rows
    .onChange(of: model.songs.map(\.id)) { Task { await load() } }
    .onChange(of: model.brokenDevice) { Task { await load() } }
    .navigationTitle("Storage")
    .navigationBarTitleDisplayMode(.inline)
    .task { await load() }
    .onChange(of: quality) { _, now in OfflinePrefs.quality = now }
    .onChange(of: onMobileData) { _, now in OfflinePrefs.stemsOnMobileData = now }
    .confirmationDialog("Remove all church downloads? Songs on This Device stay.", isPresented: $confirmingRemoveAll, titleVisibility: .visible) {
      Button("Remove All", role: .destructive) { Task { await removeAll() } }
    }
  }

  private func detail(_ row: Row) -> String {
    var parts: [String] = []
    if !row.churchNames.isEmpty { parts.append(row.churchNames.joined(separator: ", ")) }
    if let stems = row.stems {
      parts.append("Stems" + (stems.tiers.isEmpty ? "" : " (\(stems.tiers.map(label).joined(separator: ", ")))"))
    }
    let names = row.files.map { $0.path == "chart.pro" ? "chart" : $0.path == "analysis.json" ? "lyrics" : $0.path.hasPrefix("stems/") ? "" : $0.path }.filter { !$0.isEmpty }
    parts += names
    if let updated = row.updated { parts.append("downloaded \(updated.formatted(.relative(presentation: .named)))") }
    if let played = row.stems?.lastUsed { parts.append("played \(played.formatted(.relative(presentation: .named)))") }
    return parts.joined(separator: " · ")
  }

  private func label(_ tier: String) -> String { OfflinePrefs.Quality(rawValue: tier)?.label ?? tier }

  private func load() async {
    let stems = await model.files.report()
    let files = await model.saved.songFiles()
    deviceRows = await model.deviceRows()
    let ids = Set(stems.map(\.songId)).union(files.keys).filter { !DeviceID.looksLikeDevice($0) }
    let byId = Dictionary(stems.map { ($0.songId, $0) }, uniquingKeysWith: { a, _ in a })
    let titles = await model.knownTitles()
    let churchNames = await model.savedSongChurchNames()
    total = await model.files.total() + files.values.reduce(0) { $0 + $1.reduce(0) { $0 + $1.bytes } }
    rows = ids.map { id in
      Row(id: id, title: titles[id] ?? "Removed song", stems: byId[id], files: files[id] ?? [], churchNames: churchNames[id] ?? [])
    }
    // by title, like every other song list (the same title in two churches: by church)
    .sorted {
      let order = $0.title.localizedStandardCompare($1.title)
      if order != .orderedSame { return order == .orderedAscending }
      return $0.churchNames.joined().localizedStandardCompare($1.churchNames.joined()) == .orderedAscending
    }
  }

  private func remove(_ songId: String) async {
    // the open song keeps playing from its files: close it first
    if model.player.song?.id == songId { model.player.dismiss() }
    await model.files.remove(songId)
    await model.saved.removeFiles(of: songId)
    await load()
  }

  private func removeAll() async {
    // only a church song that was removed closes the player
    if model.player.song.map({ !$0.isOnDevice }) == true { model.player.dismiss() }
    await model.files.removeAll()
    for row in rows { await model.saved.removeFiles(of: row.id) }
    await load()
  }
}
