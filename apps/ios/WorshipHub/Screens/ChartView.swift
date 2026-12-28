import SwiftUI
import WorshipHubKit
import WorshipHubMusic

/// A song's chart: its sections, chords over the words, in the key the song is played in (shared with Practice), as
/// letters or Nashville numbers. While the song plays in Practice, the section being played is marked.
struct ChartView: View {
  @Environment(AppModel.self) private var app
  let song: Song
  /// a service plays it in its own key: semitones from the recording, used when nothing is saved for the song
  var serviceShift: Int?
  /// the key bar at the bottom; off in the player, which has its own
  var showsKeyBar = true

  @State private var chart: Chart?
  @State private var loading = true
  @State private var problem: String?
  @State private var note: String?
  @State private var key = 0
  @State private var numbers = SongPrefs.numbers
  @State private var scale = SongPrefs.scale
  /// the size while two fingers pinch; kept when they let go
  @GestureState private var pinch = 1.0
  @State private var follow = SongPrefs.follow

  static let scaleRange = 0.6...2.5
  private var shownScale: Double { min(Self.scaleRange.upperBound, max(Self.scaleRange.lowerBound, scale * pinch)) }
  /// this song is the one open in the player
  private var isOpen: Bool { app.player.song?.id == song.id && app.player.phase == .ready }
  private var hasCues: Bool { chart?.sections.contains { $0.t != nil } ?? false }

  /// the key it is shown in: the player's while this song is open in it, so the two always agree
  private var shownKey: Int { app.player.song?.id == song.id ? app.player.key : key }
  private var display: ChordDisplay { ChordDisplay(chartKey: chartKey, transpose: shownKey, numbers: numbers) }
  private var chartKey: String { chart?.key.isEmpty == false ? chart!.key : (song.key ?? "") }
  /// the section being played, while this song is open in the player
  private var playing: Int? {
    guard isOpen else { return nil }
    return chart?.activeSection(at: app.player.position)
  }

  var body: some View {
    Group {
      if let chart {
        ScrollViewReader { proxy in
          ScrollView {
            // not lazy: a chart is short, and scrolling to a section needs every section's real height
            VStack(alignment: .leading, spacing: 18 * shownScale) {
              ForEach(Array(chart.sections.enumerated()), id: \.offset) { i, section in
                SectionView(section: section, display: display, scale: shownScale, current: playing == i) {
                  // a tap on a section's name plays from there
                  if isOpen, let t = section.t { app.player.seek(to: t) }
                }
                .id(i)
              }
            }
            .padding()
            .frame(maxWidth: .infinity, alignment: .leading)
          }
          .simultaneousGesture(
            MagnifyGesture()
              .updating($pinch) { value, state, _ in state = value.magnification }
              .onEnded { value in
                scale = min(Self.scaleRange.upperBound, max(Self.scaleRange.lowerBound, scale * value.magnification))
                SongPrefs.scale = scale
              }
          )
          .onChange(of: playing) { _, now in
            if follow, let now { withAnimation { proxy.scrollTo(now, anchor: .top) } }
          }
          .onChange(of: follow) { _, on in
            if on, let now = playing { withAnimation { proxy.scrollTo(now, anchor: .top) } }
          }
          .onAppear {
            // back on the chart while the song plays: straight to where it is
            if follow, let now = playing { proxy.scrollTo(now, anchor: .top) }
          }
        }
      } else if loading {
        ProgressView()
      } else if let problem {
        ContentUnavailableView {
          Label("Can't Load the Chart", systemImage: "wifi.exclamationmark")
        } description: {
          Text(problem)
        } actions: {
          Button("Try Again") { Task { await load() } }
        }
      } else {
        ContentUnavailableView("No Chart Yet", systemImage: "music.note.list")
      }
    }
    .toolbar {
      if chart != nil {
        if isOpen && hasCues {
          ToolbarItem(placement: .topBarTrailing) {
            Button {
              follow.toggle()
              SongPrefs.follow = follow
            } label: {
              Label(follow ? "Following the Song" : "Not Following", systemImage: follow ? "location.fill" : "location.slash")
            }
            .accessibilityValue(follow ? "On" : "Off")
          }
        }
        ToolbarItem(placement: .topBarTrailing) { settings }
      }
    }
    .safeAreaInset(edge: .bottom) { if chart != nil && showsKeyBar { keyBar } }
    .modifier(NoteOverlay(note: $note))
    .task(id: "\(song.id) \(app.chartRevision[song.id] ?? 0)") { await load() }
    .onAppear { key = savedKey }
  }

