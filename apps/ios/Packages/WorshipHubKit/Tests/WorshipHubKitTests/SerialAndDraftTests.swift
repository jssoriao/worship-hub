import Testing
@testable import WorshipHubKit

@MainActor
final class Log { var events: [String] = [] }

@MainActor
final class Sim {
  let queue = ChoiceQueue()
  let log = Log()
  var token = LibraryToken()
  var screen = "start"
  func ask(_ name: String, delay: Int) async {
    token.advance()
    let captured = token
    await queue.run(captured: captured, current: { self.token }) {
      self.log.events.append("\(name) start")
      try? await Task.sleep(for: .milliseconds(delay))
      guard self.token.isCurrent(captured) else { return }
      self.screen = name
      self.log.events.append("\(name) wrote")
    }
  }
}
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

  @Test("church B, church C, then the device: only the device is shown and nothing of B or C is written")
  @MainActor
  func deviceAfterQueuedChurches() async {
    let sim = Sim()
    let b = Task { @MainActor in await sim.ask("B", delay: 80) }
    try? await Task.sleep(for: .milliseconds(10))
    let c = Task { @MainActor in await sim.ask("C", delay: 10) }
    try? await Task.sleep(for: .milliseconds(10))
    // "On This Device": advanced at once, applied at once
    sim.token.advance()
    sim.screen = "device"
    await b.value
    await c.value
    #expect(sim.screen == "device")
    #expect(!sim.log.events.contains("B wrote"))
    #expect(!sim.log.events.contains("C wrote"))
    // C never even started: it was overtaken while it waited behind B
    #expect(!sim.log.events.contains("C start"))
  }
  @Test("a newer church choice skips an older one that has not started")
  @MainActor
  func newestChurchWins() async {
    let sim = Sim()
    let b = Task { @MainActor in await sim.ask("B", delay: 60) }
    try? await Task.sleep(for: .milliseconds(10))
    let c = Task { @MainActor in await sim.ask("C", delay: 5) }
    await b.value
    await c.value
    #expect(sim.log.events == ["B start", "C start", "C wrote"])
    #expect(sim.screen == "C")
  }
  @Test("cancelling tap along stops only playback the sheet started")
  func sheetPlayback() {
    var already = SheetPlayback()
    already.begin(wasPlaying: true)
    let a = already.shouldStop(isPlaying: true)
    #expect(!a)
    var own = SheetPlayback()
    own.begin(wasPlaying: false)
    let first = own.shouldStop(isPlaying: true)
    let second = own.shouldStop(isPlaying: true)
    #expect(first && !second)
    // the song was started by the sheet's preview, then tap along restarts it: still the sheet's
    var preview = SheetPlayback()
    preview.begin(wasPlaying: false)
    preview.begin(wasPlaying: true)
    let p = preview.shouldStop(isPlaying: true)
    #expect(p)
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
