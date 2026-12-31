import Foundation
import Testing
@testable import WorshipHubKit
/// The shared vectors in docs/native-apps.md ("Standalone rules both apps follow").
@Suite struct BeatsMath {
  @Test func gridVector() throws {
    let set = try #require(BeatGrid.make(bpm: 120, meter: 4, first: 1.5, duration: 4))
    #expect(set.beats == [1500, 2000, 2500, 3000, 3500])
    #expect(set.downbeats == [0, 4])
    #expect(set.clickBeats.map(\.time) == [1.5, 2, 2.5, 3, 3.5])
    #expect(set.clickBeats.map(\.downbeat) == [true, false, false, false, true])
  }
  @Test func gridBoundsAndCap() {
    #expect(BeatGrid.make(bpm: 29, meter: 4, first: 0, duration: 10) == nil)
    #expect(BeatGrid.make(bpm: 301, meter: 4, first: 0, duration: 10) == nil)
    #expect(BeatGrid.make(bpm: 120, meter: 1, first: 0, duration: 10) == nil)
    #expect(BeatGrid.make(bpm: 120, meter: 4, first: 10, duration: 10) == nil)
    #expect(BeatGrid.make(bpm: 300, meter: 4, first: 0, duration: 100_000)?.beats.count == 20_000)
  }
  @Test func meterLabels() {
    #expect([3, 4, 6, 12].map(Beats.meterLabel) == ["3/4", "4/4", "6/8", "12/8"])
    #expect(Beats.describe(bpm: 120, meter: 4) == "120 bpm · 4/4")
  }
  @Test func tapTempoVectors() {
    #expect(TapTempo([0, 0.5, 1.0, 1.5]).bpm == 120)
    // a gap over 2 s starts again
    let restarted = TapTempo([0, 0.5, 1.0, 3.5])
    #expect(restarted.taps == [3.5] && restarted.bpm == nil)
    // even number of gaps: mean of the two middle ones (0.5, 0.5, 0.6, 0.6 -> 0.55)
    let even = try! #require(TapTempo([0, 0.5, 1.0, 1.6, 2.2]).bpm)
    #expect(abs(even - 109.09) < 0.01)
    // one wrong tap does not move the median
    let odd = try! #require(TapTempo([0, 0.5, 1.0, 1.5, 2.2, 2.7, 3.2]).bpm)
    #expect(abs(odd - 120) < 0.01)
    #expect(TapTempo([0, 0.5]).bpm == nil)
    #expect(TapTempo([0, 0.1, 0.2, 0.3]).bpm == 300)
    #expect(TapTempo([0, 1.9, 3.8]).bpm == 60 / 1.9 || TapTempo([0, 1.9, 3.8]).bpm! >= 30)
  }
  @Test func tapAlong() throws {
    let taps = (0..<8).map { Double($0) * 0.5 }
    let set = try #require(TapAlong.beats(taps: taps, meter: 4, duration: 6))
    #expect(set.bpm == 120)
    #expect(set.beats.prefix(8).map { $0 } == taps.map { Int($0 * 1000) })
    // the grid goes on from the last tap at the median gap, up to the duration
    #expect(set.beats.suffix(3) == [4000, 4500, 5000] || set.beats.last! < 6000)
    #expect(set.beats.last == 5500)
    #expect(set.downbeats.prefix(3) == [0, 4, 8])
    #expect(TapAlong.beats(taps: Array(taps.prefix(7)), meter: 4, duration: 6) == nil)
    let shifted = TapAlong.shiftingDownbeat(set, by: 1)
    #expect(shifted.downbeats.first == 1 && shifted.beats == set.beats)
    #expect(TapAlong.shiftingDownbeat(set, by: -1).downbeats.first == 3)
  }
  @Test func heardPositionSubtractsLatency() {
    // reported 10.000 s at the tap's own time 5.0; now 5.05 (50 ms later); 20 ms output latency + 10 ms buffer
    let heard = Beats.heardPosition(position: 10, eventTimestamp: 5.0, now: 5.05, outputLatency: 0.02, ioBuffer: 0.01)
    #expect(abs(heard - 9.92) < 1e-9)
  }
  @Test func shiftingNeverGoesBeforeZero() throws {
    let set = try #require(BeatGrid.make(bpm: 120, meter: 4, first: 0.1, duration: 2))
    // beats 100, 600, 1100 ...: the first one would land before 0 and is dropped, the spacing stays
    let back = set.shifted(by: -500)
    #expect(back.beats.first == 100 && back.beats.count == set.beats.count - 1)
    #expect(zip(back.beats.dropFirst(), back.beats).allSatisfy { $0 - $1 == 500 })
    #expect(Set(back.beats).count == back.beats.count)
    #expect(set.shifted(by: 10).beats.first == 110)
  }
  @Test func aFastGridNudgedBackKeepsDistinctBeatsAndBarLines() throws {
    // 300 bpm: beats every 200 ms from 0; a -500 ms nudge must not stack beats on 0
    let set = try #require(BeatGrid.make(bpm: 300, meter: 4, first: 0, duration: 3))
    let back = set.shifted(by: -500)
    #expect(back.beats.first == 100 && Set(back.beats).count == back.beats.count)
    #expect(back.beats.allSatisfy { $0 >= 0 })
    // beats 0..2 dropped, so the old bar start at index 4 is index 1 now
    #expect(back.downbeats.first == 1 && back.downbeats.allSatisfy { back.beats.indices.contains($0) })
    // nothing would be left: unchanged
    #expect(set.shifted(by: -1_000_000) == set)
  }
}
