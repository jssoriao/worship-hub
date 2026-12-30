import SwiftUI
import WorshipHubMusic

/// A line: chords over the words. It wraps like text: every word is a piece, and a chord rides on the word it starts on.
struct LineView: View {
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
                Text("Key \(tag)").font(.system(size: 11 * scale, weight: .semibold)).padding(.horizontal, 4).foregroundStyle(Theme.highlight).background(Theme.brand.opacity(0.15), in: .capsule)
              }
              Text(piece.chord.isEmpty ? " " : piece.chord + (kind == .chords ? "  " : " "))
                .font(.system(size: 15 * scale, weight: .bold))
                .foregroundStyle(Theme.highlight)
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
    let width = proposal.width ?? .infinity
    let rows = arrange(subviews, width: width)
    let widest = rows.map(\.width).max() ?? 0
    // the width offered (when there is one), not the widest row: placed in a frame a hair narrower than a row (sizes are
    // rounded to pixels, often after a pinch), that row's last word would wrap onto a row no height was kept for
    return CGSize(width: width.isFinite ? max(widest, width) : widest, height: rows.reduce(0) { $0 + $1.height } + lineSpacing * CGFloat(max(0, rows.count - 1)))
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
      // half a point of slack: the same pieces must wrap the same way when measured and when placed
    if !rows[rows.count - 1].items.isEmpty && rows[rows.count - 1].width + spacing + size.width > width + 0.5 { rows.append(Row()) }
      var row = rows[rows.count - 1]
      row.width += (row.items.isEmpty ? 0 : spacing) + size.width
      row.height = max(row.height, size.height)
      row.items.append(i)
      rows[rows.count - 1] = row
    }
    return rows
  }
}
