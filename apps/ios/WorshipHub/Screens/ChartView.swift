import SwiftUI
import WorshipHubKit
import WorshipHubMusic
import WorshipHubTheme

/// A song's chart, in the key the song is played in (shared with Practice), as letters or Nashville numbers. Drawn from the
/// song's analysis when an editor marked it ready for charts (the sung line and word light up), else from its ChordPro
/// chart. While the song plays it follows: each section to the top, the sung line when a section is taller than the screen.
/// One long scroll or pages to swipe; the sections down the side go straight to one.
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
  @State private var pagesPref = SongPrefs.pages
  @State private var columns = SongPrefs.columns
  /// columns on a page for this width: the person's choice, or two on a wide screen
  private func perPage(_ width: CGFloat) -> Int {
    let chosen = columns == 0 ? (width > 900 ? 2 : 1) : columns
    // a column never narrower than about a phone's half width, whatever was chosen
    return max(1, min(chosen, Int(width / 220)))
  }
  /// Play Set: the chart is one song of a set played live (always pages, the service's key, past either end is the next song)
  var playSet: PlaySetTurn? = nil
  /// only the chart: no page buttons and no section rail (Play Set's full screen)
  var bare = false
  /// told the page on screen and the number of pages (1-based), whenever either changes
  var onPage: ((Int, Int) -> Void)? = nil
  @Environment(\.horizontalSizeClass) private var sizeClass
  @Environment(ThemeSetting.self) private var theme
  private var pages: Bool { playSet != nil || pagesPref }
  /// how far a swipe pulled past the first or last page (negative: before the first), to turn to the next song when it ends
  @State private var overscroll: CGFloat = 0
  /// what is being played: the section, and the sung line (analysis sheets)
  @State private var nowBlock: Int?
  @State private var nowLine: UnitID?
  // pages
  @State private var scroller = ScrollPosition(edge: .leading)
  @State private var page = 0
  /// the page the scroll is on (it becomes `page` once the swipe ends)
  @State private var settled = 0
  @State private var pageWidth: CGFloat = 1
  @State private var unitPages: [UnitID: Int] = [:]
  // one long scroll
  @State private var request: ScrollRequest?
  /// where rows are and what the screen shows: read when the sung line changes, never drawn (no redraw while scrolling)
  @State private var sight = Sight()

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

  /// The sheet, built once and again only when what it is drawn from changes (the files, the key, letters or numbers):
  /// building it reads the whole analysis, too slow for every redraw.
  @State private var blocks: [SheetBlock] = []
  /// the analysis as the sheet shows it (moved to the key, numbers), kept with the sheet
  @State private var shown: Analysis?
  /// goes up when a file arrives
  @State private var version = 0
  private var sheetKey: String { "\(version) \(shownKey) \(numbers)" }

  private func buildBlocks() -> [SheetBlock] {
    switch source {
    case .chart(let chart): return SheetSource.blocks(chart)
    case .analysis: return SheetSource.blocks(shown?.rows(.simple) ?? [])
    case nil: return []
    }
  }

  private var canFollow: Bool { blocks.contains { $0.t != nil } }

  var body: some View {
    Group {
      if source != nil {
        // in pages the bar is a row of its own under the chart: a page ends above it (a scroll view reaches under an inset, and
        // the last lines of a page were hidden under the bar)
        if pages {
          VStack(spacing: 0) {
            sheet
            // the last line of a page never touches the screen's edge: the bar's row, or in full screen a margin of its own
            if bare { Color.clear.frame(height: 20) } else { bottomBar }
          }
        } else {
          sheet
        }
      } else if loading {
        ProgressView().tint(Theme.highlight)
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
    .safeAreaInset(edge: .bottom) { if !pages || source == nil { bottomBar } }
    .modifier(NoteOverlay(note: $note))
    .task(id: "\(song.id) \(app.chartRevision[song.id] ?? 0)") { await load() }
    .onChange(of: sheetKey, initial: true) { _, _ in
      shown = shownAnalysis
      blocks = buildBlocks()
    }
    .onAppear { key = savedKey }
    .onChange(of: "\(page) \(pageCount)", initial: true) { _, _ in onPage?(min(page, pageCount - 1) + 1, pageCount) }
  }

  // MARK: The sheet

  private var sheet: some View {
    ZStack(alignment: .trailing) {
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
      if !bare {
      SectionRail(blocks: blocks) { choose($0) }
        .padding(.trailing, 4)
        .padding(.vertical, 12)
      }
    }
    .background(
      Tracker(active: isOpen, blocks: blocks, block: $nowBlock, line: $nowLine)
    )
    .onChange(of: nowBlock) { _, now in
      if follow, let now { go(block: now, in: blocks) }
    }
    .onChange(of: nowLine) { _, now in
      if follow, let now { keepInSight(now) }
    }
    .onChange(of: follow) { _, _ in catchUp(blocks) }
    .onAppear { catchUp(blocks) }
  }

  /// Following again (or back on the chart while the song plays): straight to where it is.
  private func catchUp(_ blocks: [SheetBlock]) {
    guard follow, let nowBlock else { return }
    go(block: nowBlock, in: blocks)
    if let nowLine, nowLine.block == nowBlock { keepInSight(nowLine, sectionAtTop: true) }
  }

  /// The sung line stays in sight: a section goes to the top of the screen when it starts, and when it is taller than the
  /// screen the line it would hide comes up near the top. Pages turn when the line is on the next one.
  private func keepInSight(_ line: UnitID, sectionAtTop: Bool = false) {
    if pages {
      go(line, anchor: .top)
      return
    }
    guard let frame = sight.frames[line] else { return }
    let visible = sight.visible
    // when its section has just started (and gone to the top), judge from there: where the screen is now is still moving
    let top = sectionAtTop || line.block != sight.lastBlock ? (sight.frames[UnitID(block: line.block, row: -1)]?.minY ?? visible.minY) : visible.minY
    sight.lastBlock = line.block
    let bottom = top + visible.height - sight.bottomInset - 12
    if frame.maxY > bottom || frame.minY < top { scroll(to: line, anchor: UnitPoint(x: 0.5, y: 0.12)) }
  }

  /// A section picked at the side: while the song plays along, the song goes there (and the chart with it); else the chart.
  private func choose(_ block: SheetBlock) {
    if isOpen, follow, let t = block.t {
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
                let unit = UnitID(block: block.id, row: r)
                row(item, unit: unit).id(unit).modifier(Measured(unit: unit, sight: sight))
              }
            }
            .modifier(SectionMark(current: nowBlock == block.id && isOpen))
            .modifier(Measured(unit: UnitID(block: block.id, row: -1), sight: sight))
            .id(block.id)
          }
        }
        .padding()
        .padding(.trailing, railRoom)
        .frame(maxWidth: .infinity, alignment: .leading)
        .coordinateSpace(.named("scrollsheet"))
      }
      .onScrollGeometryChange(for: CGRect.self) { $0.visibleRect } action: { _, now in sight.visible = now }
      .onScrollGeometryChange(for: CGFloat.self) { $0.contentInsets.bottom } action: { _, now in sight.bottomInset = now }
      .onChange(of: request) { _, now in
        guard let now else { return }
        withAnimation { proxy.scrollTo(now.id, anchor: now.anchor) }
      }
    }
  }

  private func paged(_ blocks: [SheetBlock]) -> some View {
    GeometryReader { geo in
      ScrollView(.horizontal) {
        PagedColumns(pageWidth: geo.size.width, height: geo.size.height, perPage: perPage(geo.size.width), padding: 16, spacing: 0) {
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
                if unitPages[unit] != p { unitPages[unit] = p }
              }
            }
          }
        }
        .coordinateSpace(.named("sheet"))
        // the scroll view below ignores the safe area (a horizontal scroll view otherwise pushes its content down by the top bar's
        // height and cuts the bottom of every column off): the columns start where the safe area starts
        .padding(.top, geo.safeAreaInsets.top)
      }
      .scrollTargetBehavior(.paging)
      .ignoresSafeArea(.container, edges: .vertical)
      .scrollIndicators(.hidden)
      .scrollPosition($scroller)
      // the page is counted when a swipe ends: changing it mid-swipe would redraw the chart under the finger
      .onScrollGeometryChange(for: Int.self) { g in
        Int((g.contentOffset.x / max(1, g.containerSize.width)).rounded())
      } action: { _, now in
        settled = now
      }
      .onScrollGeometryChange(for: CGFloat.self) { g in
        let end = max(0, g.contentSize.width - g.containerSize.width)
        return g.contentOffset.x < 0 ? g.contentOffset.x : max(0, g.contentOffset.x - end)
      } action: { _, now in
        overscroll = now
      }
      .onScrollPhaseChange { old, phase in
        if phase == .idle, page != settled { page = settled }
        // Play Set: a swipe that pulled well past the last (or first) page turns to the next (or previous) song
        if old == .interacting, let playSet {
          if overscroll > 70 { playSet.turn(1) } else if overscroll < -70 { playSet.turn(-1) }
        }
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
      ChordRowView(names: names, starts: starts, analysis: shown ?? Analysis(), scale: shownScale)
        .contentShape(.rect)
        .onTapGesture { if isOpen { app.player.seek(to: t) } }
    case .row(.line(_, let t, _, let tokens)):
      SungLineView(tokens: tokens, analysis: shown ?? Analysis(), scale: shownScale, current: isOpen && nowLine == unit)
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
        if pages && (pageCount > 1 || playSet != nil) { pageBar }
        if showsKeyBar { keyBar }
      }
      .padding(.bottom, 8)
    }
  }

  /// Page buttons: a swipe does the same.
  private var pageBar: some View {
    HStack(spacing: 0) {
      Button { turn(-1) } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
        .disabled(page <= 0 && playSet == nil)
        .accessibilityLabel("Previous page")
      Text("\(min(page, pageCount - 1) + 1) / \(pageCount)").font(.subheadline.monospacedDigit()).frame(minWidth: 44)
      Button { turn(1) } label: { Image(systemName: "chevron.right").frame(width: 44, height: 44) }
        .disabled(page >= pageCount - 1 && playSet == nil)
        .accessibilityLabel("Next page")
    }
    .buttonStyle(.plain)
    .padding(.horizontal, 4)
    .glassEffect(.regular, in: .capsule)
  }

  private func turn(_ by: Int) {
    // Play Set: past the last page is the next song, before the first the previous one
    if let playSet, page + by > pageCount - 1 || page + by < 0 { playSet.turn(by); return }
    let next = min(pageCount - 1, max(0, page + by))
    withAnimation { scroller.scrollTo(x: CGFloat(next) * pageWidth) }
  }

  private var followMenu: some View {
    Button {
      follow.toggle()
      SongPrefs.follow = follow
    } label: {
      Label(follow ? "Following the Song" : "Not Following", systemImage: follow ? "location.fill" : "location.slash")
    }
    .accessibilityValue(follow ? "On" : "Off")
  }

  private var settings: some View {
    Menu {
      // the same Appearance as in Account, here too: on stage the light in the room changes while a chart is open
      Picker(selection: Binding(get: { theme.mode }, set: { theme.choose($0) })) {
        ForEach(ThemeMode.allCases) { Text($0.label).tag($0) }
      } label: {
        Label("Appearance", systemImage: "circle.lefthalf.filled")
      }
      .pickerStyle(.menu)
      Picker("Chords", selection: Binding(get: { numbers }, set: { numbers = $0; SongPrefs.numbers = $0 })) {
        Text("Letters").tag(false)
        Text("Numbers").tag(true)
      }
      .disabled(!display.canNumber)
      if playSet == nil {
      Picker("Layout", selection: Binding(get: { pagesPref }, set: { pagesPref = $0; SongPrefs.pages = $0; page = 0 })) {
        Label("Scroll", systemImage: "arrow.up.and.down.text.horizontal").tag(false)
        Label("Pages", systemImage: "book.pages").tag(true)
      }
      }
      // columns only mean something in pages, and only where there is room for more than one
      if pages && sizeClass == .regular {
        Picker("Columns", selection: Binding(get: { columns }, set: { columns = $0; SongPrefs.columns = $0; page = 0 })) {
          Text("Automatic").tag(0)
          ForEach(1...4, id: \.self) { Text("\($0) \($0 == 1 ? "Column" : "Columns")").tag($0) }
        }
        .pickerStyle(.menu)
      }
      Section("Text Size (or pinch the chart)") {
        Button("Larger", systemImage: "textformat.size.larger") { resize(1.2) }.disabled(scale >= Self.scaleRange.upperBound)
        Button("Smaller", systemImage: "textformat.size.smaller") { resize(1 / 1.2) }.disabled(scale <= Self.scaleRange.lowerBound)
        Button("Normal Size", systemImage: "textformat.size") { scale = 1; SongPrefs.scale = 1 }.disabled(scale == 1)
      }
      // in the player, its own menu has it
      if showsKeyBar && !song.isOnDevice { RefreshSongButton(song: song, note: $note) }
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
    // a set is played in the service's keys, whatever the person last chose for the song
    if playSet != nil { return serviceShift ?? 0 }
    let saved = SongPrefs.key(song.id)
    return saved != 0 ? saved : (serviceShift ?? 0)
  }

  // MARK: Loading

  /// The saved copies at once, then the server's answers (nothing new: 304, nothing downloaded).
  private func load() async {
    problem = nil
    if song.isOnDevice {
      // only on this device: its chart and chords (if it has them) are here, nothing to ask a server
      chart = await app.device.chart(song.id).flatMap { Self.parse(Data($0.utf8)) }
      // chords from a chords file, when the song has them (a chart of its own is drawn first, as for a church song)
      analysis = await app.deviceAnalysis(song)
      version += 1
      loading = false
      return
    }
    if let data = await app.saved.file(song.id, "analysis.json") { analysis = Analysis.parse(data) }
    if let data = await app.saved.file(song.id, "chart.pro") { chart = Self.parse(data) }
    version += 1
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
    version += 1
    if let failure, !(failure.isUnreachable && source != nil) { problem = failure.message }
  }

  private static func parse(_ data: Data) -> Chart? {
    let text = String(decoding: data, as: UTF8.self)
    return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : Chart.parse(text)
  }
}

/// Where the rows of a scrolling chart are, and what part of it is on screen. A plain object, so measuring and scrolling
/// change nothing that is drawn.
final class Sight {
  var frames: [UnitID: CGRect] = [:]
  var visible: CGRect = .zero
  var bottomInset: CGFloat = 0
  /// the section of the last line followed
  var lastBlock: Int?
}

/// Notes where a row (or a whole section, row -1) is in the chart.
private struct Measured: ViewModifier {
  let unit: UnitID
  let sight: Sight

  func body(content: Content) -> some View {
    content.onGeometryChange(for: CGRect.self) { $0.frame(in: .named("scrollsheet")) } action: { sight.frames[unit] = $0 }
  }
}

/// The section being played: a bar down its side.
private struct SectionMark: ViewModifier {
  let current: Bool

  func body(content: Content) -> some View {
    content
      .padding(.leading, 10)
      .overlay(alignment: .leading) {
        Rectangle().fill(current ? Theme.highlight : Theme.track).frame(width: current ? 3 : 1)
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

/// What a chart in a Play Set does at either end: goes to the next (+1) or previous (-1) song of the set.
struct PlaySetTurn {
  let turn: (Int) -> Void
}
