import SwiftUI
import WorshipHubKit
import WorshipHubMusic

/// What a chart screen draws, whichever file it comes from: sections ("blocks"), each with its rows. A song whose analysis is
/// marked ready for charts is drawn from `analysis.json` (followed by section or by word); else from `chart.pro` (by section,
/// from its cues).
struct SheetBlock: Identifiable {
  let id: Int
  let label: String
  /// where the section starts in the song (nil: not known, a chart section with no cue)
  let t: Double?
  /// its first words, to tell repeated sections apart
  let preview: String
  let rows: [SheetItem]
}

enum SheetItem: Hashable {
  case chartLine(ChartLine)
  /// a row of chords or a sung line of the analysis
  case row(SheetRow)
}

/// One row of one block: what pages are made of (a heading travels with its block's first row).
struct UnitID: Hashable {
  let block: Int
  let row: Int
}

enum SheetSource {
  case chart(Chart)
  case analysis(Analysis)

  /// The blocks of a `chart.pro` chart.
  static func blocks(_ chart: Chart) -> [SheetBlock] {
    chart.sections.enumerated().map { i, s in
      let words = s.lines.lazy.map { $0.map(\.text).joined() }.first { !$0.trimmingCharacters(in: .whitespaces).isEmpty } ?? ""
      return SheetBlock(id: i, label: s.label, t: s.t, preview: words.trimmingCharacters(in: .whitespaces), rows: s.lines.map(SheetItem.chartLine))
    }
  }

  /// The blocks of an analysis sheet: each heading opens one; rows before the first heading make a block with no name.
  static func blocks(_ rows: [SheetRow]) -> [SheetBlock] {
    var out: [SheetBlock] = []
    var label = ""
    var t: Double?
    var items: [SheetItem] = []
    var started = false
    func close() {
      guard started || !items.isEmpty else { return }
      let preview = items.lazy.compactMap { item -> String? in
        if case .row(.line(_, _, _, let tokens)) = item { return tokens.map(\.w).joined(separator: " ") }
        return nil
      }.first ?? ""
      out.append(SheetBlock(id: out.count, label: label, t: t, preview: preview, rows: items))
    }
    for row in rows {
      if case .section(let name, let at, let section) = row {
        close()
        label = name
        t = section ?? at
        items = []
        started = true
      } else {
        items.append(.row(row))
      }
    }
    close()
    return out
  }
}

// MARK: Rows

/// A row of chords with no words: tap to play from there (while the song is open).
struct ChordRowView: View {
  let names: [String]
  let starts: [Double]
  let analysis: Analysis
  let scale: Double

  var body: some View {
    FlowLayout(spacing: 14 * scale, lineSpacing: 4 * scale) {
      ForEach(Array(names.enumerated()), id: \.offset) { k, name in
        HStack(spacing: 4) {
          if let marker = analysis.keyMarker(at: starts[k]) { KeyTagView(key: marker.key, scale: scale) }
          Text(name).font(.system(size: 15 * scale, weight: .bold)).foregroundStyle(Theme.highlight)
        }
      }
    }
  }
}

/// A sung line: chords over the letters they sit on. The line being sung is marked, and its words light up as they are
/// sung (this view alone follows the playhead, so the rest of the chart does not redraw).
struct SungLineView: View {
  @Environment(AppModel.self) private var app
  @Environment(\.colorScheme) private var scheme
  let tokens: [Token]
  let analysis: Analysis
  let scale: Double
  /// it is the line being sung (Words follow): its words light up
  let current: Bool

  var body: some View {
    let position = current ? app.player.position : -1
    FlowLayout(spacing: 6 * scale, lineSpacing: 4 * scale) {
      ForEach(Array(tokens.enumerated()), id: \.offset) { _, token in
        let sung = current && position >= token.t
        HStack(alignment: .bottom, spacing: 0) {
          ForEach(token.segments, id: \.from) { segment in
            VStack(alignment: .leading, spacing: 0) {
              HStack(spacing: 3) {
                ForEach(segment.chords, id: \.t) { chord in
                  if let marker = analysis.keyMarker(at: chord.t) { KeyTagView(key: marker.key, scale: scale) }
                  Text(chord.name).font(.system(size: 15 * scale, weight: .bold)).foregroundStyle(Theme.highlight)
                }
                Text(" ").font(.system(size: 15 * scale, weight: .bold))
              }
              Text(segment.text.isEmpty ? " " : segment.text)
                .font(.system(size: 17 * scale))
                .foregroundStyle(sung ? Theme.highlight : Theme.foreground)
            }
          }
        }
      }
    }
    .padding(.vertical, 2)
    .padding(.horizontal, 6)
    .background(current ? Theme.brand.opacity(scheme == .light ? 0.12 : 0.16) : .clear, in: .rect(cornerRadius: 8))
    .padding(.horizontal, -6)
  }
}

