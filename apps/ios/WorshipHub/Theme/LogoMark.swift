import SwiftUI
import WorshipHubTheme

/// The app's mark: two raised hands around a four-point star, the arch between them, and soft ripples under it. The same
/// shapes as the web's `LogoMark` (`LogoGeometry`), in the mark colours of the current theme (never a church's colours).
struct LogoMark: View {
  var body: some View {
    Canvas { context, size in
      let box = LogoGeometry.viewBox
      let scale = min(size.width / box.width, size.height / box.height)
      let dx = (size.width - box.width * scale) / 2
      let dy = (size.height - box.height * scale) / 2
      func point(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: dx + (x - box.x) * scale, y: dy + (y - box.y) * scale) }
      func path(_ d: String, mirrored: Bool = false) -> Path {
        var p = Path()
        func pt(_ x: Double, _ y: Double) -> CGPoint { point(mirrored ? 512 - x : x, y) }
        for c in SVGPathData.parse(d) {
          switch c {
          case .move(let x, let y): p.move(to: pt(x, y))
          case .line(let x, let y): p.addLine(to: pt(x, y))
          case .cubic(let x1, let y1, let x2, let y2, let x, let y): p.addCurve(to: pt(x, y), control1: pt(x1, y1), control2: pt(x2, y2))
          case .quad(let x1, let y1, let x, let y): p.addQuadCurve(to: pt(x, y), control: pt(x1, y1))
          case .close: p.closeSubpath()
          }
        }
        return p
      }
      let g = LogoGeometry.gradientY
      let gradient = GraphicsContext.Shading.linearGradient(
        Gradient(colors: [Theme.markTop, Theme.markBottom]), startPoint: point(256, g.from), endPoint: point(256, g.to))
      // glow behind the star
      let c = LogoGeometry.glowCenter
      let glow = GraphicsContext.Shading.radialGradient(
        Gradient(stops: [
          .init(color: Theme.markGlow, location: 0),
          .init(color: Theme.markTop.opacity(0.35), location: 0.8),
          .init(color: Theme.markTop.opacity(0), location: 1),
        ]),
        center: point(c.x, c.y), startRadius: 0, endRadius: LogoGeometry.glowRadius * scale)
      let r = LogoGeometry.glowRadius * scale
      context.fill(Path(ellipseIn: CGRect(x: point(c.x, c.y).x - r, y: point(c.x, c.y).y - r, width: 2 * r, height: 2 * r)), with: glow)
      // hands, arch, ripples
      context.fill(path(LogoGeometry.hand), with: gradient)
      context.fill(path(LogoGeometry.hand, mirrored: true), with: gradient)
      context.stroke(path(LogoGeometry.arch), with: gradient, style: StrokeStyle(lineWidth: 24 * scale, lineCap: .round, lineJoin: .round))
      for ripple in LogoGeometry.ripples {
        context.opacity = ripple.opacity
        context.stroke(path(ripple.d), with: gradient, style: StrokeStyle(lineWidth: 6 * scale, lineCap: .round))
      }
      context.opacity = 1
      context.fill(path(LogoGeometry.star), with: .color(Theme.markStar))
    }
    .aspectRatio(LogoGeometry.viewBox.width / LogoGeometry.viewBox.height, contentMode: .fit)
    .accessibilityHidden(true)
  }
}
