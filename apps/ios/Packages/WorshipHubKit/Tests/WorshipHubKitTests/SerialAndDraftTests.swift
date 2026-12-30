import Testing
@testable import WorshipHubKit

@MainActor
final class Log { var events: [String] = [] }

@Suite("Serial runner and beat draft")
struct SerialAndDraftTests {
  @Test("overlapping switches run in order and the newest ends last")
  @MainActor
  func serial() async {
    let runner = SerialRunner()
    let log = Log()
    async let first: Void = runner.run {
      log.events.append("B start")
      try? await Task.sleep(for: .milliseconds(80))
      log.events.append("B end")
    }
    try? await Task.sleep(for: .milliseconds(10))
    async let second: Void = runner.run {
      log.events.append("C start")
      log.events.append("C end")
    }
    _ = await (first, second)
    #expect(log.events == ["B start", "B end", "C start", "C end"])
  }

  private func uneven() -> [Double] { [0.0, 0.5, 1.02, 1.5, 2.1, 2.5, 3.0, 3.55, 4.0, 4.5] }

  @Test("a zero downbeat shift keeps shifted bar lines")
  func zeroShift() {
    let base = TapAlong.beats(taps: uneven(), meter: 4, duration: 12)!
    let moved = TapAlong.shiftingDownbeat(base, by: 1)
    #expect(moved.downbeats.first == 1)
    #expect(TapAlong.shiftingDownbeat(moved, by: 0) == moved)
  }

  @Test("reopen then save with an offset keeps the downbeats")
  func reopen() {
    let base = TapAlong.beats(taps: uneven(), meter: 4, duration: 12)!
    let saved = TapAlong.shiftingDownbeat(base, by: 2)
    let draft = BeatDraft(saved: saved)
    #expect(draft.tapped == saved)
  }

  @Test("start then cancel tap along keeps the non-uniform draft")
  func cancel() {
    let saved = TapAlong.beats(taps: uneven(), meter: 4, duration: 12)!
    var draft = BeatDraft(saved: saved)
    draft.startAlong()
    #expect(draft.tapped == saved)
    draft.along = [0, 1]
    draft.cancelAlong()
    #expect(draft.tapped == saved)
    #expect(draft.along == nil)
  }

  @Test("finishing applies the shift once and too few taps change nothing")
  func finish() {
    var draft = BeatDraft()
    draft.startAlong()
    draft.along = [0, 0.5]
    let tooFew = draft.finishAlong(meter: 4, duration: 12)
    #expect(!tooFew)
    draft.along = uneven()
    draft.downbeatShift = 1
    let done = draft.finishAlong(meter: 4, duration: 12)
    #expect(done)
    #expect(draft.tapped?.downbeats.first == 1)
    #expect(draft.downbeatShift == 0)
  }
}
