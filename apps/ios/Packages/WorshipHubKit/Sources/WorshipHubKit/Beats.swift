import Foundation
/// A song's beats as kept on the device: whole milliseconds (one place converts to the seconds the player uses).
public struct BeatSet: Sendable, Equatable, Codable {
  public var bpm: Double
  public var meter: Int
  /// start of every beat, in milliseconds
  public var beats: [Int]
  /// indices into `beats` of the beats that start a bar
  public var downbeats: [Int]
  public init(bpm: Double, meter: Int, beats: [Int], downbeats: [Int]) {
    self.bpm = bpm
    self.meter = meter
    self.beats = beats
    self.downbeats = downbeats
  }
  /// What the player's click reads: seconds, and whether the beat starts a bar.
  public var clickBeats: [(time: Double, downbeat: Bool)] {
    let bars = Set(downbeats)
    return beats.enumerated().map { (Double($0.element) / 1000, bars.contains($0.offset)) }
  }
  /// The whole grid moved by `milliseconds`. Beats that would land before 0 are dropped (the spacing of the rest and the bar
  /// lines stay as they were); beats are never squeezed onto 0. Returns the grid unchanged if nothing would be left.
  public func shifted(by milliseconds: Int) -> BeatSet {
    var moved = self
    let all = beats.map { $0 + milliseconds }
    let dropped = all.prefix { $0 < 0 }.count
    guard dropped < all.count else { return self }
    moved.beats = Array(all.dropFirst(dropped))
    moved.downbeats = downbeats.filter { $0 >= dropped }.map { $0 - dropped }
    return moved
  }
}
public enum Beats {
  public static let bpmRange = 30.0...300.0
  public static let maxBeats = 20_000
  /// the time signatures the picker offers (beats per bar)
  public static let meters = [2, 3, 4, 5, 6, 7, 9, 12]
  /// "4/4"; a bar of 6 or 12 beats is counted in eighths, as on the web.
  public static func meterLabel(_ n: Int) -> String { n == 6 || n == 12 ? "\(n)/8" : "\(n)/4" }
  /// "120 bpm · 4/4"
  public static func describe(bpm: Double, meter: Int) -> String {
    "\(bpm.formatted(.number.precision(.fractionLength(0...1)))) bpm · \(meterLabel(meter))"
  }
  /// Where the song is heard now: the position the player reported at `eventTimestamp`, moved on to `now`, minus what the
  /// output takes to reach the ear (output latency and one IO buffer). All times in seconds.
  public static func heardPosition(position: Double, eventTimestamp: Double, now: Double, outputLatency: Double, ioBuffer: Double) -> Double {
    position - (now - eventTimestamp) - (outputLatency + ioBuffer)
  }
  static func milliseconds(_ seconds: Double) -> Int { Int((seconds * 1000).rounded()) }
}
public enum BeatGrid {
  /// Beats at `bpm` from `first` seconds until `duration` seconds, bars of `meter` beats. nil when the numbers are out of range.
  public static func make(bpm: Double, meter: Int, first: Double, duration: Double) -> BeatSet? {
    guard Beats.bpmRange.contains(bpm), (2...16).contains(meter), first >= 0, duration > 0, first < duration else { return nil }
    let step = 60 / bpm
    var beats: [Int] = []
    var downbeats: [Int] = []
    var i = 0
    while beats.count < Beats.maxBeats {
      let t = first + Double(i) * step
      if t >= duration { break }
      if i % meter == 0 { downbeats.append(i) }
      beats.append(Beats.milliseconds(t))
      i += 1
    }
    return beats.isEmpty ? nil : BeatSet(bpm: bpm, meter: meter, beats: beats, downbeats: downbeats)
  }
}
/// Tap tempo: the person taps the beat; the tempo is 60 over the median gap of the last 8 taps.
public struct TapTempo: Sendable, Equatable {
  public private(set) var taps: [Double] = []
  public init() {}
  /// A tap at `time` seconds. A gap over 2 s starts again.
  public mutating func tap(at time: Double) {
    if let last = taps.last, time - last > 2 || time <= last { taps = [] }
    taps.append(time)
  }
  public mutating func reset() { taps = [] }
  /// The tempo, once there are 3 taps; clamped to 30...300.
  public var bpm: Double? {
    guard taps.count >= 3 else { return nil }
    return Self.bpm(fromTaps: taps)
  }
  static func medianGap(_ taps: [Double]) -> Double? {
    let recent = Array(taps.suffix(9))
    guard recent.count >= 2 else { return nil }
    let gaps = zip(recent.dropFirst(), recent).map { $0 - $1 }.sorted()
    let middle = gaps.count / 2
    return gaps.count % 2 == 1 ? gaps[middle] : (gaps[middle - 1] + gaps[middle]) / 2
  }
  public static func bpm(fromTaps taps: [Double]) -> Double? {
    guard let gap = medianGap(taps), gap > 0 else { return nil }
    return min(max(60 / gap, Beats.bpmRange.lowerBound), Beats.bpmRange.upperBound)
  }
  /// Convenience for a list of timestamps (restarts on a gap over 2 s).
  public init(_ times: [Double]) {
    for time in times { tap(at: time) }
  }
}
/// Tap along: the person taps every beat through the song; the taps are the beats, and the grid goes on from the last one.
public enum TapAlong {
  public static let minTaps = 8
  /// `taps` are heard positions in seconds, `meter` beats per bar, `duration` the song's length. Taps are kept as they are
  /// (outliers too); a bar starts every `meter` taps from the first. nil with fewer than 8 taps.
  public static func beats(taps: [Double], meter: Int, duration: Double) -> BeatSet? {
    guard taps.count >= minTaps, meter >= 2, duration > 0, let gap = TapTempo.medianGap(taps), gap > 0 else { return nil }
    let sorted = taps.sorted().filter { $0 >= 0 }
    guard sorted.count >= minTaps else { return nil }
    var beats = sorted.map(Beats.milliseconds)
    var t = sorted.last! + gap
    while t < duration && beats.count < Beats.maxBeats {
      beats.append(Beats.milliseconds(t))
      t += gap
    }
    beats = Array(beats.prefix(Beats.maxBeats))
    let downbeats = Array(stride(from: 0, to: beats.count, by: meter))
    let bpm = min(max(60 / gap, Beats.bpmRange.lowerBound), Beats.bpmRange.upperBound)
    return BeatSet(bpm: bpm, meter: meter, beats: beats, downbeats: downbeats)
  }
  /// The same taps with the first bar starting `by` beats later (or earlier): the bar lines move, the beats do not.
  public static func shiftingDownbeat(_ set: BeatSet, by beats: Int) -> BeatSet {
    guard set.meter >= 2, !set.beats.isEmpty, beats != 0 else { return set }
    let offset = ((beats % set.meter) + set.meter) % set.meter
    var moved = set
    moved.downbeats = Array(stride(from: offset, to: set.beats.count, by: set.meter))
    return moved
  }
}
