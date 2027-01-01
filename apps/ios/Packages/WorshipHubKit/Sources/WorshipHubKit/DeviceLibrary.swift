import Foundation
import AVFoundation
import Darwin
/// Songs that live on this device only (no account, outside every church; see docs/native-apps.md, "Standalone rules both
/// apps follow"): stems the person imported, and their chart and beats. Kept in Application Support, which the system does
/// not clear, one folder per song (`<id>/song.json`, `<id>/stems/NN.ext`, `<id>/chart.pro`). Never uploaded.
///
/// Safety in short: on-disk names are generated, never taken from imported names; every import is built in `.staging` and
/// moved into place in one rename; a delete moves the folder to `.trash` first; `song.json` is replaced through a checked
/// temporary file; nothing here uses the network.
public actor DeviceLibrary {
  /// What is kept about a device song besides its files.
  public struct Entry: Codable, Sendable, Hashable {
    public static let currentSchema = 2
    public var id: String
    public var title: String
    public var artist: String?
    public var key: String?
    public var bpm: Double?
    public var meter: Int?
    /// milliseconds of every beat, and which of them start a bar (indices); both nil without beats
    public var beats: [Int]?
    public var downbeats: [Int]?
    /// when the song was added, milliseconds since 1970 (one rule for iOS and Android)
    public var addedAt: Int
    /// the stems, in the order they were found (shown in band order)
    public var stems: [Stem]
    public var schemaVersion: Int
    /// not stored: the song's stems are listed but not on disk (for example after a restore from a backup)
    public internal(set) var stemsMissing = false
    /// not stored: the song has a chart file
    public internal(set) var hasChart = false
    /// not stored: the song has chords from a chords file (`analysis.json`)
    public internal(set) var hasAnalysis = false
    public struct Stem: Codable, Sendable, Hashable {
      /// path inside the song's `stems/` folder (generated: `01.m4a`; an older import used the original name)
      public var file: String
      public var name: String
      public var group: String
      public var mix: Bool
    }
    private enum CodingKeys: String, CodingKey { case id, title, artist, key, bpm, meter, beats, downbeats, added, addedAt, stems, schemaVersion }
    public init(id: String, title: String, artist: String? = nil, key: String? = nil, bpm: Double? = nil, meter: Int? = nil, beats: [Int]? = nil, downbeats: [Int]? = nil, addedAt: Int = Int(Date().timeIntervalSince1970 * 1000), stems: [Stem] = []) {
      self.id = id
      self.title = title
      self.artist = artist
      self.key = key
      self.bpm = bpm
      self.meter = meter
      self.beats = beats
      self.downbeats = downbeats
      self.addedAt = addedAt
      self.stems = stems
      schemaVersion = Self.currentSchema
    }
    public init(from decoder: Decoder) throws {
      let c = try decoder.container(keyedBy: CodingKeys.self)
      id = try c.decode(String.self, forKey: .id)
      title = try c.decode(String.self, forKey: .title)
      artist = try c.decodeIfPresent(String.self, forKey: .artist)
      key = try c.decodeIfPresent(String.self, forKey: .key)
      bpm = try c.decodeIfPresent(Double.self, forKey: .bpm)
      meter = try c.decodeIfPresent(Int.self, forKey: .meter)
      beats = try c.decodeIfPresent([Int].self, forKey: .beats)
      downbeats = try c.decodeIfPresent([Int].self, forKey: .downbeats)
      // step 1 wrote `addedAt` as a Date (seconds since 2001); now `added` in milliseconds since 1970
      if let ms = try c.decodeIfPresent(Int.self, forKey: .added) {
        addedAt = ms
      } else if let legacy = try c.decodeIfPresent(Double.self, forKey: .addedAt) {
        addedAt = Int(Date(timeIntervalSinceReferenceDate: legacy).timeIntervalSince1970 * 1000)
      } else {
        addedAt = 0
      }
      stems = try c.decode([Stem].self, forKey: .stems)
      // a file without a version is the first schema
      schemaVersion = try c.decodeIfPresent(Int.self, forKey: .schemaVersion) ?? 1
    }
    public func encode(to encoder: Encoder) throws {
      var c = encoder.container(keyedBy: CodingKeys.self)
      try c.encode(id, forKey: .id)
      try c.encode(title, forKey: .title)
      try c.encodeIfPresent(artist, forKey: .artist)
      try c.encodeIfPresent(key, forKey: .key)
      try c.encodeIfPresent(bpm, forKey: .bpm)
      try c.encodeIfPresent(meter, forKey: .meter)
      try c.encodeIfPresent(beats, forKey: .beats)
      try c.encodeIfPresent(downbeats, forKey: .downbeats)
      try c.encode(addedAt, forKey: .added)
      try c.encode(stems, forKey: .stems)
      try c.encode(Self.currentSchema, forKey: .schemaVersion)
    }
    /// The song's beats, when it has them.
    public var music: BeatSet? {
      guard let bpm, let meter, let beats, !beats.isEmpty else { return nil }
      return BeatSet(bpm: bpm, meter: meter, beats: beats, downbeats: downbeats ?? [])
    }
    public var song: Song { Song(id: id, title: title, artist: artist, key: key, bpm: bpm, meter: meter, hasStems: !stems.isEmpty && !stemsMissing) }
  }
  /// One folder of the library: a song, or a folder that can't be opened (offers Delete only).
  public enum DeviceLibraryItem: Sendable, Identifiable {
    case song(Entry)
    case broken(id: DeviceID, bytes: Int64)
    public var id: String {
      switch self {
      case .song(let entry): entry.id
      case .broken(let id, _): id.value
      }
    }
  }
  public typealias ImportError = WorshipHubKit.ImportError
  /// The audio the importer takes. FLAC, AIFF and CAF are listed because the system decoder reads them (iOS only; the
  /// Android app takes WAV, MP3, M4A, AAC).
  public static let audioExtensions: Set<String> = ["wav", "mp3", "m4a", "aac", "aif", "aiff", "caf", "flac"]
  public static let idPrefix = DeviceID.prefix
  private let root: URL
  private let limits: ImportLimits
  private let freeSpace: @Sendable () throws -> Int64?
  private let audioCheck: @Sendable (URL) -> Bool
  private var prepared = false
  private var activeStaging: Set<String> = []
  private var importing = false
  /// `freeSpace` answers the bytes free for important uses, or nil when it can't tell (the import is then refused).
  public init(
    root: URL? = nil, limits: ImportLimits = .standard,
    freeSpace: (@Sendable () throws -> Int64?)? = nil,
    audioCheck: (@Sendable (URL) -> Bool)? = nil
  ) {
    let base = root ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("device-library", isDirectory: true)
    self.root = base
    self.limits = limits
    self.freeSpace = freeSpace ?? {
      try base.deletingLastPathComponent().resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage
    }
    self.audioCheck = audioCheck ?? { url in
      guard let file = try? AVAudioFile(forReading: url) else { return false }
      return file.length > 0
    }
  }
  // MARK: Folders
  private var staging: URL { root.appendingPathComponent(".staging", isDirectory: true) }
  private var trash: URL { root.appendingPathComponent(".trash", isDirectory: true) }
  private func folder(_ id: String) -> URL? { DeviceID.isValid(id) ? root.appendingPathComponent(id, isDirectory: true) : nil }
  private func makeDirectory(_ url: URL) throws {
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
  }
  private static func excludeFromBackup(_ url: URL) {
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var copy = url
    try? copy.setResourceValues(values)
  }
  /// Creates the library folders and, once, sweeps what a crash or an old import left behind.
  private func prepare() {
    guard !prepared else { return }
    prepared = true
    try? makeDirectory(root)
    try? makeDirectory(staging)
    try? makeDirectory(trash)
    Self.excludeFromBackup(staging)
    Self.excludeFromBackup(trash)
    sweep()
  }
  /// Removes `.staging` and `.trash` leftovers (not an import running now), and a `dev_` folder with no `song.json` at all that
  /// is over an hour old. A folder whose `song.json` can't be read is never removed: it shows as a broken row.
  func sweep(now: Date = Date()) {
    let fm = FileManager.default
    for leftover in (try? fm.contentsOfDirectory(at: staging, includingPropertiesForKeys: nil)) ?? [] where !activeStaging.contains(leftover.lastPathComponent) {
      try? fm.removeItem(at: leftover)
    }
    for leftover in (try? fm.contentsOfDirectory(at: trash, includingPropertiesForKeys: nil)) ?? [] { try? fm.removeItem(at: leftover) }
    for folder in (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.contentModificationDateKey])) ?? [] where DeviceID.isValid(folder.lastPathComponent) {
      guard !fm.fileExists(atPath: folder.appendingPathComponent("song.json").path) else { continue }
      let modified = (try? folder.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? now
      if now.timeIntervalSince(modified) > 3600 { try? fm.removeItem(at: folder) }
    }
  }
  // MARK: Reading
  /// Every device song and every folder that can't be opened.
  public func list() -> [DeviceLibraryItem] {
    prepare()
    let fm = FileManager.default
    var items: [DeviceLibraryItem] = []
    for url in (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [] {
      guard let id = DeviceID(url.lastPathComponent) else { continue }
      if var entry = readEntry(id.value) {
        decorate(&entry)
        items.append(.song(entry))
      } else if fm.fileExists(atPath: url.appendingPathComponent("song.json").path) {
        items.append(.broken(id: id, bytes: size(id.value)))
      }
    }
    return items.sorted {
      switch ($0, $1) {
      case (.song(let a), .song(let b)): return a.addedAt > b.addedAt
      case (.song, .broken): return true
      default: return false
      }
    }
  }
  /// The songs only.
  public func songs() -> [Entry] { list().compactMap { if case .song(let entry) = $0 { entry } else { nil } } }
  public func entry(_ id: String) -> Entry? {
    prepare()
    guard var entry = readEntry(id) else { return nil }
    decorate(&entry)
    return entry
  }
  private func decorate(_ entry: inout Entry) {
    guard let base = folder(entry.id) else { return }
    let fm = FileManager.default
    entry.hasChart = fm.fileExists(atPath: base.appendingPathComponent("chart.pro").path)
    entry.hasAnalysis = fm.fileExists(atPath: base.appendingPathComponent(DeviceAnalysis.fileName).path)
    let stems = base.appendingPathComponent("stems", isDirectory: true)
    entry.stemsMissing = entry.stems.contains { stemURL($0.file, in: stems) == nil }
  }
  /// song.json of `id`: the folder's own id, the right schema, nothing else.
  private func readEntry(_ id: String) -> Entry? {
    if let base = folder(id), Self.hasChartLeftovers(base) { recoverChart(in: base, id: id) }
    return readEntryRaw(id)
  }
  private static func hasChartLeftovers(_ base: URL) -> Bool {
    [chartMarker, chartTemp, chartTrash].contains { name in
      var info = stat()
      return lstat(base.appendingPathComponent(name).path, &info) == 0
    }
  }
  private func readEntryRaw(_ id: String) -> Entry? {
    guard let base = folder(id), let data = try? Data(contentsOf: base.appendingPathComponent("song.json")),
      let entry = try? JSONDecoder().decode(Entry.self, from: data), entry.id == id, entry.schemaVersion <= Entry.currentSchema
    else { return nil }
    return entry
  }
  /// The file of a stem inside `stems/`, only when it is a plain file there (no `..`, no link, no other place).
  private func stemURL(_ relative: String, in stems: URL) -> URL? {
    let parts = relative.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
    guard !parts.isEmpty, parts.allSatisfy({ SafeFS.validComponent($0) }) else { return nil }
    let url = parts.reduce(stems) { $0.appendingPathComponent($1) }
    var info = stat()
    guard lstat(url.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG else { return nil }
    let expected = parts.reduce(stems.resolvingSymlinksInPath()) { $0.appendingPathComponent($1) }.path
    return url.resolvingSymlinksInPath().path == expected ? url : nil
  }
  /// The song's audio as the player reads it: its stems as files on this device, in band order, and its beats.
  public func audio(_ id: String) -> SongAudio? {
    guard let entry = entry(id), let base = folder(id) else { return nil }
    let stemsFolder = base.appendingPathComponent("stems", isDirectory: true)
    let stems = entry.stems.compactMap { s -> SongStem? in
      guard let url = stemURL(s.file, in: stemsFolder) else { return nil }
      return SongStem(id: s.file, name: s.name, group: s.group, mix: s.mix, url: url, version: nil)
    }
    // a partly restored song never plays a partial mix
    guard !stems.isEmpty, stems.count == entry.stems.count else { return nil }
    return SongAudio(songId: id, tier: nil, tiers: [], stems: stems.sorted(by: WorshipHub.bandOrder), key: entry.key, bpm: entry.bpm, meter: entry.meter, beats: entry.music?.clickBeats ?? [])
  }
  /// The song's chart (ChordPro or plain text), if it has one.
  public func chart(_ id: String) -> String? {
    prepare()
    guard readEntry(id) != nil, let base = folder(id) else { return nil }
    let file = base.appendingPathComponent("chart.pro")
    var info = stat()
    guard lstat(file.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG, info.st_size <= limits.maxChartBytes * 2,
      let data = try? Data(contentsOf: file)
    else { return nil }
    return try? ChartFileText.validate(data, maxBytes: limits.maxChartBytes * 2)
  }
  /// The song's length in seconds: its longest stem (nil without readable stems).
  public func duration(_ id: String) -> Double? {
    guard let audio = audio(id) else { return nil }
    let lengths = audio.stems.compactMap { stem -> Double? in
      guard let file = try? AVAudioFile(forReading: stem.url), file.processingFormat.sampleRate > 0 else { return nil }
      return Double(file.length) / file.processingFormat.sampleRate
    }
    return lengths.max()
  }
  /// Bytes the song takes on the device.
  public func size(_ id: String) -> Int64 {
    guard let base = folder(id) else { return 0 }
    let files = FileManager.default.enumerator(at: base, includingPropertiesForKeys: [.fileSizeKey])
    var total: Int64 = 0
    while let file = files?.nextObject() as? URL { total += Int64((try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    return total
  }
  // MARK: Writing song.json
  /// Replaces song.json through a temporary file that is read back, then one rename: a crash leaves the old or the new file.
  private func writeEntry(_ entry: Entry, in base: URL) throws {
    let data = try JSONEncoder().encode(entry)
    let temporary = base.appendingPathComponent("song.json.tmp")
    try data.write(to: temporary)
    guard let back = try? JSONDecoder().decode(Entry.self, from: Data(contentsOf: temporary)), back.id == entry.id, back.stems == entry.stems else {
      try? FileManager.default.removeItem(at: temporary)
      throw ImportError.damaged
    }
    guard Darwin.rename(temporary.path, base.appendingPathComponent("song.json").path) == 0 else {
      try? FileManager.default.removeItem(at: temporary)
      throw ImportError.damaged
    }
  }
  private func mutate(_ id: String, _ change: (inout Entry) throws -> Void) throws {
    prepare()
    guard let base = folder(id), var entry = readEntry(id) else { throw ImportError.damaged }
    try change(&entry)
    try writeEntry(entry, in: base)
  }
  /// New title, artist and key (cleaned). An empty title is refused and the old one stays.
  public func update(_ id: String, title: String, artist: String?, key: String?) throws {
    let clean = DisplayName.clean(title)
    guard !clean.isEmpty else { throw ImportError.badTitle }
    try mutate(id) {
      $0.title = clean
      let a = artist.map(DisplayName.clean) ?? ""
      $0.artist = a.isEmpty ? nil : a
      let k = String((key.map(DisplayName.clean) ?? "").prefix(12))
      $0.key = k.isEmpty ? nil : k
    }
  }
  public func rename(_ id: String, to title: String) throws {
    let clean = DisplayName.clean(title)
    guard !clean.isEmpty else { throw ImportError.badTitle }
    try mutate(id) { $0.title = clean }
  }
  /// Sets the song's beats, or clears them (nil).
  public func saveBeats(_ id: String, _ music: BeatSet?) throws {
    if let music {
      guard Beats.bpmRange.contains(music.bpm), Beats.meterRange.contains(music.meter), !music.beats.isEmpty, music.beats.count <= Beats.maxBeats,
        music.beats.allSatisfy({ $0 >= 0 }), music.downbeats.allSatisfy({ $0 >= 0 && $0 < music.beats.count })
      else { throw ImportError.damaged }
    }
    try mutate(id) {
      $0.bpm = music?.bpm
      $0.meter = music?.meter
      $0.beats = music?.beats
      $0.downbeats = music?.downbeats
    }
  }
  // MARK: Chords
  /// The song's analysis file (chords from a chords file, with the song's beats as they are now), or nil. Only a plain file of a sane size is read.
  public func analysisData(_ id: String) -> Data? {
    prepare()
    guard let entry = readEntry(id), let base = folder(id) else { return nil }
    let file = base.appendingPathComponent(DeviceAnalysis.fileName)
    var info = stat()
    guard lstat(file.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG, info.st_size <= 4 * Int64(BeatFile.maxBytes) else { return nil }
    return (try? Data(contentsOf: file)).map { DeviceAnalysis.withBeats($0, entry.music) }
  }
  /// Keeps the chords as the song's analysis (replacing one), or removes it (nil). The new file is written to a temporary file and read
  /// back, then renamed over `analysis.json`: a crash leaves the old file or the new one.
  public func saveChords(_ id: String, _ chords: ChordsFileResult?) throws {
    prepare()
    guard let base = folder(id), let entry = readEntry(id) else { throw ImportError.damaged }
    let live = base.appendingPathComponent(DeviceAnalysis.fileName)
    guard let chords else {
      if FileManager.default.fileExists(atPath: live.path) { try FileManager.default.removeItem(at: live) }
      return
    }
    let data = DeviceAnalysis.data(chords: chords, beats: entry.music)
    let temporary = base.appendingPathComponent(DeviceAnalysis.fileName + ".tmp")
    do {
      try data.write(to: temporary)
      guard let back = try? Data(contentsOf: temporary), back == data, (try? JSONSerialization.jsonObject(with: back)) != nil,
        Darwin.rename(temporary.path, live.path) == 0
      else { throw ImportError.damaged }
    } catch {
      try? FileManager.default.removeItem(at: temporary)
      throw error as? ImportError ?? ImportError.damaged
    }
  }
  // MARK: Chart
  /// Keeps `data` as the song's chart (replacing one), after the one text rule. Returns the text kept.
  ///
  /// Journalled, so a crash or a failure at any point leaves the old chart or the new one, never neither, and the song's key and
  /// the chart agree: the new text is written to `chart.pro.tmp` and read back, then `chart.op` (the operation and the key to
  /// set) is written, then the temporary file is renamed over `chart.pro`, the key is saved, and the marker is removed. A marker
  /// found later (`recoverChart`, before any read) is finished, never undone.
  @discardableResult
  public func importChart(_ id: String, _ data: Data) throws -> String {
    prepare()
    guard readEntry(id) != nil, let base = folder(id) else { throw ImportError.damaged }
    let text = try ChartFileText.validate(data, maxBytes: limits.maxChartBytes)
    let temporary = base.appendingPathComponent(Self.chartTemp)
    let marker = base.appendingPathComponent(Self.chartMarker)
    do {
      try Data(text.utf8).write(to: temporary)
      guard (try? Data(contentsOf: temporary)) == Data(text.utf8) else { throw ImportError.damaged }
      try fault(.replaceTempWritten)
    } catch {
      if !(error is SimulatedCrash) { try? FileManager.default.removeItem(at: temporary) }
      throw error
    }
    let journal = ChartJournal(op: .replace, key: ChartFileText.key(of: text))
    do {
      try JSONEncoder().encode(journal).write(to: marker, options: .atomic)
      try fault(.replaceMarkerWritten)
    } catch {
      if !(error is SimulatedCrash) {
        try? FileManager.default.removeItem(at: marker)
        try? FileManager.default.removeItem(at: temporary)
      }
      throw error
    }
    do {
      try finishChart(in: base, id: id, journal: journal)
    } catch {
      // the change is decided (the marker is down): finish it now if possible, else the next read does
      if !(error is SimulatedCrash) {
        // before the rename nothing has changed: undo it. After it the new chart is in place: finish.
        if FileManager.default.fileExists(atPath: temporary.path) {
          try? FileManager.default.removeItem(at: marker)
          try? FileManager.default.removeItem(at: temporary)
        } else {
          recoverChart(in: base, id: id)
          if !FileManager.default.fileExists(atPath: marker.path) { return text }
        }
      }
      throw error
    }
    return text
  }
  public func removeChart(_ id: String) throws {
    prepare()
    guard readEntry(id) != nil, let base = folder(id) else { throw ImportError.damaged }
    let marker = base.appendingPathComponent(Self.chartMarker)
    guard FileManager.default.fileExists(atPath: base.appendingPathComponent("chart.pro").path) else { return }
    let journal = ChartJournal(op: .remove, key: nil)
    do {
      try JSONEncoder().encode(journal).write(to: marker, options: .atomic)
      try fault(.removeMarkerWritten)
    } catch {
      if !(error is SimulatedCrash) { try? FileManager.default.removeItem(at: marker) }
      throw error
    }
    do {
      try finishChart(in: base, id: id, journal: journal)
    } catch {
      if !(error is SimulatedCrash) {
        if FileManager.default.fileExists(atPath: base.appendingPathComponent("chart.pro").path) {
          // still in place: undo the decision
          try? FileManager.default.removeItem(at: marker)
        } else {
          recoverChart(in: base, id: id)
          if !FileManager.default.fileExists(atPath: marker.path) { return }
        }
      }
      throw error
    }
  }
  // MARK: Chart journal
  static let chartTemp = "chart.pro.tmp"
  static let chartTrash = "chart.pro.trash"
  static let chartMarker = "chart.op"
  struct ChartJournal: Codable, Equatable {
    enum Op: String, Codable { case replace, remove }
    var op: Op
    /// replace only: the key the new chart names, set on the song if it has none
    var key: String?
  }
  /// The points where a test makes the operation stop, as a crash would (nothing after it runs, nothing is cleaned up).
  enum ChartStep: Sendable, CaseIterable {
    case replaceTempWritten, replaceMarkerWritten, replaceRenamed, replaceMetadataSaved
    case removeMarkerWritten, removeRenamed, removeTrashDeleted
  }
  struct SimulatedCrash: Error {}
  private var faults: (@Sendable (ChartStep) throws -> Void)?
  func setFaults(_ faults: (@Sendable (ChartStep) throws -> Void)?) { self.faults = faults }
  private func fault(_ step: ChartStep) throws { try faults?(step) }
  /// Carries a decided operation to its end. Every step can be repeated, so it is also what recovery runs.
  private func finishChart(in base: URL, id: String, journal: ChartJournal) throws {
    let fm = FileManager.default
    let temporary = base.appendingPathComponent(Self.chartTemp)
    let live = base.appendingPathComponent("chart.pro")
    let trashed = base.appendingPathComponent(Self.chartTrash)
    let marker = base.appendingPathComponent(Self.chartMarker)
    switch journal.op {
    case .replace:
      if fm.fileExists(atPath: temporary.path) {
        // never put an unreadable file in place of the chart
        guard let data = try? Data(contentsOf: temporary), (try? ChartFileText.validate(data, maxBytes: limits.maxChartBytes)) != nil else {
          try? fm.removeItem(at: temporary)
          try? fm.removeItem(at: marker)
          return
        }
        guard Darwin.rename(temporary.path, live.path) == 0 else { throw ImportError.damaged }
      }
      try fault(.replaceRenamed)
      if let key = journal.key, var entry = readEntryRaw(id), entry.key == nil {
        entry.key = key
        try writeEntry(entry, in: base)
      }
      try fault(.replaceMetadataSaved)
    case .remove:
      if fm.fileExists(atPath: live.path) {
        try? fm.removeItem(at: trashed)
        guard Darwin.rename(live.path, trashed.path) == 0 else { throw ImportError.damaged }
      }
      try fault(.removeRenamed)
      try? fm.removeItem(at: trashed)
      try fault(.removeTrashDeleted)
    }
    try? fm.removeItem(at: marker)
  }
  /// Before a song is read: finishes an operation a crash interrupted, and clears what no operation owns. A chart that is
  /// the only valid copy is never deleted.
  private func recoverChart(in base: URL, id: String) {
    let fm = FileManager.default
    let marker = base.appendingPathComponent(Self.chartMarker)
    let temporary = base.appendingPathComponent(Self.chartTemp)
    let trashed = base.appendingPathComponent(Self.chartTrash)
    let live = base.appendingPathComponent("chart.pro")
    if fm.fileExists(atPath: marker.path) {
      if let data = try? Data(contentsOf: marker), let journal = try? JSONDecoder().decode(ChartJournal.self, from: data) {
        if (try? finishChart(in: base, id: id, journal: journal)) != nil { return }
        return  // could not finish now: left for the next read, the marker keeps the decision
      }
      // an unreadable marker decided nothing
      try? fm.removeItem(at: marker)
    }
    try? fm.removeItem(at: temporary)
    if fm.fileExists(atPath: trashed.path) {
      // a removal's leftover with no marker: the chart goes back if nothing else is there
      if fm.fileExists(atPath: live.path) { try? fm.removeItem(at: trashed) } else { _ = Darwin.rename(trashed.path, live.path) }
    }
  }
  // MARK: Importing
  /// Reads a folder, zip or picked files without copying them.
  public func scan(_ source: ImportSource) throws -> ImportPlan {
    prepare()
    return try ImportPlan.scan(source, limits: limits)
  }
  /// Imports a folder of stems as one song: audio at the top are single stems; a subfolder is a group (its combined stem
  /// is the file named like the folder, `guitar/guitar.mp3`, the rest its parts).
  public func importFolder(_ source: URL, title: String, progress: @escaping @Sendable (Int64, Int64) -> Void = { _, _ in }) async throws -> (Entry, ImportReport) {
    let plan = try scan(.folder(source))
    defer { plan.close() }
    return try await importSong(plan, title: title, progress: progress)
  }
  public func importZip(_ source: URL, title: String, progress: @escaping @Sendable (Int64, Int64) -> Void = { _, _ in }) async throws -> (Entry, ImportReport) {
    let plan = try scan(.zip(source))
    defer { plan.close() }
    return try await importSong(plan, title: title, progress: progress)
  }
  /// Imports audio files picked one by one as one song (single stems, no groups).
  public func importFiles(_ files: [URL], title: String, progress: @escaping @Sendable (Int64, Int64) -> Void = { _, _ in }) async throws -> (Entry, ImportReport) {
    let plan = try scan(.files(files))
    defer { plan.close() }
    return try await importSong(plan, title: title, progress: progress)
  }
  /// Copies what the scan found into a new song. Re-checks every file as it copies (the scan is advice only).
  public func importSong(_ plan: ImportPlan, title: String, progress: @escaping @Sendable (Int64, Int64) -> Void = { _, _ in }) async throws -> (Entry, ImportReport) {
    prepare()
    guard !importing else { throw ImportError.busy }
    guard !plan.isClosed else { throw ImportError.changed }
    guard let free = try? freeSpace() else { throw ImportError.freeSpaceUnknown }
    let (needed, overflow) = plan.totalBytes.addingReportingOverflow(limits.spare)
    guard !overflow, free >= needed else { throw ImportError.noSpace }
    importing = true
    let id = DeviceID.make()
    activeStaging.insert(id.value)
    defer {
      importing = false
      activeStaging.remove(id.value)
    }
    let work = staging.appendingPathComponent(id.value, isDirectory: true)
    do {
      try makeDirectory(work.appendingPathComponent("stems", isDirectory: true))
      let copied = try await Self.copyAll(plan, into: work, limits: limits, audioCheck: audioCheck, progress: progress)
      guard !copied.stems.isEmpty else { throw ImportError.noAudio }
      var entry = Entry(id: id.value, title: DisplayName.clean(title, fallback: DisplayName.clean(plan.suggestedTitle, fallback: "Untitled")), stems: copied.stems)
      var report = ImportReport(skipped: plan.skipped + copied.skipped, warnings: plan.warnings)
      if let chart = copied.chart {
        try Data(chart.utf8).write(to: work.appendingPathComponent("chart.pro"))
        report.chartTaken = true
        entry.key = ChartFileText.key(of: chart)
      }
      // the beat and chords files beside the stems are read again here (the scan is advice only), against the length of the copied stems
      let length = plan.beatFile == nil && plan.chordsFile == nil ? nil : copied.stems.compactMap { stem -> Double? in
        guard let file = try? AVAudioFile(forReading: work.appendingPathComponent("stems").appendingPathComponent(stem.file)), file.processingFormat.sampleRate > 0 else { return nil }
        return Double(file.length) / file.processingFormat.sampleRate
      }.max()
      if let item = plan.beatFile {
        if let data = plan.readSmall(item, limit: BeatFile.maxBytes), let beats = try? BeatFile.read(data, duration: length) {
          entry.bpm = beats.set.bpm
          entry.meter = beats.set.meter
          entry.beats = beats.set.beats
          entry.downbeats = beats.set.downbeats
          report.beatsTaken = true
        } else {
          report.skipped += 1
        }
      }
      if let item = plan.chordsFile {
        let keyData = plan.keyFile.flatMap { plan.readSmall($0, limit: BeatFile.maxBytes) }
        if let data = plan.readSmall(item, limit: BeatFile.maxBytes), let chords = try? ChordsFile.read(data, keyFile: keyData, songKey: entry.key, duration: length) {
          try DeviceAnalysis.data(chords: chords, beats: entry.music).write(to: work.appendingPathComponent(DeviceAnalysis.fileName))
          report.chordsTaken = true
        } else {
          report.skipped += 1
        }
      }
      try writeEntry(entry, in: work)
      try commit(work, as: id)
      return (entry, report)
    } catch {
      try? FileManager.default.removeItem(at: work)
      if error is CancellationError { throw ImportError.cancelled }
      throw error
    }
  }
  /// A song with a chart and no stems.
  public func createChartOnly(title: String, chart: Data) throws -> Entry {
    prepare()
    let text = try ChartFileText.validate(chart, maxBytes: limits.maxChartBytes)
    let clean = DisplayName.clean(title)
    guard !clean.isEmpty else { throw ImportError.badTitle }
    let id = DeviceID.make()
    let work = staging.appendingPathComponent(id.value, isDirectory: true)
    do {
      try makeDirectory(work)
      try Data(text.utf8).write(to: work.appendingPathComponent("chart.pro"))
      var entry = Entry(id: id.value, title: clean)
      entry.key = ChartFileText.key(of: text)
      try writeEntry(entry, in: work)
      try commit(work, as: id)
      return entry
    } catch {
      try? FileManager.default.removeItem(at: work)
      throw error
    }
  }
  /// Checks the staged song reads back, then moves it into the library in one rename.
  private func commit(_ work: URL, as id: DeviceID) throws {
    let data = try Data(contentsOf: work.appendingPathComponent("song.json"))
    let back = try JSONDecoder().decode(Entry.self, from: data)
    guard back.id == id.value else { throw ImportError.damaged }
    let stems = work.appendingPathComponent("stems", isDirectory: true)
    for stem in back.stems { guard stemURL(stem.file, in: stems) != nil else { throw ImportError.damaged } }
    Self.excludeFromBackup(stems)
    guard let destination = folder(id.value), Darwin.rename(work.path, destination.path) == 0 else { throw ImportError.damaged }
  }
  /// The copy loop, off the actor: it writes only into its own staging folder.
  private static func copyAll(_ plan: ImportPlan, into work: URL, limits: ImportLimits, audioCheck: @Sendable (URL) -> Bool, progress: @Sendable (Int64, Int64) -> Void) async throws -> (stems: [Entry.Stem], skipped: Int, chart: String?) {
    var stems: [Entry.Stem] = []
    var skipped = 0
    var done: Int64 = 0
    var songBytes: Int64 = 0
    let stemsFolder = work.appendingPathComponent("stems", isDirectory: true)
    for item in plan.stems {
      try Task.checkCancellation()
      let name = String(format: "%02d", stems.count + skipped + 1) + "." + item.ext
      let target = stemsFolder.appendingPathComponent(name)
      let written = try copy(item, from: plan, to: target, limit: min(limits.maxStemBytes, limits.maxSongBytes - songBytes)) { chunk in
        done += chunk
        progress(done, plan.totalBytes)
      }
      songBytes += written
      guard audioCheck(target) else {
        try? FileManager.default.removeItem(at: target)
        skipped += 1
        continue
      }
      let group = item.group
      stems.append(Entry.Stem(file: name, name: item.name, group: group, mix: !group.isEmpty && item.stem.caseInsensitiveCompare(group) == .orderedSame))
    }
    var chart: String?
    if let item = plan.chart, item.size <= Int64(limits.maxChartBytes) {
      let temporary = work.appendingPathComponent("chart.in")
      defer { try? FileManager.default.removeItem(at: temporary) }
      if (try? copy(item, from: plan, to: temporary, limit: Int64(limits.maxChartBytes)) { _ in }) != nil,
        let data = try? Data(contentsOf: temporary), let text = try? ChartFileText.validate(data, maxBytes: limits.maxChartBytes) {
        chart = text
      } else {
        skipped += 1
      }
    }
    return (stems, skipped, chart)
  }
  /// One file, streamed in 1 MB chunks into a new file, counting the bytes actually written.
  private static func copy(_ item: ImportPlan.Item, from plan: ImportPlan, to target: URL, limit: Int64, chunk: (Int64) -> Void) throws -> Int64 {
    let out = try SafeFS.create(target.path)
    var failed = true
    defer {
      close(out)
      if failed { try? FileManager.default.removeItem(at: target) }
    }
    var written: Int64 = 0
    func put(_ bytes: UnsafeRawBufferPointer) throws {
      written += Int64(bytes.count)
      guard written <= limit else { throw ImportError.tooBig }
      try SafeFS.writeAll(out, bytes.baseAddress!, bytes.count)
      chunk(Int64(bytes.count))
    }
    switch plan.backing {
    case .zip(let archive, let entries):
      guard let entry = entries[item.index] else { throw ImportError.damagedZip }
      guard entry.uncompressed <= UInt64(limit) else { throw ImportError.tooBig }
      try archive.extract(entry) { try put($0) }
    case .folder(let root):
      let (fd, size) = try SafeFS.openUnder(root, item.path)
      defer { close(fd) }
      try stream(fd, size: size, put)
    case .files(let files):
      guard let file = files[item.index] else { throw ImportError.changed }
      try stream(file.fd, size: file.size, put)
    }
    failed = false
    return written
  }
  private static func stream(_ fd: Int32, size: Int64, _ put: (UnsafeRawBufferPointer) throws -> Void) throws {
    let size = max(size, 0)
    let capacity = 1 << 20
    let buffer = UnsafeMutableRawPointer.allocate(byteCount: capacity, alignment: 16)
    defer { buffer.deallocate() }
    var offset: UInt64 = 0
    while offset < UInt64(size) {
      if Task.isCancelled { throw ImportError.cancelled }
      let n = Int(min(UInt64(capacity), UInt64(size) - offset))
      let got = try SafeFS.readAt(fd, buffer, n, offset)
      guard got == n else { throw ImportError.changed }
      try put(UnsafeRawBufferPointer(start: buffer, count: n))
      offset += UInt64(n)
    }
    // a source that grew while it was copied is refused
    var probe: UInt8 = 0
    if try SafeFS.readAt(fd, &probe, 1, UInt64(size)) > 0 { throw ImportError.changed }
  }
  // MARK: Deleting
  /// Deletes a song for good: the folder moves to `.trash` first (if that fails nothing else happens), then `onRemoved` runs
  /// (close the player, forget the song's settings), then the trash is emptied.
  public func delete(_ id: String, onRemoved: @Sendable () async -> Void = {}) async throws {
    prepare()
    guard let base = folder(id) else { throw ImportError.notFound }
    guard FileManager.default.fileExists(atPath: base.path) else { throw ImportError.notFound }
    let target = trash.appendingPathComponent(UUID().uuidString, isDirectory: true)
    guard Darwin.rename(base.path, target.path) == 0 else { throw ImportError.damaged }
    await onRemoved()
    try? FileManager.default.removeItem(at: target)
  }
  public func remove(_ id: String) async {
    try? await delete(id)
  }
}
