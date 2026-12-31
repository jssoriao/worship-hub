@preconcurrency import AVFoundation
import Foundation
import Testing
@testable import WorshipHubKit
@Suite struct DeviceImportAudio {
  /// The system decoder is the readability check: a real AAC file in M4A is accepted, made-up bytes are not.
  @Test func realM4AAndWAVAreAcceptedAndJunkIsNot() async throws {
    let source = tempDir()
    try FileManager.default.createDirectory(at: source, withIntermediateDirectories: true)
    let m4a = source.appendingPathComponent("keys.m4a")
    let format = AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1)!
    do {
      let file = try AVAudioFile(forWriting: m4a, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100.0, AVNumberOfChannelsKey: 1])
      let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 44100)!
      buffer.frameLength = 44100
      try file.write(from: buffer)
    }
    try silentWAV().write(to: source.appendingPathComponent("bass.wav"))
    try put(source.appendingPathComponent("junk.mp3"), Data("not audio".utf8))
    let library = testLibrary(readable: false)
    let (entry, report) = try await library.importFolder(source, title: "A")
    #expect(Set(entry.stems.map(\.name)) == ["keys", "bass"])
    #expect(report.skipped == 1)
    #expect(Set(entry.stems.map { ($0.file as NSString).pathExtension }) == ["m4a", "wav"])
    let audio = try #require(await library.audio(entry.id))
    #expect(audio.stems.count == 2)
  }
  @Test func everyListedExtensionIsTaken() async throws {
    let source = tempDir()
    for ext in ["wav", "mp3", "m4a", "aac"] { try put(source.appendingPathComponent("s.\(ext)")) }
    let (entry, _) = try await testLibrary().importFolder(source, title: "A")
    #expect(entry.stems.count == 4)
  }
}
