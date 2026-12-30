import Foundation

/// One step of a path, in the path's own units.
public enum PathCommand: Equatable, Sendable {
  case move(x: Double, y: Double)
  case line(x: Double, y: Double)
  case cubic(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double)
  case quad(x1: Double, y1: Double, x: Double, y: Double)
  case close
}

/// A small reader for SVG path data with absolute `M L C Q Z` only (all the logo mark uses).
public enum SVGPathData {
  public static func parse(_ d: String) -> [PathCommand] {
    var tokens: [String] = []
    var number = ""
    func flush() {
      if !number.isEmpty { tokens.append(number); number = "" }
    }
    for ch in d {
      if ch.isLetter {
        flush()
        tokens.append(String(ch))
      } else if ch == "," || ch == " " || ch == "\n" || ch == "\t" {
        flush()
      } else if ch == "-" {
        flush()
        number.append(ch)
      } else {
        number.append(ch)
      }
    }
    flush()

    var out: [PathCommand] = []
    var i = 0
    var command = "M"
    func numbers(_ n: Int) -> [Double]? {
      guard i + n <= tokens.count else { return nil }
      var values: [Double] = []
      for k in 0..<n {
        guard let v = Double(tokens[i + k]) else { return nil }
        values.append(v)
      }
      i += n
      return values
    }
    while i < tokens.count {
      if let first = tokens[i].first, first.isLetter {
        command = tokens[i]
        i += 1
        if command == "Z" { out.append(.close); continue }
      }
      switch command {
      case "M":
        guard let v = numbers(2) else { return out }
        out.append(.move(x: v[0], y: v[1]))
        command = "L"  // extra pairs after M are lines
      case "L":
        guard let v = numbers(2) else { return out }
        out.append(.line(x: v[0], y: v[1]))
      case "C":
        guard let v = numbers(6) else { return out }
        out.append(.cubic(x1: v[0], y1: v[1], x2: v[2], y2: v[3], x: v[4], y: v[5]))
      case "Q":
        guard let v = numbers(4) else { return out }
        out.append(.quad(x1: v[0], y1: v[1], x: v[2], y: v[3]))
      default:
        return out
      }
    }
    return out
  }

  /// The box around every point of the path (control points included), as (minX, minY, maxX, maxY).
  public static func pointBounds(_ commands: [PathCommand]) -> (Double, Double, Double, Double) {
    var xs: [Double] = []
    var ys: [Double] = []
    for c in commands {
      switch c {
      case .move(let x, let y), .line(let x, let y): xs.append(x); ys.append(y)
      case .cubic(let x1, let y1, let x2, let y2, let x, let y): xs += [x1, x2, x]; ys += [y1, y2, y]
      case .quad(let x1, let y1, let x, let y): xs += [x1, x]; ys += [y1, y]
      case .close: break
      }
    }
    return (xs.min() ?? 0, ys.min() ?? 0, xs.max() ?? 0, ys.max() ?? 0)
  }
}
