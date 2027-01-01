import Foundation
import WorshipHubKit
import WorshipHubMusic
/// A beat file or a chords file of a device song's page, picked from Files.
enum DeviceFileKind { case beats, chords }
/// What a picked file gave, shown before anything is saved.
struct DeviceFilePreview: Identifiable {
  let id = UUID()
  let kind: DeviceFileKind
  let song: Song
  /// "130 bpm · 4/4 · 696 beats", "42 chords · key G"
  let summary: String
  /// "3 beats after the end of the song were left out"
  let note: String?
  fileprivate var beats: BeatFileResult?
  fileprivate var chords: ChordsFileResult?
}
/// Why a picked file could not be read at all (not why its content was refused).
enum DeviceFileError: Error, LocalizedError {
  case unreadable, inICloud
  var errorDescription: String? {
    switch self {
    case .unreadable: "Couldn't open that file. Try another file."
    case .inICloud: "That file is still in iCloud. Open Files and download it first."
    }
  }
}

extension AppModel {
  /// Copies a picked file into a unique app temporary file while the provider's access is open (regular files only, at most
  /// `BeatFile.maxBytes + 1` bytes, checked on the metadata and while streaming), closes the access, reads only the copy and removes it.
  /// Bigger files give one byte over the cap, so the reader refuses them as too big.
  static func readPicked(_ url: URL) throws -> Data {
    let scoped = url.startAccessingSecurityScopedResource()
    let temp = FileManager.default.temporaryDirectory.appendingPathComponent("picked-\(UUID().uuidString).tmp")
    defer { try? FileManager.default.removeItem(at: temp) }
    do {
      defer { if scoped { url.stopAccessingSecurityScopedResource() } }
      let keys: Set<URLResourceKey> = [.isRegularFileKey, .fileSizeKey, .ubiquitousItemDownloadingStatusKey]
      let values = try? url.resourceValues(forKeys: keys)
      if let status = values?.ubiquitousItemDownloadingStatus, status != .current { throw DeviceFileError.inICloud }
      guard values?.isRegularFile ?? true else { throw DeviceFileError.unreadable }
      let input = try FileHandle(forReadingFrom: url)
      defer { try? input.close() }
      guard FileManager.default.createFile(atPath: temp.path, contents: nil, attributes: [.protectionKey: FileProtectionType.complete]) else { throw DeviceFileError.unreadable }
      let output = try FileHandle(forWritingTo: temp)
      defer { try? output.close() }
      var left = BeatFile.maxBytes + 1
      while left > 0, let chunk = try input.read(upToCount: min(left, 64 * 1024)), !chunk.isEmpty {
        try output.write(contentsOf: chunk)
        left -= chunk.count
      }
    } catch let error as DeviceFileError {
      throw error
    } catch {
      throw DeviceFileError.unreadable
    }
    guard let data = try? Data(contentsOf: temp) else { throw DeviceFileError.unreadable }
    return data
  }

  /// Reads the picked file(s) through the one reader and says what they hold; nothing is saved. A chords file may come with its
  /// key file (told apart by content), which only decides sharps or flats.
  func previewDeviceFile(_ urls: [URL], kind: DeviceFileKind, song: Song) async -> Result<DeviceFilePreview, Error> {
    var blobs: [Data] = []
    for url in urls.prefix(4) {
      do { blobs.append(try Self.readPicked(url)) } catch { return .failure(error) }
    }
    let duration = await device.duration(song.id)
    do {
      switch kind {
      case .beats:
        guard let data = blobs.first else { throw BeatFileError.notABeatFile }
        let result = try BeatFile.read(data, duration: duration)
        return .success(DeviceFilePreview(kind: kind, song: song, summary: result.summary, note: result.trimmed > 0 ? "\(result.trimmed) beat\(result.trimmed == 1 ? "" : "s") after the end of the song left out." : nil, beats: result))
      case .chords:
        guard let data = blobs.first(where: ChordsFile.recognises) else { throw ChordsFileError.notAChordsFile }
        let result = try ChordsFile.read(data, keyFile: blobs.first { ChordsFile.keyInfo($0) != nil }, songKey: song.key, duration: duration)
        return .success(DeviceFilePreview(kind: kind, song: song, summary: result.summary, note: result.trimmed > 0 ? "\(result.trimmed) chord\(result.trimmed == 1 ? "" : "s") after the end of the song left out." : nil, chords: result))
      }
    } catch { return .failure(error) }
  }
  /// Saves what the preview showed (beats through `saveBeats`, chords through the library's checked write).
  func saveDeviceFile(_ preview: DeviceFilePreview) async -> String? {
    if let beats = preview.beats { return await saveBeats(preview.song, beats.set) }
    guard let chords = preview.chords else { return nil }
    return await saveChords(preview.song, chords)
  }
  /// Sets (or removes, nil) a device song's chords.
  func saveChords(_ song: Song, _ chords: ChordsFileResult?) async -> String? {
    do {
      try await device.saveChords(song.id, chords)
      await deviceChanged(song.id)
      return nil
    } catch { return error.localizedDescription }
  }
  /// The song's chords as an analysis, for the chart: nil without a chords file.
  func deviceAnalysis(_ song: Song) async -> Analysis? {
    await device.analysisData(song.id).flatMap(Analysis.parse)
  }
  /// "42 chords · key G" for the song's page, or nil.
  func deviceChordsSummary(_ song: Song) async -> String? {
    guard let analysis = await deviceAnalysis(song) else { return nil }
    let count = analysis.chords.filter { $0.simple != "N" }.count
    return "\(count) chord\(count == 1 ? "" : "s")" + (analysis.key.isEmpty ? "" : " · key \(analysis.key)")
  }
}
