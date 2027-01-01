import SwiftUI
import WorshipHubKit
import WorshipHubMusic

/// A device song's chart as ChordPro text: chords in brackets, sections, key changes, and cues that tie a section to the playhead
/// (Mark Cue, while the song is open in the player). Edit and Preview are tabs on a phone, side by side on a wide screen. Saving
/// goes through the same journalled write as an import. Leaving with changes asks first.
struct ChartEditorView: View {
  @Environment(AppModel.self) private var app
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  let song: Song
  @State private var initial: String?
  @State private var text = ""
  @State private var selection: TextSelection?
  @State private var page = Page.edit
  @State private var saving = false
  @State private var problem: String?
  @State private var asking = false
  @FocusState private var focused: Bool
  private enum Page: String, CaseIterable { case edit = "Edit", preview = "Preview" }

  private var dirty: Bool { initial != nil && text != initial }
  private var blank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
  private var tooLong: Bool { text.utf8.count > ChartFileText.maxBytes }
  /// the song is open in the player, so Mark Cue has a playhead to read
  private var playing: Bool { app.player.song?.id == song.id && app.player.phase == .ready }
  @State private var hadChart = false

  var body: some View {
    NavigationStack {
      Group {
        if initial == nil {
          ProgressView()
        } else if width == .regular {
          HStack(spacing: 0) {
            editor
            Divider()
            preview
          }
        } else {
          VStack(spacing: 0) {
            Picker("Show", selection: $page) {
              ForEach(Page.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.bottom, 8)
            if page == .edit { editor } else { preview }
          }
        }
      }
      .navigationTitle(hadChart ? "Edit Chart" : "Write a Chart")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          // Esc on a hardware keyboard presses this button
          Button("Cancel") { leave() }.keyboardShortcut(.cancelAction).frame(minHeight: 44)
        }
        ToolbarItem(placement: .confirmationAction) {
          Button(saving ? "Saving…" : "Save") { Task { await save() } }.disabled(!dirty || saving || blank).frame(minHeight: 44)
        }
        ToolbarItemGroup(placement: .keyboard) { keyboardBar }
      }
      .safeAreaInset(edge: .top) {
        if let problem {
          Text(problem).font(.footnote).problemText().frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal)
        }
      }
      .confirmationDialog("Save your changes?", isPresented: $asking, titleVisibility: .visible) {
        Button("Save") { Task { await save() } }
        Button("Don't Save", role: .destructive) { dismiss() }
        Button("Cancel", role: .cancel) {}
      }
    }
    .interactiveDismissDisabled(dirty)
    .task {
      guard app.canEditChart(song) else { dismiss(); return }
      let stored = await app.deviceChart(song)
      hadChart = stored?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
      var start = hadChart ? stored! : ChartEditText.template(title: DisplayName.clean(song.title), key: song.key)
      initial = start
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_EDIT_TEXT=<text> adds text, so the editor is dirty
        if let extra = ProcessInfo.processInfo.environment["WORSHIPHUB_EDIT_TEXT"] { start += "\n" + extra }
      #endif
      text = start
    }
  }

  private func leave() {
    if dirty { asking = true } else { dismiss() }
  }

  private var editor: some View {
    TextEditor(text: $text, selection: $selection)
      .font(.system(.body, design: .monospaced))
      .autocorrectionDisabled()
      .textInputAutocapitalization(.never)
      .focused($focused)
      .scrollContentBackground(.hidden)
      .foregroundStyle(Theme.foreground)
      .padding(.horizontal, 8)
  }

  private var preview: some View {
    let plain = ChartText.isPlain(text)
    let chart = Chart.parse(text)
    let display = ChordDisplay(chartKey: chart.key.isEmpty ? (song.key ?? "") : chart.key, transpose: 0, numbers: SongPrefs.numbers)
    return ScrollView {
      VStack(alignment: .leading, spacing: 18) {
        Text(ChartText.summary(text)).font(.footnote).foregroundStyle(Theme.mutedForeground)
        if tooLong { Text("This chart is too long.").font(.footnote).problemText() }
        if plain {
          Text(text).font(.system(.body, design: .monospaced)).foregroundStyle(Theme.foreground)
        } else {
          ForEach(SheetSource.blocks(chart)) { block in
            VStack(alignment: .leading, spacing: 6) {
              if !block.label.isEmpty {
                Text(block.label).font(.system(size: 13, weight: .semibold)).textCase(.uppercase).foregroundStyle(Theme.mutedForeground)
              }
              ForEach(Array(block.rows.enumerated()), id: \.offset) { _, item in
                if case .chartLine(let line) = item { LineView(line: line, display: display, scale: 1) }
              }
            }
          }
        }
      }
      .padding()
      .frame(maxWidth: .infinity, alignment: .leading)
    }
  }

  /// Over the keyboard: a chord, a section, a key change, a cue.
  @ViewBuilder private var keyboardBar: some View {
    Button { edit { ChartEditText.insertChord(into: $0, replacing: $1) } } label: { Text("[ ]").font(.body.monospaced()).frame(minWidth: 44, minHeight: 44) }
      .accessibilityLabel("Chord")
    Menu("Section") {
      ForEach(ChartEditText.sectionNames, id: \.self) { name in
        Button(name) { insertLine(ChartEditText.heading(name, in: text)) }
      }
    }
    .frame(minHeight: 44)
    Menu("Key change") {
      ForEach(ChartEditText.keys, id: \.self) { key in Button(key) { insertLine(ChartEditText.keyChange(key)) } }
    }
    .frame(minHeight: 44)
    Button("Mark Cue") { insertLine(ChartEditText.cue(app.player.position)) }
      .disabled(!playing)
      .frame(minHeight: 44)
    Spacer()
    Button("Done") { focused = false }.frame(minHeight: 44)
  }

  private func insertLine(_ line: String) { edit { ChartEditText.insertLine(line, into: $0, replacing: $1) } }

  /// Changes the text at the cursor (the end when there is none) and puts the cursor after the change.
  private func edit(_ change: (String, Range<String.Index>) -> (text: String, cursor: String.Index)) {
    var range = text.endIndex..<text.endIndex
    if case .selection(let r)? = selection?.indices, r.lowerBound >= text.startIndex, r.upperBound <= text.endIndex { range = r }
    let (next, cursor) = change(text, range)
    let offset = next.distance(from: next.startIndex, to: cursor)
    text = next
    selection = TextSelection(insertionPoint: text.index(text.startIndex, offsetBy: offset))
  }

  private func save() async {
    guard !saving else { return }
    if tooLong { problem = "This chart is too long."; return }
    saving = true
    problem = nil
    defer { saving = false }
    switch await app.saveDeviceChartText(song, text) {
    case .success:
      initial = text
      dismiss()
    case .failure(let error):
      problem = error.localizedDescription
    }
  }
}