  private var savedKey: Int {
    let saved = SongPrefs.key(song.id)
    return saved != 0 ? saved : (serviceShift ?? 0)
  }

  private func load() async {
    problem = nil
    // the saved copy at once, then the server's answer (nothing new: 304, nothing downloaded)
    if let data = await app.saved.file(song.id, "chart.pro") { chart = Self.parse(data) }
    loading = chart == nil
    defer { loading = false }
    do {
      let data = try await app.saved.refreshFile(app.api, song.id, "chart.pro")
      chart = data.flatMap(Self.parse)
    } catch {
      if !(error.isOffline && chart != nil) { problem = error.message }
    }
  }

  private static func parse(_ data: Data) -> Chart? {
    let text = String(decoding: data, as: UTF8.self)
    return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : Chart.parse(text)
  }

  private var settings: some View {
    Menu {
      Picker("Chords", selection: Binding(get: { numbers }, set: { numbers = $0; SongPrefs.numbers = $0 })) {
        Text("Letters").tag(false)
        Text("Numbers").tag(true)
      }
      .disabled(!display.canNumber)
      Section("Text Size (or pinch the chart)") {
        Button("Larger", systemImage: "textformat.size.larger") { resize(1.2) }.disabled(scale >= Self.scaleRange.upperBound)
        Button("Smaller", systemImage: "textformat.size.smaller") { resize(1 / 1.2) }.disabled(scale <= Self.scaleRange.lowerBound)
        Button("Normal Size", systemImage: "textformat.size") { scale = 1; SongPrefs.scale = 1 }.disabled(scale == 1)
      }
      // in the player, its own menu has it
      if showsKeyBar { RefreshSongButton(song: song, note: $note) }
      if hasCues {
        Toggle("Follow the Song", systemImage: "location", isOn: Binding(get: { follow }, set: { follow = $0; SongPrefs.follow = $0 }))
      }
    } label: {
      Label("View", systemImage: "textformat.size")
    }
  }

  private func resize(_ by: Double) {
    scale = min(Self.scaleRange.upperBound, max(Self.scaleRange.lowerBound, scale * by))
    SongPrefs.scale = scale
  }

  /// the key, within reach of the thumb; Practice follows it
  private var keyBar: some View {
    HStack(spacing: 0) {
      Button { move(-1) } label: { Image(systemName: "minus").frame(width: 44, height: 44) }
        .accessibilityLabel("Key down")
      Text(keyText).font(.subheadline.monospacedDigit()).frame(minWidth: 90)
        .accessibilityLabel("Key")
      Button { move(1) } label: { Image(systemName: "plus").frame(width: 44, height: 44) }
        .accessibilityLabel("Key up")
    }
    .buttonStyle(.plain)
    .padding(.horizontal, 8)
    .glassEffect(.regular, in: .capsule)
    .padding(.bottom, 8)
  }

  private var keyText: String {
    let name = display.sounding?.name ?? "Key"
    return shownKey == 0 ? name : "\(name) (\(shownKey > 0 ? "+" : "")\(shownKey))"
  }

  private func move(_ by: Int) {
    key = min(6, max(-6, shownKey + by))
    if app.player.song?.id == song.id { app.player.setKey(key) } else { SongPrefs.setKey(key, for: song.id) }
  }
}

/// One section: its name, then its lines.
private struct SectionView: View {
  let section: ChartSection
  let display: ChordDisplay
  let scale: Double
  let current: Bool
  let jump: () -> Void

