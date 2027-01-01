import SwiftUI
import UniformTypeIdentifiers
import WorshipHubKit
import WorshipHubMusic
/// The chart of a song page: a church song or a ChordPro chart of the device shows in `ChartView`; a device song with plain
/// text shows as typed; a device song with no chart says so and offers to add one.
struct DeviceAwareChartView: View {
  @Environment(AppModel.self) private var model
  let song: Song
  var serviceShift: Int?
  @State private var text: String??
  /// the song has chords from a chords file (drawn when it has no chart of its own, as for a church song)
  @State private var hasChords = false
  @State private var writing = false
  var body: some View {
    if !song.isOnDevice {
      ChartView(song: song, serviceShift: serviceShift)
    } else {
      Group {
        switch text {
        case .none: ProgressView()
        case .some(.none) where hasChords:
          ChartView(song: song, serviceShift: serviceShift)
        case .some(.none):
          ContentUnavailableView {
            Label("No Chart Yet", systemImage: "music.note.list")
          } actions: {
            Button("Write a Chart", systemImage: "square.and.pencil") { writing = true }
              .buttonStyle(.primary)
              .frame(minHeight: 44)
            DeviceChartMenuButtons(song: song, hasChart: false, writing: .constant(false), showWrite: false)
          }
          // one presenter: on the view, not on the button
          .sheet(isPresented: $writing) { ChartEditorView(song: song).themedSheet() }
          // testing in the simulator: WORSHIPHUB_EDIT_CHART=1 opens the editor from this empty state (the About sheet has its own hook)
          .task {
            #if DEBUG
              let env = ProcessInfo.processInfo.environment
              if env["WORSHIPHUB_EDIT_CHART"] == "1", env["WORSHIPHUB_ABOUT"] != "1", model.canEditChart(song) { writing = true }
            #endif
          }
        case .some(.some(let text)):
          if ChartText.isPlain(text) { PlainChartView(text: text) } else { ChartView(song: song, serviceShift: serviceShift) }
        }
      }
      .task(id: model.chartRevision[song.id, default: 0]) {
        hasChords = await model.deviceChordsSummary(song) != nil
        text = .some(await model.deviceChart(song))
      }
    }
  }
}
/// A chart of plain text (no chords in brackets): shown as typed, in a fixed-width font, and not transposed.
struct PlainChartView: View {
  let text: String
  var body: some View {
    ScrollView([.vertical, .horizontal]) {
      VStack(alignment: .leading, spacing: 12) {
        Text(text).font(.system(.body, design: .monospaced)).textSelection(.enabled)
        Text("Plain text isn't transposed.").font(.footnote).foregroundStyle(Theme.mutedForeground)
      }
      .padding()
      .frame(maxWidth: .infinity, alignment: .leading)
    }
  }
}
/// Add or replace a chart: two buttons that open the intake sheet.
struct DeviceChartMenuButtons: View {
  @Environment(AppModel.self) private var model
  let song: Song
  let hasChart: Bool
  /// set here, presented by the list that owns this (a presentation on a Group is copied onto every row)
  @Binding var writing: Bool
  var showWrite = true
  @State private var intake = false
  @State private var removing = false
  var body: some View {
    Group {
      if showWrite, model.canEditChart(song) {
        Button(hasChart ? "Edit Chart" : "Write a Chart", systemImage: "square.and.pencil") { writing = true }
      }
      // each presentation hangs on its own button: on the Group, every row would get a copy that closes the other
      Button(hasChart ? "Replace Chart…" : "Add a Chart…", systemImage: "doc.badge.plus") { intake = true }
        .sheet(isPresented: $intake) { ChartIntakeSheet(song: song).themedSheet() }
      if hasChart {
        Button("Remove Chart", systemImage: "trash", role: .destructive) { removing = true }.foregroundStyle(Theme.destructive)
          .confirmationDialog("Remove the chart of \"\(song.title)\"?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove Chart", role: .destructive) { Task { await model.removeDeviceChart(song) } }
          }
      }
    }
  }
}
/// Edit title, artist and key.
struct EditDeviceSongSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let song: Song
  @State private var title = ""
  @State private var artist = ""
  @State private var key = ""
  @State private var problem: String?
  var body: some View {
    NavigationStack {
      Form {
        TextField("Title", text: $title).font(.body).themedRow()
        TextField("Artist", text: $artist).font(.body).themedRow()
        TextField("Key", text: $key).font(.body).textInputAutocapitalization(.characters).autocorrectionDisabled().themedRow()
        if let problem { Text(problem).foregroundStyle(Theme.destructive).themedRow() }
      }
      .sheetForm()
      .navigationTitle("Edit Song")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Save") {
            Task {
              if let error = await model.updateDeviceSong(song, title: title, artist: artist, key: key) { problem = error } else { dismiss() }
            }
          }
          .disabled(DisplayName.clean(title).isEmpty)
        }
      }
      .onAppear {
        title = song.title
        artist = song.artist ?? ""
        key = song.key ?? ""
      }
    }
    .presentationDetents([.medium])
  }
}
/// "Delete "<title>"?": asked once, with the size, permanent.
struct DeleteSongDialog: ViewModifier {
  @Environment(AppModel.self) private var model
  @Binding var song: Song?
  @State private var sizeText: String?
  func body(content: Content) -> some View {
    content
      .confirmationDialog("Delete \"\(song?.title ?? "")\"?", isPresented: Binding(get: { song != nil }, set: { if !$0 { song = nil } }), titleVisibility: .visible) {
        Button("Delete", role: .destructive) {
          if let song { Task { await model.deleteDeviceSong(song) } }
        }
        Button("Cancel", role: .cancel) {}
      } message: {
        Text("It will be deleted from this device and can't be recovered.\(sizeText.map { " Frees \($0)." } ?? "")")
      }
      .task(id: song?.id) {
        sizeText = nil
        guard let song, song.hasStems else { return }
        sizeText = await model.deviceBytes(song).sizeText
      }
  }
}
extension View {
  func deleteSongDialog(_ song: Binding<Song?>) -> some View { modifier(DeleteSongDialog(song: song)) }
}
/// "Delete this song?" for a folder that can't be opened: asked once, with the size, permanent.
struct DeleteBrokenDialog: ViewModifier {
  @Environment(AppModel.self) private var model
  @Binding var id: DeviceID?
  @State private var sizeText: String?
  func body(content: Content) -> some View {
    content
      .confirmationDialog("Delete this song?", isPresented: Binding(get: { id != nil }, set: { if !$0 { id = nil } }), titleVisibility: .visible) {
        Button("Delete", role: .destructive) {
          if let id { Task { await model.deleteBroken(id) } }
        }
        Button("Cancel", role: .cancel) {}
      } message: {
        Text("It can't be opened. It will be deleted from this device and can't be recovered.\(sizeText.map { " Frees \($0)." } ?? "")")
      }
      .task(id: id?.value) {
        sizeText = nil
        guard let id else { return }
        sizeText = await model.brokenBytes(id).sizeText
      }
  }
}
extension View {
  func deleteBrokenDialog(_ id: Binding<DeviceID?>) -> some View { modifier(DeleteBrokenDialog(id: id)) }
}
/// Swipe (Rename, then Delete; Delete never full-swipes) and long-press for a device song's row.
struct DeviceSongActions: ViewModifier {
  let song: Song
  @Binding var renaming: Song?
  @Binding var deleting: Song?
  func body(content: Content) -> some View {
    if song.isOnDevice {
      content
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
          Button("Edit", systemImage: "pencil") { renaming = song }.tint(Theme.brand)
          Button("Delete", systemImage: "trash", role: .destructive) { deleting = song }
        }
        .contextMenu {
          Button("Edit…", systemImage: "pencil") { renaming = song }
          Button("Delete…", systemImage: "trash", role: .destructive) { deleting = song }
        }
    } else {
      content
    }
  }
}
/// One of the two data files of a device song's page: a beat file or a chords file. "Add…" or "Replace…" picks a .json from Files, reads it
/// through the one reader and shows what it holds before anything is saved; "Remove" asks once.
struct DeviceDataFileButtons: View {
  @Environment(AppModel.self) private var model
  let song: Song
  let kind: DeviceFileKind
  let has: Bool
  @State private var picking = false
  @State private var preview: DeviceFilePreview?
  @State private var removing = false
  @State private var problem: String?
  private var noun: String { kind == .beats ? "Beat" : "Chords" }
  private var file: String { kind == .beats ? "Beat File" : "Chords File" }
  var body: some View {
    Group {
      // the presentations hang on this one button, so each is attached once
      Button("\(has ? "Replace" : "Add") \(file)…", systemImage: "doc.badge.plus") { picking = true }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.json], allowsMultipleSelection: kind == .chords) { result in
          switch result {
          case .failure(let error): if (error as? CocoaError)?.code != .userCancelled { problem = DeviceFileError.unreadable.localizedDescription }
          case .success(let urls):
            guard !urls.isEmpty else { return }
            Task {
              switch await model.previewDeviceFile(urls, kind: kind, song: song) {
              case .success(let found): preview = found
              case .failure(let error): problem = error.localizedDescription
              }
            }
          }
        }
        .confirmationDialog("\(has ? "Replace" : "Add") this \(file.lowercased())?", isPresented: Binding(get: { preview != nil }, set: { if !$0 { preview = nil } }), titleVisibility: .visible, presenting: preview) { found in
          Button(has ? "Replace" : "Add") { Task { problem = await model.saveDeviceFile(found) } }
          Button("Cancel", role: .cancel) {}
        } message: { found in
          Text([found.summary, found.note].compactMap { $0 }.joined(separator: "\n"))
        }
        .alert("Couldn’t Use File", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
          Button("OK") { problem = nil }
        } message: {
          Text(problem ?? "")
        }
      if has {
        Button("Remove \(noun)", systemImage: "trash", role: .destructive) { removing = true }.foregroundStyle(Theme.destructive)
          .confirmationDialog("Remove the \(noun.lowercased()) of \"\(song.title)\"?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove \(noun)", role: .destructive) {
              Task { problem = kind == .beats ? await model.saveBeats(song, nil) : await model.saveChords(song, nil) }
            }
          }
      }
    }
  }
}
/// The song page's "About" sheet part for a song of this device: where it lives, its beat and chords files, its chart, edit and delete.
struct DeviceSongSection: View {
  @Environment(AppModel.self) private var model
  let song: Song
  @State private var entry: DeviceLibrary.Entry?
  @State private var chords: String?
  /// set here, presented by the About sheet's list (not by a row: rows off screen are not built, and a presentation on a
  /// Group is copied onto each section, so two of them opened and closed each other)
  @Binding var editing: Bool
  @Binding var writing: Bool
  @Binding var deleting: Song?
  var body: some View {
    Group {
      if song.hasStems {
        Section {
          LabeledContent("Beat", value: entry?.music.map { "\(Beats.describe(bpm: $0.bpm, meter: $0.meter)) · \($0.beats.count) beats" } ?? "None")
          DeviceDataFileButtons(song: song, kind: .beats, has: entry?.music != nil)
          LabeledContent("Chords", value: chords ?? "None")
          DeviceDataFileButtons(song: song, kind: .chords, has: chords != nil)
        } header: {
          ListHeader(title: "Beat and Chords")
        }.themedRow()
      }
      Section {
        if !song.hasStems, entry?.stemsMissing == true {
          Text("Stems aren't on this device.").foregroundStyle(Theme.mutedForeground)
        }
        DeviceChartMenuButtons(song: song, hasChart: entry?.hasChart ?? false, writing: $writing)
        Button("Edit Song Info", systemImage: "pencil") { editing = true }
      } header: {
        ListHeader(title: "Chart and Song Info")
      } footer: {
        Text("Saved on this device only.")
      }.themedRow()
      Section {
        Button("Delete Song", systemImage: "trash", role: .destructive) { deleting = song }.foregroundStyle(Theme.destructive)
      }.themedRow()
    }
    // loading only (each section may run it; it only reads)
    .task(id: model.chartRevision[song.id, default: 0]) {
      entry = await model.deviceEntry(song)
      chords = await model.deviceChordsSummary(song)
    }
  }
}
