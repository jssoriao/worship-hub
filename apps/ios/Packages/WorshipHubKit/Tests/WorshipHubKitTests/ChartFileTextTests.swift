import Foundation
import Testing
@testable import WorshipHubKit
@Suite struct ChartTextRules {
  @Test func decodesByTheOneRule() throws {
    #expect(try ChartFileText.validate(Data("[G]La".utf8)) == "[G]La")
    var utf16 = Data([0xFF, 0xFE])
    utf16 += "[A]Hi".data(using: .utf16LittleEndian)!
    #expect(try ChartFileText.validate(utf16) == "[A]Hi")
    #expect(try ChartFileText.validate(Data([0x63, 0xE9])) == "cé")
    #expect(try ChartFileText.validate(Data("a\u{202E}b\u{0007}c\td".utf8)) == "abc\td")
  }
  @Test func refusesWhatIsNotAChart() {
    #expect(throws: ImportError.notTextChart) { try ChartFileText.validate(Data([0x25, 0x50, 0x44, 0x46, 0x00, 0x01])) }
    #expect(throws: ImportError.notTextChart) { try ChartFileText.validate(Data("   \n ".utf8)) }
    #expect(throws: ImportError.notTextChart) { try ChartFileText.validate(Data()) }
  }
  @Test func capsBytesBeforeDecoding() throws {
    #expect(try ChartFileText.validate(Data(repeating: 0x61, count: 512 * 1024)).count == 512 * 1024)
    #expect(throws: ImportError.notTextChart) { try ChartFileText.validate(Data(repeating: 0x61, count: 512 * 1024 + 1)) }
  }
  @Test func extensionsAndKey() {
    #expect(ChartFileText.isChartFile("a.PRO") && ChartFileText.isChartFile("a.crd") && !ChartFileText.isChartFile("a.txt"))
    #expect(ChartFileText.isChartFile("a.txt", picked: true) && !ChartFileText.isChartFile("a.pdf", picked: true))
    #expect(ChartFileText.key(of: "{title: X}\n{key: Bb}\n[Bb]x") == "Bb")
    #expect(ChartFileText.key(of: "no key") == nil)
  }
  @Test func displayNames() {
    #expect(DisplayName.clean("a\u{200B}b\u{202E}c") == "abc")
    #expect(DisplayName.clean("  a \n\t b  ") == "a b")
    #expect(DisplayName.clean(String(repeating: "a", count: 120)).count == 100)
    // the byte cap is the smaller one for emoji (4 bytes each)
    #expect(DisplayName.clean(String(repeating: "🎵", count: 120)).utf8.count <= 255)
    #expect(DisplayName.clean("") == "" && DisplayName.clean("", fallback: "Untitled") == "Untitled")
    #expect(DisplayName.clean("\u{200B}\u{0007}", fallback: "Stem 1") == "Stem 1")
    #expect(DisplayName.clean("Cafe\u{0301}") == "Caf\u{00E9}")
    #expect(DisplayName.clean(String(repeating: "é", count: 200)).utf8.count <= 255)
  }
}
@Suite struct OpenIn {
  private func fixture() throws -> (inbox: URL, incoming: URL, other: URL) {
    let base = tempDir("openin").resolvingSymlinksInPath()
    let inbox = base.appendingPathComponent("Documents/Inbox"), incoming = base.appendingPathComponent("Support/device-library/.incoming"), other = base.appendingPathComponent("Documents")
    for d in [inbox, incoming, other] { try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true) }
    return (inbox, incoming, other)
  }
  @Test func onlyOurOwnCopiesAreDeleted() throws {
    let f = try fixture()
    func zip(_ dir: URL, _ name: String = "a.zip") throws -> URL { let u = dir.appendingPathComponent(name); try Data(count: 4).write(to: u); return u }
    let inbox = try zip(f.inbox), incoming = try zip(f.incoming), docs = try zip(f.other)
    #expect(OpenInPolicy.evaluate(inbox, inboxRoot: f.inbox, incomingRoot: f.incoming)?.cleanup == inbox.resolvingSymlinksInPath())
    #expect(OpenInPolicy.evaluate(incoming, inboxRoot: f.inbox, incomingRoot: f.incoming)?.cleanup != nil)
    let kept = OpenInPolicy.evaluate(docs, inboxRoot: f.inbox, incomingRoot: f.incoming)
    #expect(kept != nil && kept?.cleanup == nil)
    for place in [FileManager.default.temporaryDirectory.appendingPathComponent("wh-\(UUID().uuidString)"), f.other.deletingLastPathComponent().appendingPathComponent("Support/device-library"), f.other.deletingLastPathComponent().appendingPathComponent("Caches")] {
      try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
      #expect(OpenInPolicy.evaluate(try zip(place), inboxRoot: f.inbox, incomingRoot: f.incoming)?.cleanup == nil)
    }
  }
  @Test func siblingPrefixesLinksAndOtherThingsAreNotDeleted() throws {
    let f = try fixture()
    let evil = f.inbox.deletingLastPathComponent().appendingPathComponent("Inbox-evil")
    try FileManager.default.createDirectory(at: evil, withIntermediateDirectories: true)
    try Data(count: 4).write(to: evil.appendingPathComponent("a.zip"))
    #expect(OpenInPolicy.evaluate(evil.appendingPathComponent("a.zip"), inboxRoot: f.inbox, incomingRoot: f.incoming)?.cleanup == nil)
    // a link inside Inbox to a zip elsewhere is refused
    let target = f.other.appendingPathComponent("t.zip")
    try Data(count: 4).write(to: target)
    let link = f.inbox.appendingPathComponent("l.zip")
    try FileManager.default.createSymbolicLink(at: link, withDestinationURL: target)
    #expect(OpenInPolicy.evaluate(link, inboxRoot: f.inbox, incomingRoot: f.incoming) == nil)
    // `..` that leaves the Inbox is resolved before the check
    let dotted = f.inbox.appendingPathComponent("../t.zip")
    let decision = OpenInPolicy.evaluate(dotted, inboxRoot: f.inbox, incomingRoot: f.incoming)
    #expect(decision?.cleanup == nil)
    // a directory, a non-zip, a web address
    try FileManager.default.createDirectory(at: f.inbox.appendingPathComponent("d.zip"), withIntermediateDirectories: true)
    #expect(OpenInPolicy.evaluate(f.inbox.appendingPathComponent("d.zip"), inboxRoot: f.inbox, incomingRoot: f.incoming) == nil)
    try Data(count: 4).write(to: f.inbox.appendingPathComponent("a.pdf"))
    #expect(OpenInPolicy.evaluate(f.inbox.appendingPathComponent("a.pdf"), inboxRoot: f.inbox, incomingRoot: f.incoming) == nil)
    #expect(OpenInPolicy.evaluate(URL(string: "https://example.com/a.zip")!, inboxRoot: f.inbox, incomingRoot: f.incoming) == nil)
    try Data(count: 4).write(to: f.inbox.appendingPathComponent("UP.ZIP"))
    #expect(OpenInPolicy.evaluate(f.inbox.appendingPathComponent("UP.ZIP"), inboxRoot: f.inbox, incomingRoot: f.incoming) != nil)
  }
}
