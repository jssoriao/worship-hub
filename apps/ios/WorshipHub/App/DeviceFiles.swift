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
extension AppModel {
  /// Reads the picked file(s) through the one reader and says what they hold; nothing is saved. A chords file may come with its
  /// key file (told apart by content), which only decides sharps or flats.
  func previewDeviceFile(_ urls: [URL], kind: DeviceFileKind, song: Song) async -> Result<DeviceFilePreview, Error> {
    var blobs: [Data] = []
    for url in urls.prefix(4) {
      let scoped = url.startAccessingSecurityScopedResource()
      defer { if scoped { url.stopAccessingSecurityScopedResource() } }
      guard let handle = try? FileHandle(forReadingFrom: url) else { return .failure(ImportError.damaged) }
      defer { try? handle.close() }
      blobs.append((try? handle.read(upToCount: BeatFile.maxBytes + 1)) ?? Data())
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