/// "Key A" in front of the chord a new key starts at.
struct KeyTagView: View {
  let key: String
  let scale: Double

  var body: some View {
    Text("Key \(key)").font(.system(size: 11 * scale, weight: .semibold)).padding(.horizontal, 4).foregroundStyle(Theme.highlight).background(Theme.brand.opacity(0.15), in: .capsule)
  }
}

/// A block's name: a button that plays from there while the song is open.
struct BlockHeading: View {
  let label: String
  let scale: Double
  let current: Bool
  let canPlay: Bool
  let play: () -> Void

  var body: some View {
    Button(action: play) {
      Text(label)
        .font(.system(size: 13 * scale, weight: .semibold))
        .textCase(.uppercase)
        .foregroundStyle(current ? Theme.highlight : Theme.mutedForeground)
        .frame(minHeight: 28, alignment: .leading)
    }
    .buttonStyle(.plain)
    .disabled(!canPlay)
    .accessibilityHint(canPlay ? "Plays from here" : "")
  }
}

// MARK: Pages

/// Lays rows out top to bottom in columns as tall as the screen, `perPage` columns to a page, pages side by side: a
/// horizontal scroll that pages through them shows one page at a time.
struct PagedColumns: Layout {
  var pageWidth: CGFloat
  var height: CGFloat
  var perPage: Int
  var padding: CGFloat = 16
  var gap: CGFloat = 28
  var spacing: CGFloat = 6

  var columnWidth: CGFloat { max(80, (pageWidth - 2 * padding - gap * CGFloat(perPage - 1)) / CGFloat(perPage)) }

  private func arrange(_ subviews: Subviews) -> (points: [CGPoint], pages: Int) {
    var points: [CGPoint] = []
    var column = 0
    var y = padding
    var inColumn = 0
    let bottom = height - padding
    for view in subviews {
      let h = view.sizeThatFits(ProposedViewSize(width: columnWidth, height: nil)).height
      if inColumn > 0, y + h > bottom {
        column += 1
        y = padding
        inColumn = 0
      }
      let page = column / perPage
      let x = CGFloat(page) * pageWidth + padding + CGFloat(column % perPage) * (columnWidth + gap)
      points.append(CGPoint(x: x, y: y))
      y += h + spacing
      inColumn += 1
    }
    return (points, column / perPage + 1)
  }

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    CGSize(width: CGFloat(arrange(subviews).pages) * pageWidth, height: height)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let (points, _) = arrange(subviews)
    for (view, point) in zip(subviews, points) {
      view.place(at: CGPoint(x: bounds.minX + point.x, y: bounds.minY + point.y), proposal: ProposedViewSize(width: columnWidth, height: nil))
    }
  }
}

// MARK: Sections at the side

/// The song's sections down the side of the chart, short ("V1", "C"): a touch opens the full list (with each one's first
/// words, as a song has several of the same name), and a drag along them goes straight there. The strip and the list are
/// one glass panel that grows into the list and shrinks back (a plain fade with Reduce Motion); the list closes with its
/// button, a touch anywhere outside it, or the accessibility escape gesture.
struct SectionRail: View {
  let blocks: [SheetBlock]
  let go: (SheetBlock) -> Void
  @State private var open = false
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  private var named: [SheetBlock] { blocks.filter { !$0.label.isEmpty } }

  private static let railWidth: CGFloat = 34
  private static let listWidth: CGFloat = 240