  var body: some View {
    VStack(alignment: .leading, spacing: 6 * scale) {
      if !section.label.isEmpty {
        Button(action: jump) {
          Text(section.label)
            .font(.system(size: 13 * scale, weight: .semibold))
            .textCase(.uppercase)
            .foregroundStyle(current ? Color.accentColor : .secondary)
            .frame(minHeight: 28, alignment: .leading)
        }
        .buttonStyle(.plain)
        .disabled(section.t == nil)
        .accessibilityHint(section.t == nil ? "" : "Plays from here")
      }
      ForEach(Array(section.lines.enumerated()), id: \.offset) { _, line in
        LineView(line: line, display: display, scale: scale)
      }
    }
    .padding(.leading, 10)
    .overlay(alignment: .leading) {
      Rectangle().fill(current ? Color.accentColor : Color.secondary.opacity(0.25)).frame(width: current ? 3 : 1)
    }
  }
}

/// A line: chords over the words. It wraps like text: every word is a piece, and a chord rides on the word it starts on.
private struct LineView: View {
  let line: ChartLine
  let display: ChordDisplay
  let scale: Double

  private struct Piece: Hashable {
    var chord: String
    var keyTag: String?
    var text: String
  }

  private var pieces: [Piece] {
    var out: [Piece] = []
    for segment in line {
      let chord = segment.chord.isEmpty ? "" : display.show(segment.chord, key: segment.key)
      let tag = segment.change == true ? segment.key.map(display.tag) : nil
      // the chord sits on the first word; the other words of the segment wrap on their own
      let words = segment.text.split(separator: " ", omittingEmptySubsequences: false).map(String.init)
      for (i, word) in words.enumerated() {
        let spaced = i < words.count - 1 ? word + " " : word
        if i == 0 { out.append(Piece(chord: chord, keyTag: tag, text: spaced)) } else if !spaced.isEmpty { out.append(Piece(chord: "", text: spaced)) }
      }
    }
    return out
  }

  var body: some View {
    let kind = Chart.kind(of: line)
    FlowLayout(spacing: 0, lineSpacing: 4 * scale) {
      ForEach(Array(pieces.enumerated()), id: \.offset) { _, piece in
        VStack(alignment: .leading, spacing: 0) {
          if kind != .words {
            HStack(spacing: 4) {
              if let tag = piece.keyTag {
                Text("Key \(tag)").font(.system(size: 11 * scale, weight: .semibold)).padding(.horizontal, 4).background(.tint.opacity(0.15), in: .capsule)
              }
              Text(piece.chord.isEmpty ? " " : piece.chord + (kind == .chords ? "  " : " "))
                .font(.system(size: 15 * scale, weight: .bold))
                .foregroundStyle(.tint)
            }
          }
          if kind != .chords {
            Text(piece.text.isEmpty ? " " : piece.text).font(.system(size: 17 * scale))
          }
        }
      }
    }
  }
}

/// Lays its pieces out left to right and wraps to a new row when the next would not fit.
struct FlowLayout: Layout {
  var spacing: CGFloat = 0
  var lineSpacing: CGFloat = 4

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let rows = arrange(subviews, width: proposal.width ?? .infinity)
    return CGSize(width: rows.map(\.width).max() ?? 0, height: rows.reduce(0) { $0 + $1.height } + lineSpacing * CGFloat(max(0, rows.count - 1)))
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    var y = bounds.minY
    for row in arrange(subviews, width: bounds.width) {
      var x = bounds.minX
      for i in row.items {
        let size = subviews[i].sizeThatFits(.unspecified)
        subviews[i].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
        x += size.width + spacing
      }
      y += row.height + lineSpacing
    }
  }

  private struct Row { var items: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

  private func arrange(_ subviews: Subviews, width: CGFloat) -> [Row] {
    var rows: [Row] = [Row()]
    for i in subviews.indices {
      let size = subviews[i].sizeThatFits(.unspecified)
      if !rows[rows.count - 1].items.isEmpty && rows[rows.count - 1].width + spacing + size.width > width { rows.append(Row()) }
      var row = rows[rows.count - 1]
      row.width += (row.items.isEmpty ? 0 : spacing) + size.width
      row.height = max(row.height, size.height)
      row.items.append(i)
      rows[rows.count - 1] = row
    }
    return rows
  }
}
