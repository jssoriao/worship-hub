import SwiftUI
import UIKit
import WorshipHubTheme

/// The app's colours: the web's Dark and Light themes (`contracts/theme-tokens.json`, values in `Palette`). This file and the
/// rest of `Theme/` are the only place that turns a token into a colour: a screen writes `Theme.mutedForeground`, never a raw
/// colour or a system style such as `.secondary` or `.red`. Each colour follows the window's light or dark setting, which
/// `ThemeSetting` sets from Appearance (Dark, Light, System).
enum Theme {
  static func ui(_ token: Token) -> UIColor {
    UIColor { traits in
      let c = (traits.userInterfaceStyle == .light ? Palette.light : Palette.dark)[token]!
      return UIColor(red: c.red, green: c.green, blue: c.blue, alpha: c.alpha)
    }
  }
  static func color(_ token: Token) -> Color { Color(ui(token)) }

  // the page and its surfaces
  static var background: Color { color(.background) }
  static var pageTop: Color { color(.pageTop) }
  static var card: Color { color(.card) }
  static var secondary: Color { color(.secondary) }
  static var accent: Color { color(.accent) }
  static var glass: Color { color(.glass) }
  static var glassShine: Color { color(.glassShine) }
  static var glassEdge: Color { color(.glassEdge) }
  static var border: Color { color(.border) }
  static var input: Color { color(.input) }
  static var scrim: Color { color(.scrim) }
  static var track: Color { color(.track) }
  // text
  static var foreground: Color { color(.foreground) }
  static var mutedForeground: Color { color(.mutedForeground) }
  /// The brand colour as readable text, a mark or a ring (gold in Dark, copper in Light).
  static var highlight: Color { color(.highlight) }
  // the brand
  static var brand: Color { color(.brand) }
  static var brand2: Color { color(.brand2) }
  static var brandForeground: Color { color(.brandForeground) }
  // states
  static var destructive: Color { color(.destructive) }
  static var destructiveForeground: Color { color(.destructiveForeground) }
  static var success: Color { color(.success) }
  static var warning: Color { color(.warning) }
  static var solo: Color { color(.solo) }
  static var soloForeground: Color { color(.soloForeground) }
  // the logo mark (not text, never a church's colours)
  static var markTop: Color { color(.markTop) }
  static var markBottom: Color { color(.markBottom) }
  static var markStar: Color { color(.markStar) }
  static var markGlow: Color { color(.markGlow) }

  /// The main action's fill.
  static var brandGradient: LinearGradient { LinearGradient(colors: [brand, brand2], startPoint: .topLeading, endPoint: .bottomTrailing) }

  /// Navigation bar titles are drawn by UIKit: give them the page's text colour.
  @MainActor static func styleBars() {
    let title: [NSAttributedString.Key: Any] = [.foregroundColor: ui(.foreground)]
    let bar = UINavigationBar.appearance()
    bar.titleTextAttributes = title
    // the large title is a church's name, which can be long: smaller than iOS's 34 pt so it fits
    var large = title
    large[.font] = UIFont.systemFont(ofSize: 23, weight: .bold)
    bar.largeTitleTextAttributes = large
  }
}

/// The main action: the brand gradient with the brand's text colour, as on the web. One per screen.
struct PrimaryButtonStyle: ButtonStyle {
  @Environment(\.isEnabled) private var enabled
  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .font(.body.weight(.semibold))
      .foregroundStyle(Theme.brandForeground)
      .padding(.horizontal, 24)
      .frame(maxWidth: .infinity, minHeight: 50)
      .background(Theme.brandGradient, in: .capsule)
      .opacity(enabled ? (configuration.isPressed ? 0.85 : 1) : 0.4)
  }
}
extension ButtonStyle where Self == PrimaryButtonStyle {
  static var primary: PrimaryButtonStyle { PrimaryButtonStyle() }
}

extension View {
  /// A list on the page: no system grouped background, rows as glass cards. Put `themedRow()` on each row's content.
  func appList() -> some View {
    scrollContentBackground(.hidden).background { AppBackground() }
  }
  /// A page list of titled groups (Storage, Services): more room between groups.
  func groupedAppList() -> some View { appList().listSectionSpacing(28) }
  /// A form inside a sheet: no system grouped background, so the sheet's glass shows. Put `themedRow()` on each section.
  func sheetForm() -> some View {
    scrollContentBackground(.hidden)
  }
  /// A list inside a sheet: transparent, so the sheet's glass shows.
  func sheetList() -> some View {
    listStyle(.plain).scrollContentBackground(.hidden)
  }
  /// A list of titled groups inside a sheet (cards on the sheet's glass), e.g. a song's About.
  func sheetGroupedList() -> some View {
    listStyle(.insetGrouped).scrollContentBackground(.hidden).listSectionSpacing(24)
  }
  /// A list row on a solid card (clearly apart from the page) with a visible separator.
  func themedRow() -> some View {
    listRowBackground(Theme.card).listRowSeparatorTint(Theme.border)
  }
  /// A problem message in the destructive colour.
  func problemText() -> some View { foregroundStyle(Theme.destructive) }
}

/// A list section's title, as iOS draws them: small, uppercase, muted, so it never reads as a row. An icon and a value (a size) are optional.
struct ListHeader: View {
  let title: String
  var systemImage: String? = nil
  var value: String? = nil
  var body: some View {
    HStack(spacing: 6) {
      if let systemImage { Image(systemName: systemImage) }
      Text(title)
      Spacer()
      if let value { Text(value).monospacedDigit() }
    }
    .font(.footnote.weight(.semibold))
    .foregroundStyle(Theme.mutedForeground)
    .textCase(.uppercase)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isHeader)
  }
}