  var body: some View {
    if named.count >= 2 {
      GeometryReader { geo in
        let step = min(24, max(12, (geo.size.height - 12) / CGFloat(named.count)))
        let railHeight = CGFloat(named.count) * step + 12
        let listHeight = min(420, geo.size.height)
        ZStack(alignment: .trailing) {
          if open {
            // a touch anywhere outside the list closes it (and does nothing else)
            Color.clear
              .contentShape(.rect)
              .onTapGesture { set(open: false) }
              .accessibilityHidden(true)
          }
          ZStack(alignment: .trailing) {
            rail(step: step, height: railHeight)
              .opacity(open ? 0 : 1)
              .allowsHitTesting(!open)
              .accessibilityHidden(open)
            list(height: listHeight)
              .opacity(open ? 1 : 0)
              .allowsHitTesting(open)
              .accessibilityHidden(!open)
          }
          // one panel: its size and corners move between the strip and the list
          .frame(width: open ? Self.listWidth : Self.railWidth, height: open ? listHeight : railHeight, alignment: .trailing)
          .clipShape(.rect(cornerRadius: open ? 22 : Self.railWidth / 2))
          .glassEffect(.regular, in: .rect(cornerRadius: open ? 22 : Self.railWidth / 2))
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .trailing)
        }
      }
    }
  }

  /// Opens or closes the list.
  private func set(open now: Bool) {
    withAnimation(reduceMotion ? .easeInOut(duration: 0.2) : .spring(duration: 0.4, bounce: 0.12)) { open = now }
  }

  private func rail(step: CGFloat, height: CGFloat) -> some View {
    VStack(spacing: 0) {
      ForEach(named) { block in
        Text(Self.short(block.label))
          .font(.system(size: 11, weight: .semibold))
          .foregroundStyle(Theme.mutedForeground)
          .lineLimit(1)
          .minimumScaleFactor(0.7)
          .frame(maxWidth: .infinity, minHeight: step, maxHeight: step)
      }
    }
    .padding(.vertical, 6)
    .frame(width: Self.railWidth, height: height)
    .contentShape(.rect)
    .gesture(
      DragGesture(minimumDistance: 0)
        .onChanged { value in
          // a drag scrubs through the sections; a touch that does not move opens the list
          guard abs(value.translation.height) > 8 else { return }
          let i = Int(((value.location.y - 6) / step).rounded(.down))
          if named.indices.contains(i) { go(named[i]) }
        }
        .onEnded { value in
          if abs(value.translation.height) <= 8 { set(open: true) }
        }
    )
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("Sections")
    .accessibilityAddTraits(.isButton)
    .accessibilityAction { set(open: true) }
  }

  private func list(height: CGFloat) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack {
        Text("Sections").font(.headline)
        Spacer()
        Button { set(open: false) } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
          .accessibilityLabel("Close")
      }
      .padding(.leading, 14)
      ScrollView {
        VStack(alignment: .leading, spacing: 0) {
          ForEach(named) { block in
            Button {
              go(block)
              set(open: false)
            } label: {
              VStack(alignment: .leading, spacing: 1) {
                Text(block.label).font(.subheadline.weight(.semibold))
                if !block.preview.isEmpty { Text(block.preview).font(.caption).foregroundStyle(Theme.mutedForeground).lineLimit(1) }
              }
              .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
              .padding(.horizontal, 14)
              .contentShape(.rect)
            }
            .buttonStyle(.plain)
          }
        }
      }
      .scrollBounceBehavior(.basedOnSize)
    }
    // its own size while the panel grows around it, so the words never reflow mid-way
    .frame(width: Self.listWidth, height: height, alignment: .top)
    .accessibilityAction(.escape) { set(open: false) }
  }

  /// "Verse 1" -> "V1", "Pre-Chorus" -> "PC", "Chorus" -> "C", "Bridge 2" -> "B2"; what is in brackets ("Bridge (2x)") and
  /// marks are left out
  static func short(_ label: String) -> String {
    let plain = label.replacingOccurrences(of: #"\([^)]*\)?|\[[^\]]*\]?"#, with: " ", options: .regularExpression)
    let parts = plain.split(whereSeparator: { !$0.isLetter && !$0.isNumber })
    let text = parts.map { part in part.allSatisfy(\.isNumber) ? String(part) : String(part.prefix(1)).uppercased() }.joined()
    return text.isEmpty ? String(label.prefix(1)) : String(text.prefix(3))
  }
}
