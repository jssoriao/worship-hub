import SwiftUI
import WorshipHubKit
import WorshipHubMusic

/// A song's chart, in the key the song is played in (shared with Practice), as letters or Nashville numbers. Drawn from the
/// song's analysis when an editor marked it ready for charts (it can then follow the song by section or by the word being
/// sung), else from its ChordPro chart (by section, from its cues). One long scroll or pages to swipe; the sections down the
/// side go straight to one.
struct ChartView: View {
  @Environment(AppModel.self) private var app
  let song: Song
  /// a service plays it in its own key: semitones from the recording, used when nothing is saved for the song
  var serviceShift: Int?
  /// the key bar at the bottom; off in the player, which has its own
  var showsKeyBar = true

  @State private var chart: Chart?
  @State private var analysis: Analysis?
  @State private var loading = true
  @State private var problem: String?
  @State private var note: String?
  @State private var key = 0
  @State private var numbers = SongPrefs.numbers
  @State private var scale = SongPrefs.scale
  /// the size while two fingers pinch; kept when they let go
  @GestureState private var pinch = 1.0
  @State private var follow = SongPrefs.follow
  @State private var pages = SongPrefs.pages
  /// what is being played: the section, and the sung line (analysis sheets)
  @State private var nowBlock: Int?
  @State private var nowLine: UnitID?
  // pages
  @State private var scroller = ScrollPosition(edge: .leading)
  @State private var page = 0
  @State private var pageWidth: CGFloat = 1
  @State private var unitPages: [UnitID: Int] = [:]
  // one long scroll
  @State private var request: ScrollRequest?

  private struct ScrollRequest: Equatable {
    let id: AnyHashable
    let anchor: UnitPoint
    let n: Int
  }

  static let scaleRange = 0.6...2.5
  private var shownScale: Double { min(Self.scaleRange.upperBound, max(Self.scaleRange.lowerBound, scale * pinch)) }
  /// this song is the one open in the player
  private var isOpen: Bool { app.player.song?.id == song.id && app.player.phase == .ready }
  /// the key it is shown in: the player's while this song is open in it, so the two always agree
  private var shownKey: Int { app.player.song?.id == song.id ? app.player.key : key }

  /// The file the chart is drawn from: the analysis once it is marked ready, else the ChordPro chart, else whatever the
  /// analysis has (better than nothing).
  private var source: SheetSource? {
    if let analysis, analysis.chartReady { return .analysis(analysis) }
    if let chart { return .chart(chart) }
    if let analysis, analysis.hasLyrics || !analysis.chords.isEmpty { return .analysis(analysis) }
    return nil
  }

  /// the analysis as it reads now: moved to the key it is played in, as numbers when asked
  private var shownAnalysis: Analysis? {
    guard case .analysis(let a) = source else { return nil }
    let moved = a.transposed(by: shownKey)
    return numbers && Key(a.key) != nil ? moved.numbered() : moved
  }

  private var display: ChordDisplay { ChordDisplay(chartKey: chartKey, transpose: shownKey, numbers: numbers) }
  private var chartKey: String {
    if case .analysis(let a) = source { return a.key }
    return chart?.key.isEmpty == false ? chart!.key : (song.key ?? "")
  }

  private var blocks: [SheetBlock] {
    switch source {
    case .chart(let chart): SheetSource.blocks(chart)
    case .analysis: SheetSource.blocks(shownAnalysis?.rows(.simple) ?? [])
    case nil: []
    }
  }

  /// Words follow needs timed lyrics; otherwise a chart follows by section.
  private var canFollowWords: Bool {
    if case .analysis(let a) = source { return a.hasLyrics }
    return false
  }
  private var canFollow: Bool { blocks.contains { $0.t != nil } }
  private var mode: SongPrefs.Follow { follow == .words && !canFollowWords ? .sections : follow }

