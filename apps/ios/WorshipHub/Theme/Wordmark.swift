import SwiftUI

/// "Worship Hub" in the serif of the web's wordmark (Cormorant Bold, SIL OFL 1.1, listed in THIRD_PARTY_NOTICES.md). This is the
/// only place the font is used.
struct Wordmark: View {
  var size: CGFloat = 36
  var body: some View {
    Text("Worship Hub")
      .font(.custom("Cormorant-Bold", size: size, relativeTo: .largeTitle))
      .foregroundStyle(Theme.foreground)
      .accessibilityAddTraits(.isHeader)
  }
}

/// The mark above the wordmark, as at the web's sign-in.
struct BrandHeader: View {
  var markSize: CGFloat = 88
  var body: some View {
    VStack(spacing: 8) {
      LogoMark().frame(width: markSize, height: markSize * 530 / 512)
      Wordmark()
    }
    .accessibilityElement(children: .combine)
  }
}
