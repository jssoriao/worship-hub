/// The mix rules, with no audio in them (the same rules as the web app's apps/web/src/web/lib/mix.ts). The player turns the
/// result into volumes, and the screen uses it to show what can be heard.
///
/// A folder can hold one combined stem (the "parent", drums.mp3 in drums/) next to the parts it was split into (kick, snare,
/// ...). The parent is the parts added together, so they never play at the same time:
/// - Parts untouched (none muted, changed in volume or soloed): the parent plays alone.
/// - Any part muted, changed or soloed: the parent goes silent and the parts that can be heard play.
/// - Parent muted: the whole group is silent. The parent's volume scales whichever plays.
///
/// Parts are not in the first download; if one is needed before it has arrived, the parent keeps playing until it does. Mute
/// always wins, and any solo silences everything that is not soloed.
public struct MixState: Sendable, Hashable {
  public var muted = false
  public var solo = false
  /// 0...1
  public var volume: Float = 1

  public init(muted: Bool = false, solo: Bool = false, volume: Float = 1) {
    self.muted = muted
    self.solo = solo
    self.volume = volume
  }
}

/// What the mix rules need to know of a stem.
public struct StemLayout: Sendable, Hashable {
  public var group: String
  /// the combined stem of its group
  public var mix: Bool

  public init(group: String, mix: Bool) {
    self.group = group
    self.mix = mix
  }
}

public struct Family: Sendable, Hashable {
  public let parent: Int
  public let children: [Int]
}

public enum Mix {
  /// Groups with a combined stem and at least one part. Anything else is single stems.
  public static func families(_ layout: [StemLayout]) -> [Family] {
    var parents: [(group: String, index: Int)] = []
    for (i, l) in layout.enumerated() where l.mix && !l.group.isEmpty && !parents.contains(where: { $0.group == l.group }) {
      parents.append((l.group, i))
    }
    return parents.compactMap { group, parent in
      let children = layout.indices.filter { layout[$0].group == group && $0 != parent }
      return children.isEmpty ? nil : Family(parent: parent, children: children)
    }
  }

  /// Parts are left out of the first download so the song opens fast; they follow right after.
  public static func lazyFlags(_ layout: [StemLayout]) -> [Bool] {
    var lazy = Array(repeating: false, count: layout.count)
    for family in families(layout) { for c in family.children { lazy[c] = true } }
    return lazy
  }

  /// The volume of every stem (0 = silent), the parts to download before the mix can sound as asked (`need`), and parts of
  /// groups being changed that are worth fetching once nothing waits (`warm`). `loaded[i]`: stem i can play.
  public static func compute(_ layout: [StemLayout], _ mix: [MixState], loaded: [Bool]) -> (gains: [Float], need: [Int], warm: [Int]) {
    var gains = Array(repeating: Float(0), count: layout.count)
    var need: [Int] = []
    var warm: [Int] = []
    let state = { (i: Int) -> MixState? in i < mix.count ? mix[i] : nil }
    let isLoaded = { (i: Int) -> Bool in i < loaded.count && loaded[i] }
    let anySolo = mix.contains(where: \.solo)
    let fams = families(layout)
    let grouped = Set(fams.flatMap { [$0.parent] + $0.children })
    for i in layout.indices where !grouped.contains(i) {
      if let m = state(i), !m.muted, !anySolo || m.solo { gains[i] = m.volume }
    }
    for family in fams {
      guard let parent = state(family.parent) else { continue }
      let soloed = family.children.filter { state($0)?.solo == true }
      let groupSolo = parent.solo || !soloed.isEmpty
      if parent.muted || (anySolo && !groupSolo) { continue }
      let untouched = soloed.isEmpty && family.children.allSatisfy { c in state(c).map { !$0.muted && $0.volume == 1 } ?? true }
      if untouched {
        gains[family.parent] = parent.volume
        continue
      }
      // only parts that can be heard are worth downloading
      let wanted = (soloed.isEmpty ? family.children : soloed).filter { c in state(c).map { !$0.muted && $0.volume > 0 } ?? false }
      let missing = wanted.filter { !isLoaded($0) }
      if !missing.isEmpty {
        need.append(contentsOf: missing.filter { !need.contains($0) })
        // the combined stem keeps going until the parts have arrived
        gains[family.parent] = parent.volume
        continue
      }
      for c in wanted { gains[c] = (state(c)?.volume ?? 0) * parent.volume }
      // the person is working in this group: its other parts are likely next
      for c in family.children where !isLoaded(c) && !wanted.contains(c) && !warm.contains(c) { warm.append(c) }
    }
    return (gains, need, warm)
  }
}
