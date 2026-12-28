import SwiftUI

/// Email, then the 6-digit code it receives. Invite only: there is no sign-up.
struct SignInView: View {
  @Environment(AppModel.self) private var model
  @State private var email = ""
  @State private var code = ""
  @State private var codeSent = false
  @State private var busy = false
  @FocusState private var codeFocused: Bool

  private static let codeLength = 6

  var body: some View {
    NavigationStack {
      Form {
        if codeSent {
          Section {
            TextField("6-digit code", text: $code)
              .textContentType(.oneTimeCode)
              .keyboardType(.numberPad)
              .focused($codeFocused)
              .onChange(of: code) { _, typed in code = String(typed.filter(\.isNumber).prefix(Self.codeLength)) }
          } header: {
            Text("Code")
          } footer: {
            Text("If \(email) is on a team list, a code is on its way. It works once and expires in 10 minutes.")
          }
          Section {
            Button("Sign In") { Task { await signIn() } }
              .disabled(busy || code.count != Self.codeLength)
            Button("Send a New Code") { Task { await send() } }
              .disabled(busy)
            Button("Use a Different Email") {
              codeSent = false
              code = ""
              model.problem = nil
            }
          }
        } else {
          Section {
            TextField("Email", text: $email)
              .textContentType(.emailAddress)
              .keyboardType(.emailAddress)
              .textInputAutocapitalization(.never)
              .autocorrectionDisabled()
              .submitLabel(.send)
              .onSubmit { Task { await send() } }
          } footer: {
            Text("Use the address your team list has for you.")
          }
          Section {
            Button("Email Me a Code") { Task { await send() } }
              .disabled(busy || email.trimmingCharacters(in: .whitespaces).isEmpty)
          }
        }
        if let problem = model.problem {
          Section { Label(problem, systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
        }
      }
      .navigationTitle("Worship Hub")
      .overlay { if busy { ProgressView() } }
    }
  }

  private func send() async {
    busy = true
    defer { busy = false }
    if await model.requestCode(email: email) {
      code = ""
      codeSent = true
      codeFocused = true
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
