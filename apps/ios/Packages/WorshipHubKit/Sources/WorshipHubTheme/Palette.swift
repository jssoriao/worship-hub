// Every colour of the web's two themes the app can use, as plain sRGB values: no UI import, so tests run on macOS.
// The values are copied from contracts/theme-tokens.json (the web's index.css, resolved); ThemeTokenTests compares them.
// Do not edit by hand: change the fixture first.

/// One colour: sRGB bytes `0xRRGGBB` and an opacity 0...1.
public struct RGBA: Equatable, Sendable {
  public let hex: UInt32
  public let alpha: Double
  public init(_ hex: UInt32, _ alpha: Double = 1) {
    self.hex = hex
    self.alpha = alpha
  }
  public var red: Double { Double((hex >> 16) & 0xFF) / 255 }
  public var green: Double { Double((hex >> 8) & 0xFF) / 255 }
  public var blue: Double { Double(hex & 0xFF) / 255 }
}

/// The name of a token. The raw value is its name in the fixture (and in the web's index.css).
public enum Token: String, CaseIterable, Sendable {
  case paper = "paper"
  case paperForeground = "paper-foreground"
  case paperMuted = "paper-muted"
  case paperLine = "paper-line"
  case paperHover = "paper-hover"
  case night = "night"
  case nightForeground = "night-foreground"
  case nightMuted = "night-muted"
  case nightLine = "night-line"
  case nightHover = "night-hover"
  case solo = "solo"
  case soloForeground = "solo-foreground"
  case cardForeground = "card-foreground"
  case popoverForeground = "popover-foreground"
  case primary = "primary"
  case primaryForeground = "primary-foreground"
  case secondaryForeground = "secondary-foreground"
  case sidebarForeground = "sidebar-foreground"
  case sidebarPrimary = "sidebar-primary"
  case sidebarPrimaryForeground = "sidebar-primary-foreground"
  case sidebarAccentForeground = "sidebar-accent-foreground"
  case sidebarRing = "sidebar-ring"
  case brand = "brand"
  case brand2 = "brand-2"
  case brandForeground = "brand-foreground"
  case accent2 = "accent-2"
  case background = "background"
  case foreground = "foreground"
  case card = "card"
  case popover = "popover"
  case secondary = "secondary"
  case muted = "muted"
  case mutedForeground = "muted-foreground"
  case accent = "accent"
  case accentForeground = "accent-foreground"
  case destructive = "destructive"
  case destructiveForeground = "destructive-foreground"
  case success = "success"
  case warning = "warning"
  case border = "border"
  case input = "input"
  case ring = "ring"
  case highlight = "highlight"
  case markTop = "mark-top"
  case markBottom = "mark-bottom"
  case markStar = "mark-star"
  case markGlow = "mark-glow"
  case sidebar = "sidebar"
  case sidebarAccent = "sidebar-accent"
  case sidebarBorder = "sidebar-border"
  case glass = "glass"
  case glassShine = "glass-shine"
  case glassEdge = "glass-edge"
  case glassShadow = "glass-shadow"
  case track = "track"
  case thumb = "thumb"
  case thumbEdge = "thumb-edge"
  case scrim = "scrim"
  case pageTop = "page-top"
  case nightChord = "night-chord"
}

public enum Palette {
  public static func values(_ scheme: ThemeScheme) -> [Token: RGBA] { scheme == .dark ? dark : light }

