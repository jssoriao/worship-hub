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

  struct Row: Identifiable {
    let id: String
    let title: String
    let stems: SongStorage?
    let files: [SavedStore.SavedFile]
    var bytes: Int64 { (stems?.bytes ?? 0) + files.reduce(0) { $0 + $1.bytes } }
    var updated: Date? { ([stems?.downloaded] + files.map(\.savedAt)).compactMap { $0 }.max() }
  }


  var body: some View {
    List {
      Section {
        Picker("Quality", selection: $quality) {
          ForEach(OfflinePrefs.Quality.allCases) { Text($0.label).tag($0) }
        }
        .themedRow()
        Toggle("Stems on Mobile Data", isOn: $onMobileData).tint(Theme.brand).themedRow()
      } footer: {
        Text("Auto: Data Saver on mobile data, Standard on Wi-Fi.").foregroundStyle(Theme.mutedForeground)
      }
      Section {
        LabeledContent("Used", value: "\(total.sizeText) of \(StemFiles.limit.sizeText)").themedRow()
      }
      Section("Songs") {
        if rows.isEmpty { Text("Nothing saved").foregroundStyle(Theme.mutedForeground).themedRow() }
        ForEach(rows) { row in
          VStack(alignment: .leading, spacing: 2) {
            HStack {
              Text(row.title).lineLimit(1)
              Spacer()
              Text(row.bytes.sizeText).font(.subheadline.monospacedDigit()).foregroundStyle(Theme.mutedForeground)
            }
            Text(detail(row)).font(.caption).foregroundStyle(Theme.mutedForeground)
          }
          .themedRow()
          .swipeActions {
            Button("Remove", role: .destructive) { Task { await remove(row.id) } }
          }
        }
      }
      if !rows.isEmpty {
        Section {
          Button("Remove All", role: .destructive) { confirmingRemoveAll = true }.foregroundStyle(Theme.destructive).themedRow()
        }
      }
    }
    .appList()
    .navigationTitle("Storage")
    .navigationBarTitleDisplayMode(.inline)
    .task { await load() }
    .onChange(of: quality) { _, now in OfflinePrefs.quality = now }
    .onChange(of: onMobileData) { _, now in OfflinePrefs.stemsOnMobileData = now }
    .confirmationDialog("Remove everything saved on this device?", isPresented: $confirmingRemoveAll, titleVisibility: .visible) {
      Button("Remove All", role: .destructive) { Task { await removeAll() } }
    }
  }

  private func detail(_ row: Row) -> String {
    var parts: [String] = []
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
    let ids = Set(stems.map(\.songId)).union(files.keys)
    let byId = Dictionary(stems.map { ($0.songId, $0) }, uniquingKeysWith: { a, _ in a })
    let titles = await model.knownTitles()
    total = await model.files.total() + files.values.reduce(0) { $0 + $1.reduce(0) { $0 + $1.bytes } }
    rows = ids.map { id in
      Row(id: id, title: titles[id] ?? "Removed song", stems: byId[id], files: files[id] ?? [])
    }
    .sorted { ($0.updated ?? .distantPast) > ($1.updated ?? .distantPast) }
  }

  private func remove(_ songId: String) async {
    // the open song keeps playing from its files: close it first
    if model.player.song?.id == songId { model.player.dismiss() }
    await model.files.remove(songId)
    await model.saved.removeFiles(of: songId)
    await load()
  }

  private func removeAll() async {
    model.player.dismiss()
    await model.files.removeAll()
    for row in rows { await model.saved.removeFiles(of: row.id) }
    await load()
  }
}
