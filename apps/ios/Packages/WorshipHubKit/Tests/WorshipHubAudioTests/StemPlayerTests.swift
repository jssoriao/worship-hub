@preconcurrency import AVFoundation
import Foundation
import Testing
@testable import WorshipHubAudio

private let rate = 44_100.0
/// A mono file reaches the mono test output through the stereo mixers: about -3 dB on the way (equal-power panning).
private let pan = Float(0.5.squareRoot())

/// A WAV file of `seconds` of silence with a single sample of `height` at each of `clicks` (seconds).
private func stemFile(_ name: String, seconds: Double = 3, clicks: [Double], height: Float = 0.4) throws -> URL {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("stem-\(UUID().uuidString)-\(name).wav")
  let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1)!
  let file = try AVAudioFile(forWriting: url, settings: format.settings)
  let frames = AVAudioFrameCount(seconds * rate)
  let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
  buffer.frameLength = frames
  for t in clicks { buffer.floatChannelData![0][Int(t * rate)] = height }
  try file.write(from: buffer)
  return url
}

/// A WAV file of a steady tone.
private func toneFile(hertz: Double, seconds: Double = 2) throws -> URL {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("tone-\(UUID().uuidString).wav")
  let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1)!
  let file = try AVAudioFile(forWriting: url, settings: format.settings)
  let frames = AVAudioFrameCount(seconds * rate)
  let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
  buffer.frameLength = frames
  for n in 0..<Int(frames) { buffer.floatChannelData![0][n] = Float(sin(2 * .pi * hertz * Double(n) / rate) * 0.5) }
  try file.write(from: buffer)
  return url
}

/// How often the samples cross zero going up, per second: the pitch of a steady tone.
private func pitch(_ samples: ArraySlice<Float>) -> Double {
  var ups = 0
  for i in samples.indices.dropFirst() where samples[i - 1] < 0 && samples[i] >= 0 { ups += 1 }
  return Double(ups) / (Double(samples.count) / rate)
}

/// A player that renders offline, as fast as it can, so tests can look at every sample.
@MainActor private func offlinePlayer() throws -> StemPlayer {
  let engine = AVAudioEngine()
  let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1)!
  try engine.enableManualRenderingMode(.offline, format: format, maximumFrameCount: 4096)
  return StemPlayer(engine: engine)
}

