import Foundation
import Testing
@testable import WorshipHubTheme

/// contracts/theme-tokens.json: the web's Dark and Light colours (resolved from index.css). Every native token must equal it,
/// and the contrast pairs the web tests (apps/web/test/theme.test.ts, PAIRS) must hold on the same values.
private struct Fixture: Decodable {
  struct Colour: Decodable { let hex: String; let alpha: Double }
  let themes: [String: [String: Colour]]
}

private func fixture() throws -> Fixture {
  let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    .appendingPathComponent("../../../../../../contracts/theme-tokens.json").standardized
  return try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
}

private func hexValue(_ s: String) -> UInt32 { UInt32(s.dropFirst(), radix: 16)! }

/// text, on, minimum: as the web's PAIRS (names are fixture names).
private let pairs: [(String, String, Double)] = [
  ("foreground", "background", 4.5), ("foreground", "card", 4.5), ("foreground", "popover", 4.5),
  ("foreground", "secondary", 4.5), ("foreground", "sidebar", 4.5),
  ("muted-foreground", "background", 4.5), ("muted-foreground", "card", 4.5), ("muted-foreground", "secondary", 4.5),
  ("highlight", "background", 4.5), ("highlight", "card", 4.5),
  ("ring", "background", 3), ("ring", "card", 3),
  ("brand-foreground", "brand", 4.5),
  ("destructive", "background", 4.5), ("destructive-foreground", "destructive", 4.5),
  ("accent-2", "background", 3),
  ("success", "background", 4.5), ("success", "card", 4.5),
  ("warning", "background", 4.5), ("warning", "card", 4.5),
  ("destructive", "card", 4.5), ("highlight", "secondary", 4.5),
  ("primary-foreground", "primary", 4.5), ("sidebar-primary-foreground", "sidebar-primary", 4.5),
  ("solo-foreground", "solo", 4.5),
  ("paper-foreground", "paper", 4.5), ("paper-muted", "paper", 4.5), ("paper-muted", "paper-hover", 4.5),
  ("night-foreground", "night", 4.5), ("night-muted", "night", 4.5), ("night-chord", "night", 4.5),
  // native only: the Mute button's off state (accent fill)
  ("muted-foreground", "accent", 4.5),
]

@Suite struct ThemeTokenTests {
  @Test func everyTokenIsInTheFixtureAndTheOtherWayRound() throws {
    let f = try fixture()
    for (name, scheme) in [("dark", ThemeScheme.dark), ("light", .light)] {
      let web = try #require(f.themes[name])
      let native = Palette.values(scheme)
      #expect(Set(web.keys) == Set(Token.allCases.map(\.rawValue)), "\(name): same token names")
      for token in Token.allCases {
        let w = try #require(web[token.rawValue], "\(name) \(token.rawValue) missing in the fixture")
        let n = try #require(native[token], "\(name) \(token.rawValue) missing in Palette")
        #expect(n.hex == hexValue(w.hex), "\(name) \(token.rawValue): \(n.hex) vs \(w.hex)")
        #expect(n.alpha == w.alpha, "\(name) \(token.rawValue) alpha")
      }
    }
  }

  @Test func contrastPairsHoldInBothThemes() throws {
    for scheme in [ThemeScheme.dark, .light] {
      let colours = Palette.values(scheme)
      for (text, on, minimum) in pairs {
        let a = try #require(Token(rawValue: text).flatMap { colours[$0] }, "\(text)")
        let b = try #require(Token(rawValue: on).flatMap { colours[$0] }, "\(on)")
        let ratio = Contrast.ratio(a, b)
        #expect(ratio >= minimum, "\(scheme) \(text) on \(on): \(ratio) < \(minimum)")
      }
    }
  }

  @Test func pageColourMatchesWhatTheWebExpects() {
    #expect(Contrast.ratio(Palette.dark[.background]!, RGBA(0x09162C)) < 1.05)
    #expect(Contrast.ratio(Palette.light[.background]!, RGBA(0xFBF3E6)) < 1.05)
  }

  @Test func goldIsNotTextOnTheLightPage() {
    #expect(Contrast.ratio(Palette.light[.brand]!, Palette.light[.background]!) < 3)
  }

  @Test func contrastMathMatchesWebOnKnownValues() {
    #expect(abs(Contrast.ratio(RGBA(0x000000), RGBA(0xFFFFFF)) - 21) < 0.001)
    #expect(abs(Contrast.ratio(RGBA(0x777777), RGBA(0xFFFFFF)) - 4.48) < 0.01)
  }

  @Test func modeNamesOrderAndDefault() {
    #expect(ThemeMode.allCases.map(\.label) == ["Dark", "Light", "System"])
    #expect(ThemeMode.default == .dark)
    #expect(ThemeMode.parse(nil) == .dark)
    #expect(ThemeMode.parse("nonsense") == .dark)
    #expect(ThemeMode.parse("light") == .light)
    #expect(ThemeMode.parse("system") == .system)
    #expect(ThemeMode.dark.resolve(systemIsDark: false) == .dark)
    #expect(ThemeMode.light.resolve(systemIsDark: true) == .light)
    #expect(ThemeMode.system.resolve(systemIsDark: true) == .dark)
    #expect(ThemeMode.system.resolve(systemIsDark: false) == .light)
  }

  @Test func launchBackgroundMatchesThePage() throws {
    let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
      .appendingPathComponent("../../../../WorshipHub/Assets.xcassets/LaunchBackground.colorset/Contents.json").standardized
    let text = try String(contentsOf: dir, encoding: .utf8).lowercased()
    for scheme in [ThemeScheme.dark, .light] {
      let hex = String(format: "0x%02x", Int(Palette.values(scheme)[.background]!.hex >> 16))
      #expect(text.contains(hex), "\(scheme) launch colour red byte \(hex)")
    }
  }

  @Test func handPathReadsAndHasTheWebsBounds() {
    let commands = SVGPathData.parse(LogoGeometry.hand)
    #expect(commands.count == 69)  // one move and 68 curves
    guard case .move = commands.first else { Issue.record("starts with a move"); return }
    let (minX, minY, maxX, maxY) = SVGPathData.pointBounds(commands)
    #expect(abs(minX - 19.357) < 0.5 && abs(minY - 61.816) < 0.5 && abs(maxX - 206.545) < 0.5 && abs(maxY - 441.023) < 0.5)
  }

  @Test func otherShapesRead() {
    #expect(SVGPathData.parse(LogoGeometry.star).count == 9)  // move, 7 lines, close
    #expect(SVGPathData.parse(LogoGeometry.arch).count == 3)
    for r in LogoGeometry.ripples { #expect(SVGPathData.parse(r.d).count == 2) }
    #expect(SVGPathData.parse("M10-5L-3,4Z") == [.move(x: 10, y: -5), .line(x: -3, y: 4), .close])
  }
}