  public static let dark: [Token: RGBA] = [
    .paper: RGBA(0xFFFAF1),
    .paperForeground: RGBA(0x281910),
    .paperMuted: RGBA(0x6B4F3A),
    .paperLine: RGBA(0xE3D3B8),
    .paperHover: RGBA(0xF3E4CC),
    .night: RGBA(0x0F2038),
    .nightForeground: RGBA(0xFBF0DC),
    .nightMuted: RGBA(0xB9C2D3),
    .nightLine: RGBA(0x2C4466),
    .nightHover: RGBA(0x1A355C),
    .solo: RGBA(0xF5B942),
    .soloForeground: RGBA(0x281910),
    .cardForeground: RGBA(0xFBF0DC),
    .popoverForeground: RGBA(0xFBF0DC),
    .primary: RGBA(0xF1B070),
    .primaryForeground: RGBA(0x0A162C),
    .secondaryForeground: RGBA(0xFBF0DC),
    .sidebarForeground: RGBA(0xFBF0DC),
    .sidebarPrimary: RGBA(0xF1B070),
    .sidebarPrimaryForeground: RGBA(0x0A162C),
    .sidebarAccentForeground: RGBA(0xFBF0DC),
    .sidebarRing: RGBA(0xF1B070),
    .brand: RGBA(0xF1B070),
    .brand2: RGBA(0xB06E4F),
    .brandForeground: RGBA(0x0A162C),
    .accent2: RGBA(0x508FAC),
    .background: RGBA(0x09162C),
    .foreground: RGBA(0xFBF0DC),
    .card: RGBA(0x152A4C),
    .popover: RGBA(0x152A4C),
    .secondary: RGBA(0x1C345C),
    .muted: RGBA(0x1C345C),
    .mutedForeground: RGBA(0xB8C2D3),
    .accent: RGBA(0x49406A),
    .accentForeground: RGBA(0xFBF0DC),
    .destructive: RGBA(0xFF8A7A),
    .destructiveForeground: RGBA(0x2A0D09),
    .success: RGBA(0x7DDBA3),
    .warning: RGBA(0xF5C15A),
    .border: RGBA(0xFBF0DC, 0.12),
    .input: RGBA(0xFBF0DC, 0.18),
    .ring: RGBA(0xF1B070),
    .highlight: RGBA(0xF8D08E),
    .markTop: RGBA(0xF8D08E),
    .markBottom: RGBA(0xCF8A52),
    .markStar: RGBA(0xFFF3C8),
    .markGlow: RGBA(0xFFF3C8),
    .sidebar: RGBA(0x08111F),
    .sidebarAccent: RGBA(0xFBF0DC, 0.08),
    .sidebarBorder: RGBA(0xFBF0DC, 0.09),
    .glass: RGBA(0x142643, 0.6),
    .glassShine: RGBA(0xFBF0DC, 0.07),
    .glassEdge: RGBA(0xFBF0DC, 0.11),
    .glassShadow: RGBA(0x00010B, 0.5),
    .track: RGBA(0xFBF0DC, 0.2),
    .thumb: RGBA(0xFBF0DC),
    .thumbEdge: RGBA(0x01030C, 0.5),
    .scrim: RGBA(0x01030C, 0.65),
    .pageTop: RGBA(0x0E2140),
    .nightChord: RGBA(0xF8D08E),
  ]
  public static let light: [Token: RGBA] = [
    .paper: RGBA(0xFFFAF1),
    .paperForeground: RGBA(0x281910),
    .paperMuted: RGBA(0x6B4F3A),
    .paperLine: RGBA(0xE3D3B8),
    .paperHover: RGBA(0xF3E4CC),
    .night: RGBA(0x0F2038),
    .nightForeground: RGBA(0xFBF0DC),
    .nightMuted: RGBA(0xB9C2D3),
    .nightLine: RGBA(0x2C4466),
    .nightHover: RGBA(0x1A355C),
    .solo: RGBA(0xF5B942),
    .soloForeground: RGBA(0x281910),
    .cardForeground: RGBA(0x281910),
    .popoverForeground: RGBA(0x281910),
    .primary: RGBA(0xF1B070),
    .primaryForeground: RGBA(0x0A162C),
    .secondaryForeground: RGBA(0x281910),
    .sidebarForeground: RGBA(0x281910),
    .sidebarPrimary: RGBA(0xF1B070),
    .sidebarPrimaryForeground: RGBA(0x0A162C),
    .sidebarAccentForeground: RGBA(0x281910),
    .sidebarRing: RGBA(0x9A5A2A),
    .brand: RGBA(0xF1B070),
    .brand2: RGBA(0xB06E4F),
    .brandForeground: RGBA(0x0A162C),
    .accent2: RGBA(0x2C6482),
    .background: RGBA(0xFBF3E6),
    .foreground: RGBA(0x281910),
    .card: RGBA(0xFDFAF5),
    .popover: RGBA(0xFDFAF5),
    .secondary: RGBA(0xF3E4CC),
    .muted: RGBA(0xF3E4CC),
    .mutedForeground: RGBA(0x655335),
    .accent: RGBA(0xF8E1C3),
    .accentForeground: RGBA(0x281910),
    .destructive: RGBA(0xB42318),
    .destructiveForeground: RGBA(0xFFFFFF),
    .success: RGBA(0x17653F),
    .warning: RGBA(0x84560A),
    .border: RGBA(0x281910, 0.14),
    .input: RGBA(0x281910, 0.24),
    .ring: RGBA(0x9A5A2A),
    .highlight: RGBA(0x8A4A22),
    .markTop: RGBA(0xD79A52),
    .markBottom: RGBA(0x8F4F1E),
    .markStar: RGBA(0xB9741F),
    .markGlow: RGBA(0xF0C47A),
    .sidebar: RGBA(0xF5E8D2),
    .sidebarAccent: RGBA(0x281910, 0.07),
    .sidebarBorder: RGBA(0x281910, 0.12),
    .glass: RGBA(0xFEFBF7, 0.72),
    .glassShine: RGBA(0xFFFFFF, 0.5),
    .glassEdge: RGBA(0x281910, 0.14),
    .glassShadow: RGBA(0x59441F, 0.18),
    .track: RGBA(0x281910, 0.2),
    .thumb: RGBA(0xFDFAF5),
    .thumbEdge: RGBA(0x281910, 0.45),
    .scrim: RGBA(0x2C1F09, 0.45),
    .pageTop: RGBA(0xFEFBF8),
    .nightChord: RGBA(0xF8D08E),
  ]

  /// The page glows (shares of brand, brand-2 and accent-2 over the page), as in the web.
  public static func glows(_ scheme: ThemeScheme) -> [Double] { scheme == .dark ? [0.13, 0.14, 0.12] : [0.35, 0.2, 0.12] }
}
