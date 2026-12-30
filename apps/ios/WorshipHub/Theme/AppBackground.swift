import SwiftUI
import WorshipHubTheme

/// The page: the background with soft glows of the brand colours (the web's `bg-app`), in either theme.
struct AppBackground: View {
  @Environment(\.colorScheme) private var scheme
  var body: some View {
    let glows = Palette.glows(scheme == .light ? .light : .dark)
    ZStack {
      Theme.background
      LinearGradient(colors: [Theme.pageTop, Theme.background], startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.6))
      glow(Theme.brand, share: glows[0], center: .topLeading, radius: 520)
      glow(Theme.brand2, share: glows[1], center: .topTrailing, radius: 460)
      glow(Theme.color(.accent2), share: glows[2], center: .bottom, radius: 520)
    }
    .ignoresSafeArea()
  }
  private func glow(_ colour: Color, share: Double, center: UnitPoint, radius: CGFloat) -> some View {
    RadialGradient(colors: [colour.opacity(share), .clear], center: center, startRadius: 0, endRadius: radius)
  }
}

/// A sheet's background: the system blur with the theme's glass over it (iOS keeps its glass bars and sheets).
struct SheetBackground: View {
  var body: some View {
    ZStack {
      Rectangle().fill(.regularMaterial)
      Theme.glass
    }
  }
}
