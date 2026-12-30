import Foundation

/// WCAG contrast, the same maths as `apps/web/src/shared/theme.ts`.
public enum Contrast {
  public static func luminance(_ c: RGBA) -> Double {
    func lin(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
    return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
  }

  /// `(L1 + 0.05) / (L2 + 0.05)`, lighter over darker, on opaque colours.
  public static func ratio(_ a: RGBA, _ b: RGBA) -> Double {
    let la = luminance(a)
    let lb = luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
  }
}
