import SwiftUI

/// Email, then the 6-digit code it receives, in the middle of the screen. Invite only: there is no sign-up.
struct SignInView: View {
  @Environment(AppModel.self) private var model
  @State private var email = ""
  @State private var code = ""
  @State private var codeSent = false
  @State private var busy = false
  @FocusState private var focused: Field?

  private enum Field { case email, code }
  private static let codeLength = 6
  /// the code's keyboard: the number pad on iPhone; the normal keyboard on iPad, where iPadOS 27.2 aborts the app when the number
  /// keyboard comes up for this field (a keyboard layout exception in the system's keyboard window)
  private static var codeKeyboard: UIKeyboardType { UIDevice.current.userInterfaceIdiom == .pad ? .default : .numberPad }

  var body: some View {
    ScrollView {
      VStack(spacing: 20) {
        VStack(spacing: 6) {
          BrandHeader()
          Text(codeSent ? "If \(email) is on a team list, a code is on its way. It works once and expires in 10 minutes." : "Sign in with the email address your team list has for you.")
            .font(.subheadline)
            .foregroundStyle(Theme.mutedForeground)
            .multilineTextAlignment(.center)
        }
        if codeSent {
          field {
            TextField("6-digit code", text: $code, prompt: Text("6-digit code").foregroundStyle(Theme.mutedForeground))
              .textContentType(.oneTimeCode)
              .keyboardType(Self.codeKeyboard)
              .multilineTextAlignment(.center)
              .font(.title2.monospacedDigit())
              .focused($focused, equals: .code)
              .onChange(of: code) { _, typed in code = String(typed.filter(\.isNumber).prefix(Self.codeLength)) }
              // the keyboard's Go signs in (on iPad the normal keyboard has one)
              .submitLabel(.go)
              .onSubmit { if code.count == Self.codeLength { Task { await signIn() } } }
          }
          Button { Task { await signIn() } } label: { label("Sign In") }
            .buttonStyle(.primary)
            .disabled(busy || code.count != Self.codeLength)
          HStack {
            Button("Send a New Code") { Task { await send() } }.disabled(busy)
            Spacer()
            Button("Use a Different Email") {
              codeSent = false
              code = ""
              model.problem = nil
              focused = .email
            }
          }
          .font(.subheadline)
        } else {
          field {
            TextField("Email", text: $email, prompt: Text("Email").foregroundStyle(Theme.mutedForeground))
              .textContentType(.emailAddress)
              .keyboardType(.emailAddress)
              .textInputAutocapitalization(.never)
              .autocorrectionDisabled()
              .submitLabel(.send)
              .focused($focused, equals: .email)
              .onSubmit { Task { await send() } }
          }
          Button { Task { await send() } } label: { label("Email Me a Code") }
            .buttonStyle(.primary)
            .disabled(busy || email.trimmingCharacters(in: .whitespaces).isEmpty)
        }
        if let problem = model.problem {
          Label(problem, systemImage: "exclamationmark.triangle")
            .font(.subheadline)
            .problemText()
            .multilineTextAlignment(.center)
        }
      }
      .frame(maxWidth: 420)
      .padding(24)
      .frame(maxWidth: .infinity)
      // the middle of the screen, and above the keyboard when it shows
      .containerRelativeFrame(.vertical, alignment: .center)
    }
    .scrollBounceBehavior(.basedOnSize)
  }

  private func field<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
    content()
      .padding(.horizontal, 16)
      .frame(minHeight: 50)
      .background(Theme.secondary, in: .rect(cornerRadius: 14))
      .overlay { RoundedRectangle(cornerRadius: 14).stroke(Theme.glassEdge) }
  }

  private func label(_ text: String) -> some View {
    ZStack {
      Text(text).opacity(busy ? 0 : 1)
      if busy { ProgressView().tint(Theme.brandForeground) }
    }
    .frame(maxWidth: .infinity, minHeight: 34)
  }

  private func send() async {
    busy = true
    defer { busy = false }
    if await model.requestCode(email: email) {
      code = ""
      codeSent = true
      focused = .code
    }
  }

  private func signIn() async {
    busy = true
    defer { busy = false }
    await model.signIn(email: email, code: code)
    if model.problem != nil { code = "" }
  }
}

#Preview {
  SignInView().environment(AppModel.preview)
}