/// The next `seconds` of output, as samples.
@MainActor private func render(_ player: StemPlayer, seconds: Double) throws -> [Float] {
  let engine = player.engine
  let buffer = AVAudioPCMBuffer(pcmFormat: engine.manualRenderingFormat, frameCapacity: engine.manualRenderingMaximumFrameCount)!
  var out: [Float] = []
  let total = Int(seconds * rate)
  while out.count < total {
    let ask = AVAudioFrameCount(min(Int(buffer.frameCapacity), total - out.count))
    #expect(try engine.renderOffline(ask, to: buffer) == .success)
    out.append(contentsOf: UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
  }
  return out
}

/// Where the output is loudest, in seconds, and how loud.
private func peak(_ samples: [Float]) -> (time: Double, height: Float) {
  let i = samples.indices.max { abs(samples[$0]) < abs(samples[$1]) } ?? 0
  return (Double(i) / rate, abs(samples[i]))
}

@MainActor @Suite(.serialized) struct StemPlayback {
  @Test func playsEveryStemOnTheSameSample() throws {
    let player = try offlinePlayer()
    // both at 1 s: in step, one peak of both heights; one sample apart and they would show as two
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: [1])), PlayerStem(name: "B", file: try stemFile("b", clicks: [1]))])
    #expect(abs(player.duration - 3) < 0.001)
    try player.play()
    let out = try render(player, seconds: 1.5)
    let p = peak(out)
    #expect(abs(p.time - 1) < 1 / rate)
    #expect(abs(p.height - 0.8 * pan) < 0.01)
  }

  @Test func muteAndSoloFollowTheRules() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: [0.5])), PlayerStem(name: "B", file: try stemFile("b", clicks: [0.5], height: 0.2))])
    player.setMix(MixState(muted: true), for: 0)
    #expect(player.gains == [0, 1])
    try player.play()
    #expect(abs(peak(try render(player, seconds: 1)).height - 0.2 * pan) < 0.01)
    player.stop()
    player.setMix(MixState(), for: 0)
    player.setMix(MixState(solo: true), for: 0)
    #expect(player.gains == [1, 0])
    try player.play()
    #expect(abs(peak(try render(player, seconds: 1)).height - 0.4 * pan) < 0.01)
  }

  @Test func seeksAndPausesWhereAsked() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: [1.5]))])
    player.seek(to: 1)
    try player.play()
    // the click at 1.5 s of the song is 0.5 s after the start
    #expect(abs(peak(try render(player, seconds: 1)).time - 0.5) < 1 / rate)
    player.pause()
    #expect(!player.isPlaying)
    #expect(player.position > 1.9 && player.position < 2.1)
  }

  @Test func aFasterTempoArrivesSoonerAndKeepsTheStemsTogether() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: [1])), PlayerStem(name: "B", file: try stemFile("b", clicks: [1]))])
    player.setTempo(1.25)
    #expect(player.tempo == 1.25)
    player.setTempo(9)
    #expect(player.tempo == StemPlayer.tempoRange.upperBound)
    player.setTempo(1.25)
    try player.play()
    let out = try render(player, seconds: 1.5)
    // 1 s of the song at 1.25 is 0.8 s; the time-pitch unit adds a little latency and spreads the click
    let p = peak(out)
    #expect(p.time > 0.78 && p.time < 0.95)
    #expect(p.height > 0.3)
  }

  @Test func aKeyChangeMovesThePitchAndStaysInRange() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try toneFile(hertz: 440))])
    player.setKey(-20)
    #expect(player.key == StemPlayer.keyRange.lowerBound)
    player.setKey(12 / 4)
    #expect(player.key == 3)
    try player.play()
    let out = try render(player, seconds: 1.5)
    // 3 semitones up from 440 Hz is about 523 Hz (measured after the unit has settled)
    let heard = pitch(out[Int(0.5 * rate)..<Int(1.4 * rate)])
    #expect(abs(heard - 523.3) < 8)
  }

  @Test func aSlowerTempoKeepsThePitch() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try toneFile(hertz: 440))])
    player.setTempo(0.8)
    try player.play()
    let out = try render(player, seconds: 1.5)
    #expect(abs(pitch(out[Int(0.5 * rate)..<Int(1.4 * rate)]) - 440) < 8)
  }

  @Test func theClickSoundsOnTheBeatsOnlyWhenOn() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: []))], beats: [ClickBeat(time: 0.5, downbeat: true), ClickBeat(time: 1, downbeat: false)])
    try player.play()
    #expect(peak(try render(player, seconds: 1.2)).height == 0)
    player.stop()
    player.setClick(on: true)
    try player.play()
    let out = try render(player, seconds: 1.2)
    let loud = { (from: Double, to: Double) in out[Int(from * rate)..<Int(to * rate)].map(abs).max() ?? 0 }
    #expect(loud(0.5, 0.53) > 0.2)
    #expect(loud(1, 1.03) > 0.2)
    #expect(loud(0.6, 0.95) == 0)
  }

  @Test func previewBeatsReplaceTheClickTrack() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: []))], beats: [ClickBeat(time: 0.5, downbeat: true)])
    player.setClick(on: true)
    // beats not saved yet (a preview): the click follows them, not the loaded ones
    player.setBeats([ClickBeat(time: 0.8, downbeat: true)])
    try player.play()
    let out = try render(player, seconds: 1.2)
    let loud = { (from: Double, to: Double) in out[Int(from * rate)..<Int(to * rate)].map(abs).max() ?? 0 }
    #expect(loud(0.5, 0.53) == 0)
    #expect(loud(0.8, 0.83) > 0.2)
  }
  @Test func aPartThatArrivesLateJoinsInStep() throws {
    for tempo in [1.0, 1.25] {
      let player = try offlinePlayer()
      // a combined drums stem and one part, the part not downloaded yet
      try player.load([
        PlayerStem(name: "Drums", group: "drums", mix: true, file: try stemFile("drums", clicks: [1.5], height: 0.3)),
        PlayerStem(name: "Kick", group: "drums", file: nil),
      ])
      player.setTempo(tempo)
      player.setMix(MixState(solo: true), for: 1)
      #expect(player.needed == [1])
      #expect(player.gains == [1, 0])
      try player.play()
      _ = try render(player, seconds: 0.5)
      try player.setFile(try stemFile("kick", clicks: [1.5], height: 0.5), for: 1)
      #expect(player.gains == [0, 1])
      // the kick joins on the players' timeline: its click at 1.5 s of the song lands where the song's 1.5 s is
      let heard = peak(try render(player, seconds: 1.5))
      let expected = (1.5 / tempo) - 0.5
      #expect(abs(heard.time - expected) < (tempo == 1 ? 2 / rate : 0.08), "tempo \(tempo): \(heard.time) vs \(expected)")
      if tempo == 1 { #expect(abs(heard.height - 0.5 * pan) < 0.01) }
    }
  }

  @Test func seekingWhilePlayingKeepsEveryStemTogether() throws {
    let player = try offlinePlayer()
    try player.load([PlayerStem(name: "A", file: try stemFile("a", clicks: [2])), PlayerStem(name: "B", file: try stemFile("b", clicks: [2]))])
    try player.play()
    // whole render slices: offline, the engine renders a full slice and hands out the rest on the next call
    _ = try render(player, seconds: 3 * 4096 / rate)
    player.seek(to: 1.5)
    let p = peak(try render(player, seconds: 1))
    // both stems on the same sample (one peak of both heights); offline, the output runs a slice ahead, so the time is near
    #expect(abs(p.height - 0.8 * pan) < 0.01)
    #expect(abs(p.time - 0.5) < 0.1)
  }

  @Test func theEndStopsAndGoesBackToTheStart() throws {
    let player = try offlinePlayer()
    // the first stem (the clock) is shorter than the song
    try player.load([PlayerStem(name: "A", file: try stemFile("end-a", seconds: 1, clicks: [0.2])), PlayerStem(name: "B", file: try stemFile("end-b", seconds: 1.5, clicks: [0.3]))])
    var ended = 0
    player.onEnd = { ended += 1 }
    try player.play()
    _ = try render(player, seconds: 1.2)
    player.checkEnd()
    // the shorter stem has played out, the song has not: still playing
    #expect(player.isPlaying && ended == 0)
    _ = try render(player, seconds: 0.5)
    player.checkEnd()
    #expect(!player.isPlaying && ended == 1)
    #expect(player.position == 0)
    try player.play()
    #expect(player.isPlaying && player.position < 0.1)
  }
}
