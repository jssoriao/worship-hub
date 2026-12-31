import Foundation

/// The beats being edited in the beat sheet: the saved set stays the draft while a tap along runs, until the taps are accepted.
public struct BeatDraft: Equatable, Sendable {
  /// the beats Save would keep (nil: the typed BPM and time signature decide)
  public private(set) var tapped: BeatSet?
  /// the taps of a tap along that is running (nil: none)
  public var along: [Double]?
  public var downbeatShift = 0
  private var baseline: BeatSet?
  public init(saved: BeatSet? = nil) { tapped = saved }
  /// A typed BPM, time signature or first beat replaces the draft.
  public mutating func clearTapped() { tapped = nil }
  /// A BPM from tap tempo replaces the draft.
  public mutating func replace(_ set: BeatSet?) { tapped = set }
  public mutating func startAlong() {
    baseline = tapped
    downbeatShift = 0
    along = []
  }
  /// Cancel: the draft from before the tap along comes back untouched.
  public mutating func cancelAlong() {
    tapped = baseline
    baseline = nil
    along = nil
    downbeatShift = 0
  }
  /// Done: the taps become the draft, with the chosen downbeat. False (nothing changes) with too few taps.
  @discardableResult
  public mutating func finishAlong(meter: Int, duration: Double) -> Bool {
    guard let taps = along, let set = TapAlong.beats(taps: taps, meter: meter, duration: duration) else { return false }
    tapped = TapAlong.shiftingDownbeat(set, by: downbeatShift)
    baseline = nil
    along = nil
    downbeatShift = 0
    return true
  }
}
