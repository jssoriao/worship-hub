@preconcurrency import AVFoundation
import Foundation
import Testing
@testable import WorshipHubAudio
private let rate = 44_100.0
/// A made-up track: silence with a 20 ms windowed 1 kHz burst at each of `at` (seconds). Written as WAV or AAC in M4A.
private func burstFile(_ ext: String, at: [Double], seconds: Double = 8) throws -> URL {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("burst-\(UUID().uuidString).\(ext)")
  let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1)!
  let settings: [String: Any] = ext == "m4a"
    ? [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: rate, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 128_000]
    : format.settings
  let file = try AVAudioFile(forWriting: url, settings: settings)
  let frames = AVAudioFrameCount(seconds * rate)
  let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
  buffer.frameLength = frames
  let length = Int(0.02 * rate)
  for t in at {
    let start = Int(t * rate)
    for n in 0..<length {
      let window = 0.5 - 0.5 * cos(2 * .pi * Double(n) / Double(length))
      buffer.floatChannelData![0][start + n] = Float(window * sin(2 * .pi * 1000 * Double(n) / rate) * 0.6)
    }
  }
  try file.write(from: buffer)
  return url
}
@MainActor private func offlinePlayer() throws -> StemPlayer {
  let engine = AVAudioEngine()
  try engine.enableManualRenderingMode(.offline, format: AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1)!, maximumFrameCount: 4096)
  return StemPlayer(engine: engine)
}
@MainActor private func render(_ player: StemPlayer, seconds: Double) throws -> [Float] {
  let engine = player.engine
  let buffer = AVAudioPCMBuffer(pcmFormat: engine.manualRenderingFormat, frameCapacity: engine.manualRenderingMaximumFrameCount)!
  var out: [Float] = []
  let total = Int(seconds * rate)
  while out.count < total {
    let ask = AVAudioFrameCount(min(Int(buffer.frameCapacity), total - out.count))
    guard try engine.renderOffline(ask, to: buffer) == .success else { break }
    out.append(contentsOf: UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
  }
  return out
}
/// How many samples `b` lags `a` (positive: later), by cross-correlation within +-300 samples.
private func lag(_ a: [Float], _ b: [Float]) -> Int {
  var best = (lag: 0, score: -Float.infinity)
  for shift in -300...300 {
    var score: Float = 0
    for i in 300..<(min(a.count, b.count) - 300) where a[i] != 0 { score += a[i] * b[i + shift] }
    if score > best.score { best = (shift, score) }
  }
  return best.lag
}
@MainActor @Suite(.serialized) struct M4AStems {
  /// M4A stems line up with the same track as WAV, from the start and after a seek (AAC priming must be trimmed).
  @Test func anM4AStemIsInStepWithTheWAV() throws {
    let wav = try burstFile("wav", at: [1, 6])
    let m4a = try burstFile("m4a", at: [1, 6])
    #expect(try AVAudioFile(forReading: m4a).length > 0)
    for (seek, seconds) in [(0.0, 2.0), (5.0, 2.0)] {
      let a = try offlinePlayer()
      try a.load([PlayerStem(name: "A", file: wav)])
      a.seek(to: seek)
      try a.play()
      let reference = try render(a, seconds: seconds)
      let b = try offlinePlayer()
      try b.load([PlayerStem(name: "A", file: m4a)])
      b.seek(to: seek)
      try b.play()
      let other = try render(b, seconds: seconds)
      #expect(abs(b.duration - a.duration) < 0.05)
      let shift = lag(reference, other)
      #expect(abs(shift) <= 2, "m4a lags the wav by \(shift) frames (seek \(seek))")
    }
  }
}
