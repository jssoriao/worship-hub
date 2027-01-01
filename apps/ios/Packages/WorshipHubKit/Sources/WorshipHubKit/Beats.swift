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
}
public enum Beats {
  public static let bpmRange = 30.0...300.0
  /// most beats a song keeps (a beat file with more rows is refused)
  public static let maxBeats = 20_000
  public static let meterRange = 1...16
  /// "4/4"; a bar of 6 or 12 beats is counted in eighths, as on the web.
  public static func meterLabel(_ n: Int) -> String { n == 6 || n == 12 ? "\(n)/8" : "\(n)/4" }
  /// "120 bpm · 4/4"
  public static func describe(bpm: Double, meter: Int) -> String {
    "\(bpm.formatted(.number.precision(.fractionLength(0...1)))) bpm · \(meterLabel(meter))"
  }
  static func milliseconds(_ seconds: Double) -> Int { Int((seconds * 1000).rounded()) }
}
