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

  private var dirty: Bool { initial.map { Self.same($0, text) == false } ?? false }
  /// the same chart, whatever line endings the text view uses
  private static func same(_ a: String, _ b: String) -> Bool {
    a.replacingOccurrences(of: "\r\n", with: "\n") == b.replacingOccurrences(of: "\r\n", with: "\n")
  }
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
            .controlSize(.large)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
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
          Button("Cancel") { leave() }.keyboardShortcut(.cancelAction).disabled(saving).frame(minHeight: 44)
        }
        ToolbarItem(placement: .confirmationAction) {
          Button(saving ? "Saving…" : "Save") { Task { await save() } }.disabled(!dirty || saving || blank || tooLong).frame(minHeight: 44)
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
        Button("Don't Save", role: .destructive) { if !saving { dismiss() } }
        Button("Cancel", role: .cancel) {}
      }
    }
    .interactiveDismissDisabled(dirty || saving)
    // a swipe down with unsaved changes asks the same question as Cancel
    .background(DismissAttempt { if !saving { leave() } })
    .task {
      guard app.canEditChart(song) else { dismiss(); return }
      let stored = await app.deviceChart(song)
      hadChart = stored?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
      var start = hadChart ? stored! : ChartEditText.template(title: DisplayName.clean(song.title), key: song.key)
      initial = start
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_EDIT_TEXT=<text> adds text, so the editor is dirty
        let env = ProcessInfo.processInfo.environment
        if let extra = env["WORSHIPHUB_EDIT_TEXT"] { start += "\n" + extra }
        text = start
        // WORSHIPHUB_EDIT_ACT=save|cancel|key|chord|section|cue presses that control once, as a tap would
        switch env["WORSHIPHUB_EDIT_ACT"] {
        case "save": await save()
        case "cancel": leave()
        case "key": insertLine(ChartEditText.keyChange("D"))
        case "chord": edit { ChartEditText.insertChord(into: $0, replacing: $1) }
        case "section": insertLine(ChartEditText.heading("Verse", in: text))
        case "cue": insertLine(ChartEditText.cue(app.player.position))
        case "preview": page = .preview
        default: break
        }
      #else
        text = start
      #endif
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
      .disabled(saving)
      .scrollContentBackground(.hidden)
      .foregroundStyle(Theme.foreground)
      .padding(.horizontal, 8)
  }

  private var preview: some View {
    let plain = ChartText.isPlain(text)
    let chart = Chart.parse(text)
    let display = ChordDisplay(chartKey: chart.key.isEmpty ? (song.key ?? "") : chart.key, transpose: 0, numbers: SongPrefs.numbers)
    return VStack(alignment: .leading, spacing: 0) {
      VStack(alignment: .leading, spacing: 6) {
        Text(ChartText.summary(text)).font(.footnote).foregroundStyle(Theme.mutedForeground)
        if tooLong { Text("This chart is too long.").font(.footnote).problemText() }
      }
      .padding([.horizontal, .top])
      if plain {
        // the same view as the song page
        PlainChartView(text: text)
      } else {
        ScrollView {
          VStack(alignment: .leading, spacing: 18) {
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
          .padding()
          .frame(maxWidth: .infinity, alignment: .leading)
        }
      }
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
    // the text as submitted: editing and leaving are off while it is written, and only this snapshot counts as saved
    let snapshot = text
    saving = true
    problem = nil
    defer { saving = false }
    switch await app.saveDeviceChartText(song, snapshot) {
    case .success:
      initial = snapshot
      if text == snapshot { dismiss() }
    case .failure(let error):
      problem = error.localizedDescription
    }
  }
}

/// Tells the editor that a dirty sheet was swiped down (which `interactiveDismissDisabled` refuses), so it can ask "Save your changes?".
/// It sits in front of the sheet's own delegate and passes everything else on.
private struct DismissAttempt: UIViewControllerRepresentable {
  let attempted: () -> Void
  func makeUIViewController(context: Context) -> Probe { Probe(attempted) }
  func updateUIViewController(_ controller: Probe, context: Context) {
    controller.attempted = attempted
    controller.attach()
  }
  final class Probe: UIViewController {
    var attempted: () -> Void
    private var proxy: Proxy?
    init(_ attempted: @escaping () -> Void) {
      self.attempted = attempted
      super.init(nibName: nil, bundle: nil)
      view.isHidden = true
    }
    required init?(coder: NSCoder) { nil }
    override func viewDidAppear(_ animated: Bool) {
      super.viewDidAppear(animated)
      attach()
    }
    /// Puts the proxy in front of the sheet's delegate, again if SwiftUI replaced it (it does when the sheet updates).
    func attach() {
      guard let controller = parent?.presentationController ?? presentationController else { return }
      if let proxy, controller.delegate === proxy { return }
      let next = Proxy(original: controller.delegate) { [weak self] in self?.attempted() }
      proxy = next
      controller.delegate = next
    }
  }
  final class Proxy: NSObject, UIAdaptivePresentationControllerDelegate {
    weak var original: UIAdaptivePresentationControllerDelegate?
    let attempted: () -> Void
    init(original: UIAdaptivePresentationControllerDelegate?, attempted: @escaping () -> Void) {
      self.original = original
      self.attempted = attempted
    }
    func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
      original?.presentationControllerDidAttemptToDismiss?(presentationController)
      attempted()
    }
    override func responds(to selector: Selector!) -> Bool { super.responds(to: selector) || original?.responds(to: selector) == true }
    override func forwardingTarget(for selector: Selector!) -> Any? { original?.responds(to: selector) == true ? original : nil }
  }
}
