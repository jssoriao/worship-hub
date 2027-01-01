import SwiftUI
import UniformTypeIdentifiers
import WorshipHubKit
import WorshipHubMusic
/// What the `+` menu starts.
enum ImportPick: Identifiable, Equatable {
  case stems
  case chartOnly
  var id: String { self == .stems ? "stems" : "chartOnly" }
}
/// A chart waiting for a look before it is saved.
struct ChartDraft: Identifiable {
  let id = UUID()
  /// the song it goes to; nil for a new chart-only song
  var song: Song?
  var data: Data
}
enum ChartPick {
  /// the chart types a person can pick
  static var types: [UTType] {
    [.plainText, .text] + ["pro", "cho", "chordpro", "crd"].compactMap { UTType(filenameExtension: $0) }
  }
  /// Reads a picked chart file: at most the chart cap, and not a PDF, Word file or image.
  static func read(_ url: URL) -> Result<Data, ImportError> {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    if let type = try? url.resourceValues(forKeys: [.contentTypeKey]).contentType, type.conforms(to: .pdf) || type.conforms(to: .image) { return .failure(.notTextChart) }
    guard let handle = try? FileHandle(forReadingFrom: url) else { return .failure(.damaged) }
    defer { try? handle.close() }
    let data = (try? handle.read(upToCount: ChartFileText.maxBytes + 1)) ?? Data()
    guard data.count <= ChartFileText.maxBytes else { return .failure(.notTextChart) }
    return .success(data)
  }
}
/// The `+` menu: two entries.
struct ImportMenu: View {
  @Binding var pick: ImportPick?
  /// the main action of an empty screen: the brand button
  var prominent = false
  var body: some View {
    Menu {
      Button("Add Stems…", systemImage: "waveform") { pick = .stems }
      Button("Chart Only…", systemImage: "music.note.list") { pick = .chartOnly }
    } label: {
      if prominent {
        Label("Import", systemImage: "plus")
          .font(.body.weight(.semibold))
          .foregroundStyle(Theme.brandForeground)
          .padding(.horizontal, 28)
          .frame(minHeight: 50)
          .background(Theme.brandGradient, in: .capsule)
      } else {
        Label("Import", systemImage: "plus")
      }
    }
  }
}
/// The empty device library: what to do first.
struct DeviceEmptyState: View {
  @Environment(AppModel.self) private var model
  @Binding var pick: ImportPick?
  var body: some View {
    ContentUnavailableView {
      Label("No Songs", systemImage: "music.note")
    } description: {
      Text("Add a folder or zip of stems, or just a chart.")
      if let problem = model.problem { Text(problem) }
    } actions: {
      ImportMenu(pick: $pick, prominent: true)
      if !model.isSignedIn { Button("Sign In to a Church") { model.requestSwitch(.signIn) } }
    }
  }
}
/// Everything the device library adds to the song list: the picker, naming and progress, chart-only, "Stop playing?" and results.
struct DeviceLibraryTools: ViewModifier {
  @Environment(AppModel.self) private var model
  @Binding var pick: ImportPick?
  func body(content: Content) -> some View {
    @Bindable var model = model
    content
      .fileImporter(isPresented: Binding(get: { pick == .stems }, set: { if !$0 && pick == .stems { pick = nil } }), allowedContentTypes: [.folder, .zip, .audio], allowsMultipleSelection: true) { result in
        pick = nil
        guard case .success(let urls) = result, !urls.isEmpty else { return }
        Task { await model.scanImport(urls) }
      }
      .sheet(isPresented: Binding(get: { pick == .chartOnly }, set: { if !$0 && pick == .chartOnly { pick = nil } })) {
        ChartIntakeSheet(song: nil).themedSheet()
      }
      .sheet(isPresented: Binding(get: { model.importing != nil }, set: { if !$0 { model.cancelImport() } })) {
        ImportingSheet().interactiveDismissDisabled().themedSheet()
      }
      .confirmationDialog(
        model.switchRequest == .openIn ? "Add this zip to On This Device?" : "Stop playing \(model.player.song?.title ?? "this song")?",
        isPresented: Binding(get: { model.switchRequest != nil }, set: { if !$0 { model.cancelSwitch() } }),
        titleVisibility: .visible
      ) {
        Button(model.switchRequest == .openIn ? "Stop and Add" : "Stop and Switch", role: .destructive) { model.confirmSwitch() }
        Button("Cancel", role: .cancel) { model.cancelSwitch() }
      } message: {
        Text(model.switchRequest == .openIn ? "The song that's playing will stop and On This Device will open." : "Songs stay in their own library.")
      }
      .alert("Import", isPresented: Binding(get: { model.importResult != nil }, set: { if !$0 { model.importResult = nil } })) {
        Button("OK") { model.importResult = nil }
      } message: {
        Text(model.importResult ?? "")
      }
  }
}
extension View {
  func deviceLibraryTools(pick: Binding<ImportPick?>) -> some View { modifier(DeviceLibraryTools(pick: pick)) }
}
/// The scan summary with a title field, then progress.
struct ImportingSheet: View {
  @Environment(AppModel.self) private var model
  @State private var title = ""
  @State private var seeded = false
  var body: some View {
    NavigationStack {
      Form {
        if let state = model.importing {
          switch state.stage {
          case .scanning:
            HStack { ProgressView(); Text("Reading…").padding(.leading, 8) }.themedRow()
          case .ready:
            Section {
              Text(state.summary)
              ForEach(state.warnings, id: \.self) { Label($0, systemImage: "exclamationmark.triangle").foregroundStyle(Theme.warning) }
            }.themedRow()
            Section { TextField("Title", text: $title).font(.body) } header: { ListHeader(title: "Title") }.themedRow()
          case .copying(let done, let total):
            Section {
              ProgressView(value: Double(done), total: Double(max(total, 1)))
              Text("Keep Worship Hub open.").foregroundStyle(Theme.mutedForeground)
            }.themedRow()
          }
        }
      }
      .sheetForm()
      .navigationTitle("Add to On This Device")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.cancelImport() } }
        if case .ready? = model.importing?.stage {
          ToolbarItem(placement: .confirmationAction) { Button("Import") { model.runImport(title: title) } }
        }
      }
      .onChange(of: model.importing?.title, initial: true) { _, suggested in
        if !seeded, let suggested { title = suggested; seeded = true }
      }
    }
    .presentationDetents([.medium])
  }
}
/// One look at a chart before it is saved: the text as received and one line about what the parser found.
struct ChartPreviewSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let song: Song?
  let data: Data
  var onSaved: () -> Void = {}
  @State private var title = ""
  @State private var problem: String?
  @State private var hasChart = false
  private var parsed: Result<String, ImportError> { Result { try ChartFileText.validate(data) }.mapError { $0 as? ImportError ?? .notTextChart } }
  private var cleanTitle: String { DisplayName.clean(title) }
  var body: some View {
    NavigationStack {
      Form {
        if song == nil { Section { TextField("Title", text: $title).font(.body) } header: { ListHeader(title: "Title") }.themedRow() }
        switch parsed {
        case .success(let text):
          Section {
            Text(ChartText.summary(text)).font(.subheadline).foregroundStyle(Theme.mutedForeground)
            ScrollView { Text(text).font(.system(.footnote, design: .monospaced)).frame(maxWidth: .infinity, alignment: .leading) }
              .frame(minHeight: 160, maxHeight: 320)
          }.themedRow()
        case .failure(let error):
          Section { Label(error.localizedDescription, systemImage: "exclamationmark.triangle").foregroundStyle(Theme.destructive) }.themedRow()
        }
        if let problem { Section { Text(problem).foregroundStyle(Theme.destructive) }.themedRow() }
      }
      .sheetForm()
      .navigationTitle(song == nil ? "Chart Only" : "Chart")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button(hasChart ? "Replace Chart" : "Save") { Task { await save() } }
            .disabled((try? parsed.get()) == nil || (song == nil && cleanTitle.isEmpty))
        }
      }
      .task { if let song { hasChart = await model.deviceChart(song) != nil } }
    }
  }
  private func save() async {
    if let song {
      switch await model.importDeviceChart(song, data) {
      case .success:
        dismiss()
        onSaved()
      case .failure(let error): problem = error.localizedDescription
      }
    } else if let error = await model.createChartOnly(title: cleanTitle, data: data) {
      problem = error.localizedDescription
    } else {
      dismiss()
      onSaved()
    }
  }
}
/// Where a chart comes from: pasted text or a file. Both end in the preview.
struct ChartIntakeSheet: View {
  @Environment(\.dismiss) private var dismiss
  let song: Song?
  @State private var draft: ChartDraft?
  @State private var picking = false
  @State private var problem: String?
  var body: some View {
    NavigationStack {
      Form {
        Section {
          PasteButton(payloadType: String.self) { strings in
            guard let text = strings.first else { return }
            Task { @MainActor in
              draft = ChartDraft(song: song, data: Data(text.utf8))
            }
          }
          .labelStyle(.titleAndIcon)
          Button("Import a Chart File…", systemImage: "doc") { picking = true }
        }.themedRow()
        if let problem { Section { Text(problem).foregroundStyle(Theme.destructive) }.themedRow() }
      }
      .sheetForm()
      .navigationTitle(song == nil ? "Chart Only" : "Add a Chart")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
      .fileImporter(isPresented: $picking, allowedContentTypes: ChartPick.types) { result in
        guard case .success(let url) = result else { return }
        switch ChartPick.read(url) {
        case .success(let data): draft = ChartDraft(song: song, data: data)
        case .failure(let error): problem = error.localizedDescription
        }
      }
      .sheet(item: $draft, onDismiss: { if song != nil || problem == nil { } }) { draft in
        ChartPreviewSheet(song: draft.song, data: draft.data, onSaved: { dismiss() }).themedSheet()
      }
    }
    .presentationDetents([.medium])
  }
}

extension View {
  /// A sheet of the device library on the app's theme: its form or list shows the sheet's glass, not the system grey.
  func themedSheet() -> some View {
    scrollContentBackground(.hidden).presentationBackground { SheetBackground() }
  }
}
