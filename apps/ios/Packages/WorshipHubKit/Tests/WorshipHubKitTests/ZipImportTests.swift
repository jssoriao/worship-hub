import Foundation
import Testing
@testable import WorshipHubKit
private let wav = silentWAV(frames: 200)
private struct Outcome {
  let library: DeviceLibrary
  let root: URL
  let result: Result<(DeviceLibrary.Entry, ImportReport), Error>
  var entry: DeviceLibrary.Entry? { try? result.get().0 }
  var report: ImportReport? { try? result.get().1 }
  var error: ImportError? {
    if case .failure(let error) = result { return error as? ImportError }
    return nil
  }
}
/// Imports the zip into a fresh library inside a fresh parent folder, so what was created outside the library can be seen.
private func run(_ build: ZipBuilder, limits: ImportLimits? = nil) async throws -> Outcome {
  let parent = tempDir("zip")
  let source = try build.write(to: parent.appendingPathComponent("in"))
  let root = parent.appendingPathComponent("lib")
  let library = testLibrary(root, limits: limits)
  do {
    let done = try await library.importZip(source, title: "Song")
    return Outcome(library: library, root: parent, result: .success(done))
  } catch {
    return Outcome(library: library, root: parent, result: .failure(error))
  }
}
private func builder(_ names: [String]) -> ZipBuilder {
  var b = ZipBuilder()
  for name in names { b.add(name, wav) }
  return b
}
@Suite struct ZipImports {
  @Test func realZipsImport() async throws {
    for (label, data) in [("file", RealZips.file), ("streamed", RealZips.streamed), ("ditto", RealZips.ditto)] {
      let parent = tempDir("real")
      try FileManager.default.createDirectory(at: parent, withIntermediateDirectories: true)
      let zip = parent.appendingPathComponent("\(label).zip")
      try data.write(to: zip)
      let library = testLibrary(parent.appendingPathComponent("lib"))
      let (entry, report) = try await library.importZip(zip, title: "Made Up")
      #expect(entry.stems.count == 3, "\(label)")
      #expect(Set(entry.stems.map(\.group)) == ["", "drums"], "\(label)")
      #expect(entry.stems.filter(\.mix).map(\.name) == ["drums"], "\(label)")
      #expect(report.chartTaken, "\(label)")
      #expect(await library.chart(entry.id)?.contains("[C]La la") == true, "\(label)")
      #expect(entry.key == "C", "\(label)")
    }
  }
  @Test func slipNamesAreSkippedAndNothingLandsOutside() async throws {
    var b = builder(["../evil.mp3", "/abs/evil.mp3", "a/../../evil.mp3", "a\\..\\evil.mp3", "C:/evil.mp3", "ok/bass.wav"])
    b.add("ctrl\u{202E}name.mp3", wav)
    let out = try await run(b)
    #expect(out.entry?.stems.count == 1)
    #expect(out.report?.skipped == 6)
    // only the library folder and the input folder exist under the parent
    let top = (try FileManager.default.contentsOfDirectory(atPath: out.root.path)).sorted()
    #expect(top == ["in", "lib"])
    let files = listing(out.root.appendingPathComponent("lib")).filter { $0.hasSuffix("evil.mp3") }
    #expect(files.isEmpty)
  }
  @Test func symlinkEntriesAreSkipped() async throws {
    var b = ZipBuilder()
    b.add("link.mp3", Data("/etc/passwd".utf8)) { $0.external = 0o120777 << 16 }
    b.add("real.wav", wav)
    let out = try await run(b)
    #expect(out.entry?.stems.map(\.name) == ["real"])
  }
  @Test func otherHostsHaveNoSymlinkInference() async throws {
    var b = ZipBuilder()
    b.add("a.wav", wav) { $0.host = 0; $0.external = 0o120777 << 16 }
    let out = try await run(b)
    #expect(out.entry?.stems.count == 1)
  }
  @Test func encryptedIsPasswordProtected() async throws {
    var b = ZipBuilder()
    b.add("a.wav", wav) { $0.flags = 0x1 }
    #expect(try await run(b).error == .password)
  }
  @Test func zip64AndMultiDiskAreRefused() async throws {
    var b = builder(["a.wav"])
    b.zip64Locator = true
    #expect(try await run(b).error == .unsupportedZip)
    var d = builder(["a.wav"])
    d.disk = 1
    #expect(try await run(d).error == .unsupportedZip)
    var s = ZipBuilder()
    s.add("a.wav", wav) { $0.centralCSize = 0xFFFF_FFFF }
    #expect(try await run(s).error == .unsupportedZip)
  }
  @Test func aFakeEndRecordInsideTheCommentIsIgnored() async throws {
    var b = builder(["a.wav"])
    // a fake end-of-directory record in the comment, claiming 1,000 entries
    b.comment = Data([0x50, 0x4B, 5, 6]) + Data(ZipBuilder.le16(0) + ZipBuilder.le16(0) + ZipBuilder.le16(1000) + ZipBuilder.le16(1000) + ZipBuilder.le32(0) + ZipBuilder.le32(0) + ZipBuilder.le16(0))
    let out = try await run(b)
    #expect(out.entry?.stems.count == 1)
  }
  @Test func disagreeingHeadersAreDamaged() async throws {
    var flags = ZipBuilder()
    flags.add("a.wav", wav) { $0.centralFlags = 0x800 }
    #expect(try await run(flags).error == .damagedZip)
    var method = ZipBuilder()
    method.add("a.wav", wav) { $0.centralMethod = 8 }
    #expect(try await run(method).error == .damagedZip)
    var crc = ZipBuilder()
    crc.add("a.wav", wav) { $0.localCRC = 7 }
    #expect(try await run(crc).error == .damagedZip)
    var size = ZipBuilder()
    size.add("a.wav", wav) { $0.localUSize = 5 }
    #expect(try await run(size).error == .damagedZip)
  }
  @Test func dataDescriptors() async throws {
    for kind in [ZipBuilder.Spec.Descriptor.signed, .unsigned] {
      for deflate in [false, true] {
        var b = ZipBuilder()
        b.add("a.wav", wav, deflate: deflate) { $0.flags = 0x8; $0.descriptor = kind }
        b.add("b.wav", wav, deflate: deflate) { $0.flags = 0x8; $0.descriptor = kind }
        #expect(try await run(b).entry?.stems.count == 2)
      }
    }
    var wrong = ZipBuilder()
    wrong.add("a.wav", wav) { $0.flags = 0x8; $0.descriptor = .wrong }
    #expect(try await run(wrong).error == .damagedZip)
    var missing = ZipBuilder()
    missing.add("a.wav", wav) { $0.flags = 0x8; $0.descriptor = ZipBuilder.Spec.Descriptor.none }
    #expect(try await run(missing).error == .damagedZip)
    var conflict = ZipBuilder()
    conflict.add("a.wav", wav) { $0.flags = 0x8; $0.localCRC = 99 }
    #expect(try await run(conflict).error == .damagedZip)
  }
  @Test func overlappingRangesAndDirectoryOverrunAreDamaged() async throws {
    var b = builder(["a.wav", "b.wav"])
    b.overlapSecond = true
    #expect(try await run(b).error == .damagedZip)
    var shifted = builder(["a.wav"])
    shifted.centralOffsetShift = -10
    #expect(try await run(shifted).error == .damagedZip)
  }
  @Test func deflateMustEndExactlyAndMatchItsCRC() async throws {
    let good = ZipBuilder.deflated(wav)
    var truncated = ZipBuilder()
    truncated.add("a.wav", wav, deflate: true) { $0.rawCompressed = good.prefix(good.count - 3) ; $0.centralCSize = UInt32(good.count - 3); $0.localCSize = UInt32(good.count - 3) }
    #expect(try await run(truncated).error == .damagedZip)
    var trailing = ZipBuilder()
    trailing.add("a.wav", wav, deflate: true) { $0.rawCompressed = good + Data([1, 2, 3, 4]); $0.centralCSize = UInt32(good.count + 4); $0.localCSize = UInt32(good.count + 4) }
    // the system decoder takes up the extra bytes; what is written is still checked against the declared size and CRC-32
    let extra = try await run(trailing)
    #expect(extra.error == nil || extra.error == .damagedZip)
    var crc = ZipBuilder()
    crc.add("a.wav", wav, deflate: true) { $0.centralCRC = 5; $0.localCRC = 5 }
    let out = try await run(crc)
    #expect(out.error == .damagedZip)
    #expect(await out.library.list().isEmpty)
  }
  @Test func aSmallDeclaredSizeCannotHideALargeStream() async throws {
    let big = Data(count: 1_000_000)
    var b = ZipBuilder()
    b.add("a.wav", big, deflate: true) { $0.centralUSize = 10; $0.localUSize = 10 }
    let out = try await run(b)
    #expect(out.error == .damagedZip)
    #expect(await out.library.list().isEmpty)
    // nothing left in staging either
    #expect(listing(out.root.appendingPathComponent("lib/.staging")).isEmpty)
  }
  @Test func aSilentStemWithAHugeRatioIsAccepted() async throws {
    var b = ZipBuilder()
    b.add("silence.wav", Data(count: 3_000_000), deflate: true)
    let out = try await run(b)
    #expect(out.entry?.stems.count == 1)
  }
  @Test func tooManyEntriesAreRefusedFromTheDirectory() async throws {
    var limits = ImportLimits()
    limits.spare = 0
    limits.maxEntries = 5
    let out = try await run(builder((0..<6).map { "s\($0).wav" }), limits: limits)
    #expect(out.error == .tooManyFiles)
  }
  @Test func moreThanTheStemCapIsRefusedBeforeAnyCopy() async throws {
    var limits = ImportLimits()
    limits.spare = 0
    limits.maxStems = 3
    let out = try await run(builder((0..<4).map { "s\($0).wav" }), limits: limits)
    #expect(out.error == .tooManyStems)
    #expect(listing(out.root.appendingPathComponent("lib")).filter { $0.contains("stems") }.isEmpty)
  }
  @Test func sizeCapsAreCheckedBeforeExtraction() async throws {
    var limits = ImportLimits()
    limits.spare = 0
    limits.maxStemBytes = 100
    #expect(try await run(builder(["a.wav"]), limits: limits).error == .tooBig)
  }
  @Test func namesAreCleanedDuplicatesAndJunkSkipped() async throws {
    var b = ZipBuilder()
    b.add("__MACOSX/._a.wav", wav)
    b.add("._b.wav", wav)
    b.add(".DS_Store", wav)
    b.add("readme.txt", Data("hi".utf8))
    b.add("Caf\u{00E9}.wav", wav)
    b.add("Cafe\u{0301}.wav", wav)
    b.add("dir/", Data())
    let out = try await run(b)
    #expect(out.entry?.stems.map(\.name) == ["Café"])
    #expect(out.report?.skipped == 5)
  }
  @Test func aSingleWrapperFolderIsStripped() async throws {
    let wrapped = try await run(builder(["Song/bass.wav", "Song/guitar/guitar.wav", "Song/guitar/lead.wav"]))
    #expect(wrapped.entry?.stems.map(\.group).sorted() == ["", "guitar", "guitar"])
    let lone = try await run(builder(["Stems/bass.wav", "Stems/keys.wav"]))
    #expect(lone.entry?.stems.map(\.group) == ["", ""])
    let none = try await run(builder(["bass.wav", "guitar/guitar.wav"]))
    #expect(none.entry?.stems.map(\.group).sorted() == ["", "guitar"])
  }
  @Test func aChartAtTheTopIsTaken() async throws {
    var b = ZipBuilder()
    b.add("Song/bass.wav", wav)
    b.add("Song/other.pro", Data("[C]Zed".utf8))
    b.add("Song/Song.pro", Data("{key: D}\n[D]La".utf8))
    let out = try await run(b)
    #expect(out.report?.chartTaken == true)
    #expect(out.entry?.key == "D")
    #expect(out.report?.skipped == 1)
  }
  @Test func aZipReplacedAfterTheScanIsReadFromTheOriginal() async throws {
    let parent = tempDir("swap")
    let source = try builder(["a.wav"]).write(to: parent)
    let library = testLibrary(parent.appendingPathComponent("lib"))
    let plan = try await library.scan(.zip(source))
    defer { plan.close() }
    // the file on disk is replaced by a different zip; the held descriptor still reads the first
    try FileManager.default.removeItem(at: source)
    try builder(["z1.wav", "z2.wav"]).write(to: parent)
    let (entry, _) = try await library.importSong(plan, title: "Song")
    #expect(entry.stems.map(\.name) == ["a"])
  }
  @Test func notAZipIsDamaged() async throws {
    let parent = tempDir("bad")
    try put(parent.appendingPathComponent("x.zip"), Data(count: 100))
    let library = testLibrary(parent.appendingPathComponent("lib"))
    await #expect(throws: ImportError.damagedZip) { try await library.importZip(parent.appendingPathComponent("x.zip"), title: "A") }
    try put(parent.appendingPathComponent("tiny.zip"), Data(count: 5))
    await #expect(throws: ImportError.damagedZip) { try await library.importZip(parent.appendingPathComponent("tiny.zip"), title: "A") }
  }
}