  var body: some View {
    Group {
      if source != nil {
        sheet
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
      if source != nil {
        if isOpen && canFollow {
          ToolbarItem(placement: .topBarTrailing) { followMenu }
        }
        ToolbarItem(placement: .topBarTrailing) { settings }
      }
    }
    .safeAreaInset(edge: .bottom) { bottomBar }
    .modifier(NoteOverlay(note: $note))
    .task(id: "\(song.id) \(app.chartRevision[song.id] ?? 0)") { await load() }
    .onAppear { key = savedKey }
  }

  // MARK: The sheet

  private var sheet: some View {
    let blocks = self.blocks
    return ZStack(alignment: .trailing) {
      Group {
        if pages { paged(blocks) } else { scrolling(blocks) }
      }
      .simultaneousGesture(
        MagnifyGesture()
          .updating($pinch) { value, state, _ in state = value.magnification }
          .onEnded { value in
            scale = min(Self.scaleRange.upperBound, max(Self.scaleRange.lowerBound, scale * value.magnification))
            SongPrefs.scale = scale
          }
      )
      SectionRail(blocks: blocks) { choose($0) }
        .padding(.trailing, 4)
        .padding(.vertical, 12)
    }
    .background(
      Tracker(active: isOpen, blocks: blocks, block: $nowBlock, line: $nowLine)
    )
    .onChange(of: nowBlock) { _, now in
      if mode == .sections, let now { go(block: now, in: blocks) }
    }
    .onChange(of: nowLine) { _, now in
      if mode == .words, let now { go(now, anchor: .center) }
    }
    .onChange(of: follow) { _, _ in catchUp(blocks) }
    .onAppear { catchUp(blocks) }
  }

  /// Following again (or back on the chart while the song plays): straight to where it is.
  private func catchUp(_ blocks: [SheetBlock]) {
    switch mode {
    case .sections: if let nowBlock { go(block: nowBlock, in: blocks) }
    case .words: if let nowLine { go(nowLine, anchor: .center) }
    case .off: break
    }
  }

  /// A section picked at the side: while the song plays along, the song goes there (and the chart with it); else the chart.
  private func choose(_ block: SheetBlock) {
    if isOpen, mode != .off, let t = block.t {
      app.player.seek(to: t)
    } else {
      go(block: block.id, in: blocks)
    }
  }

  private func go(block: Int, in blocks: [SheetBlock]) {
    if pages { go(UnitID(block: block, row: 0), anchor: .top) } else { scroll(to: block, anchor: .top) }
  }

  private func go(_ unit: UnitID, anchor: UnitPoint) {
    if pages {
      guard let p = unitPages[unit], p != page else { return }
      withAnimation { scroller.scrollTo(x: CGFloat(p) * pageWidth) }
    } else {
      scroll(to: unit, anchor: anchor)
    }
  }

  private func scroll(to id: AnyHashable, anchor: UnitPoint) {
    request = ScrollRequest(id: id, anchor: anchor, n: (request?.n ?? 0) + 1)
  }

  private var railRoom: CGFloat { blocks.filter { !$0.label.isEmpty }.count >= 2 ? 34 : 0 }

  private func scrolling(_ blocks: [SheetBlock]) -> some View {
    ScrollViewReader { proxy in
      ScrollView {
        // not lazy: a chart is short, and going to a section needs every section's real height
        VStack(alignment: .leading, spacing: 18 * shownScale) {
          ForEach(blocks) { block in
            VStack(alignment: .leading, spacing: 6 * shownScale) {
              heading(block)
              ForEach(Array(block.rows.enumerated()), id: \.offset) { r, item in
                row(item, unit: UnitID(block: block.id, row: r)).id(UnitID(block: block.id, row: r))
              }
            }
            .modifier(SectionMark(current: nowBlock == block.id && isOpen))
            .id(block.id)
          }
        }
        .padding()
        .padding(.trailing, railRoom)
        .frame(maxWidth: .infinity, alignment: .leading)
      }
      .onChange(of: request) { _, now in
        guard let now else { return }
        withAnimation { proxy.scrollTo(now.id, anchor: now.anchor) }
      }
    }
  }

  private func paged(_ blocks: [SheetBlock]) -> some View {
    GeometryReader { geo in
      ScrollView(.horizontal) {
        PagedColumns(pageWidth: geo.size.width, height: geo.size.height, perPage: geo.size.width > 900 ? 2 : 1, padding: 16, spacing: 0) {
          ForEach(blocks) { block in
            let count = max(1, block.rows.count)
            ForEach(0..<count, id: \.self) { r in
              let unit = UnitID(block: block.id, row: r)
              VStack(alignment: .leading, spacing: 6 * shownScale) {
                if r == 0 { heading(block) }
                if r < block.rows.count { row(block.rows[r], unit: unit) }
              }
              .padding(.top, r == 0 ? 12 * shownScale : 0)
              .padding(.bottom, 6 * shownScale)
              .padding(.trailing, railRoom)
              .modifier(SectionMark(current: nowBlock == block.id && isOpen))
              .onGeometryChange(for: Int.self) { proxy in
                Int((proxy.frame(in: .named("sheet")).minX / max(1, geo.size.width)).rounded(.down))
              } action: { p in
                unitPages[unit] = p
              }
            }
          }
        }
        .coordinateSpace(.named("sheet"))
      }
      .scrollTargetBehavior(.paging)
      .scrollIndicators(.hidden)
      .scrollPosition($scroller)
      .onScrollGeometryChange(for: Int.self) { g in
        Int((g.contentOffset.x / max(1, g.containerSize.width)).rounded())
      } action: { _, now in
        page = now
      }
      .onAppear { pageWidth = geo.size.width }
      .onChange(of: geo.size.width) { _, now in pageWidth = now }
    }
  }

  private var pageCount: Int { (unitPages.values.max() ?? 0) + 1 }

  @ViewBuilder private func heading(_ block: SheetBlock) -> some View {
    if !block.label.isEmpty {
      BlockHeading(label: block.label, scale: shownScale, current: nowBlock == block.id && isOpen, canPlay: isOpen && block.t != nil) {
        if let t = block.t { app.player.seek(to: t) }
      }
    }
  }

  @ViewBuilder private func row(_ item: SheetItem, unit: UnitID) -> some View {
    switch item {
    case .chartLine(let line):
      LineView(line: line, display: display, scale: shownScale)
    case .row(.chords(let t, let names, let starts)):
      ChordRowView(names: names, starts: starts, analysis: shownAnalysis ?? Analysis(), scale: shownScale)
        .contentShape(.rect)
        .onTapGesture { if isOpen { app.player.seek(to: t) } }
    case .row(.line(_, let t, _, let tokens)):
      SungLineView(tokens: tokens, analysis: shownAnalysis ?? Analysis(), scale: shownScale, current: isOpen && nowLine == unit)
        .contentShape(.rect)
        .onTapGesture { if isOpen { app.player.seek(to: t) } }
    case .row(.section):
      EmptyView()
    }
  }

  // MARK: Bars and menus

  @ViewBuilder private var bottomBar: some View {
    if source != nil && (pages || showsKeyBar) {
      HStack(spacing: 12) {
        if pages && pageCount > 1 { pageBar }
        if showsKeyBar { keyBar }
      }
      .padding(.bottom, 8)
    }
  }

  /// Page buttons: a swipe does the same.
  private var pageBar: some View {
    HStack(spacing: 0) {
      Button { turn(-1) } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
        .disabled(page <= 0)
        .accessibilityLabel("Previous page")
      Text("\(min(page, pageCount - 1) + 1) / \(pageCount)").font(.subheadline.monospacedDigit()).frame(minWidth: 44)
      Button { turn(1) } label: { Image(systemName: "chevron.right").frame(width: 44, height: 44) }
        .disabled(page >= pageCount - 1)
        .accessibilityLabel("Next page")
    }
    .buttonStyle(.plain)
    .padding(.horizontal, 4)
    .glassEffect(.regular, in: .capsule)
  }

  private func turn(_ by: Int) {
    let next = min(pageCount - 1, max(0, page + by))
    withAnimation { scroller.scrollTo(x: CGFloat(next) * pageWidth) }
  }

  private var followMenu: some View {
    Menu {
      Picker("Follow", selection: Binding(get: { mode }, set: { follow = $0; SongPrefs.follow = $0 })) {
        Label("Don't Follow", systemImage: "location.slash").tag(SongPrefs.Follow.off)
        Label("By Section", systemImage: "text.justify.leading").tag(SongPrefs.Follow.sections)
        if canFollowWords { Label("By Word", systemImage: "text.word.spacing").tag(SongPrefs.Follow.words) }
      }
    } label: {
      Label("Follow", systemImage: mode == .off ? "location.slash" : "location.fill")
    }
    .accessibilityValue(mode == .off ? "Off" : mode == .sections ? "By section" : "By word")
  }

  private var settings: some View {
    Menu {
      Picker("Chords", selection: Binding(get: { numbers }, set: { numbers = $0; SongPrefs.numbers = $0 })) {
        Text("Letters").tag(false)
        Text("Numbers").tag(true)
      }
      .disabled(!display.canNumber)
      Picker("Layout", selection: Binding(get: { pages }, set: { pages = $0; SongPrefs.pages = $0; page = 0 })) {
        Label("Scroll", systemImage: "arrow.up.and.down.text.horizontal").tag(false)
        Label("Pages", systemImage: "book.pages").tag(true)
      }
      Section("Text Size (or pinch the chart)") {
        Button("Larger", systemImage: "textformat.size.larger") { resize(1.2) }.disabled(scale >= Self.scaleRange.upperBound)
        Button("Smaller", systemImage: "textformat.size.smaller") { resize(1 / 1.2) }.disabled(scale <= Self.scaleRange.lowerBound)
        Button("Normal Size", systemImage: "textformat.size") { scale = 1; SongPrefs.scale = 1 }.disabled(scale == 1)
      }
      // in the player, its own menu has it
      if showsKeyBar { RefreshSongButton(song: song, note: $note) }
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
  }

  private var keyText: String {
    let name = display.sounding?.name ?? "Key"
    return shownKey == 0 ? name : "\(name) (\(shownKey > 0 ? "+" : "")\(shownKey))"
  }

  private func move(_ by: Int) {
    key = min(6, max(-6, shownKey + by))
    if app.player.song?.id == song.id { app.player.setKey(key) } else { SongPrefs.setKey(key, for: song.id) }
  }

  private var savedKey: Int {
    let saved = SongPrefs.key(song.id)
    return saved != 0 ? saved : (serviceShift ?? 0)
  }

  // MARK: Loading

  /// The saved copies at once, then the server's answers (nothing new: 304, nothing downloaded).
  private func load() async {
    problem = nil
    if let data = await app.saved.file(song.id, "analysis.json") { analysis = Analysis.parse(data) }
    if let data = await app.saved.file(song.id, "chart.pro") { chart = Self.parse(data) }
    loading = source == nil
    defer { loading = false }
    var failure: Error?
    do {
      analysis = try await app.saved.refreshFile(app.api, song.id, "analysis.json").flatMap(Analysis.parse)
    } catch {
      failure = error
    }
    do {
      chart = try await app.saved.refreshFile(app.api, song.id, "chart.pro").flatMap(Self.parse)
    } catch {
      failure = error
    }
    if let failure, !(failure.isOffline && source != nil) { problem = failure.message }
  }

  private static func parse(_ data: Data) -> Chart? {
    let text = String(decoding: data, as: UTF8.self)
    return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : Chart.parse(text)
  }
}

/// The section being played: a bar down its side.
private struct SectionMark: ViewModifier {
  let current: Bool

  func body(content: Content) -> some View {
    content
      .padding(.leading, 10)
      .overlay(alignment: .leading) {
        Rectangle().fill(current ? Color.accentColor : Color.secondary.opacity(0.25)).frame(width: current ? 3 : 1)
      }
  }
}

/// Watches the playhead (so the chart itself does not redraw ten times a second) and says which section and which sung
/// line are being played.
private struct Tracker: View {
  @Environment(AppModel.self) private var app
  let active: Bool
  let blocks: [SheetBlock]
  @Binding var block: Int?
  @Binding var line: UnitID?

  private struct Now: Equatable {
    var block: Int?
    var line: UnitID?
  }

  private func now(at t: Double) -> Now {
    var found = Now()
    for b in blocks {
      if let start = b.t, start <= t + 0.05 { found.block = b.id }
      for (r, item) in b.rows.enumerated() {
        if case .row(.line(_, let start, _, _)) = item, start <= t + 1e-3 { found.line = UnitID(block: b.id, row: r) }
      }
    }
    return found
  }

  var body: some View {
    let current = active ? now(at: app.player.position) : Now()
    Color.clear.onChange(of: current, initial: true) { _, now in
      block = now.block
      line = now.line
    }
  }
}
