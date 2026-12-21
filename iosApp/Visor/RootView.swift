import SwiftUI
import UniformTypeIdentifiers
import VisorCore
import WebKit

struct RootView: View {
    @EnvironmentObject private var glasses: Glasses

    var body: some View {
        NavigationStack {
            Group {
                if let pair = glasses.pairs.first(where: { $0.linked }) {
                    StatusView(pair: pair)
                } else if let pair = glasses.pairs.first {
                    NearbyView(pair: pair)
                } else {
                    SetupView()
                }
            }
            .navigationTitle("Visor")
        }
        .alert(
            "Visor",
            isPresented: Binding(get: { glasses.problem != nil }, set: { if !$0 { glasses.problem = nil } }),
            actions: { Button("OK") {} },
            message: { Text(glasses.problem ?? "") }
        )
    }
}

/// No pair yet: sign in with Meta to claim nearby glasses, or import an existing identity bundle.
struct SetupView: View {
    @EnvironmentObject private var glasses: Glasses
    @State private var loginUrl: URL?

    var body: some View {
        List {
            Section("Meta account") {
                if glasses.signingIn {
                    HStack {
                        ProgressView()
                        Text("Completing sign-in")
                    }
                } else if glasses.signedIn {
                    HStack {
                        Text("Signed in to Meta")
                        Spacer()
                        Button("Sign out", role: .destructive) { glasses.logOutMeta() }
                    }
                } else {
                    Button("Sign in with Meta") {
                        loginUrl = glasses.metaLoginUrl()
                    }
                }
            }

            if let step = glasses.setupStep {
                Section("Setting up glasses") {
                    HStack {
                        ProgressView()
                        Text(stepName(step))
                    }
                    Button("Cancel", role: .destructive) { glasses.cancelSetup() }
                }
            } else if glasses.signedIn {
                Section("Nearby glasses") {
                    if glasses.nearby.isEmpty {
                        HStack {
                            ProgressView()
                            Text("Looking for glasses")
                        }
                    }
                    ForEach(glasses.nearby, id: \.identifier) { found in
                        Button {
                            glasses.setup(found)
                        } label: {
                            HStack {
                                Text(found.name)
                                Spacer()
                                Text("\(found.rssi) dBm").foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                .onAppear { glasses.scan() }
                .onDisappear { glasses.stopScan() }
            }

            Section {
                NavigationLink("Import identity bundle") {
                    ImportView()
                }
            }
        }
        .sheet(isPresented: Binding(get: { loginUrl != nil }, set: { if !$0 { loginUrl = nil } })) {
            if let url = loginUrl {
                MetaLoginSheet(url: url, redirectUri: glasses.metaRedirectUri) { code in
                    loginUrl = nil
                    if let code { glasses.finishMetaCode(code) }
                }
            }
        }
    }

    private func stepName(_ step: String) -> String {
        switch step {
        case "TOKEN": return "Checking Meta session"
        case "CONNECT": return "Connecting over Bluetooth"
        case "SECURE_LINK": return "Opening secure link"
        case "IDENTITY": return "Reading glasses identity"
        case "SKIP_CHALLENGE": return "Preparing ownership transfer"
        case "PAIR_REQUEST": return "Requesting ownership from Meta"
        case "START_CHANGE_OWNER": return "Sending ownership to glasses"
        case "PRESS_BUTTON": return "Press the button on your glasses"
        case "PAIR": return "Confirming with Meta"
        case "FINISH_CHANGE_OWNER": return "Finishing setup"
        default: return step
        }
    }
}

/// Meta OIDC login in WKWebView, intercepting the native redirect to capture the auth code.
private struct MetaLoginSheet: View {
    let url: URL
    let redirectUri: String
    let onDone: (String?) -> Void

    var body: some View {
        NavigationStack {
            MetaLoginWebView(url: url, redirectUri: redirectUri) { code in
                onDone(code)
            }
            .navigationTitle("Sign in with Meta")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { onDone(nil) }
                }
            }
        }
    }
}

private struct MetaLoginWebView: UIViewRepresentable {
    let url: URL
    let redirectUri: String
    let onCode: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(redirectUri: redirectUri, onCode: onCode) }

    func makeUIView(context: Context) -> WKWebView {
        let webView = WKWebView()
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: url))
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let redirectUri: String
        let onCode: (String) -> Void
        private var finished = false

        init(redirectUri: String, onCode: @escaping (String) -> Void) {
            self.redirectUri = redirectUri
            self.onCode = onCode
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            if let url = navigationAction.request.url, capture(url) {
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        private func capture(_ url: URL) -> Bool {
            guard !finished, url.absoluteString.hasPrefix(redirectUri) else { return false }
            guard let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  let code = items.first(where: { $0.name == "code" })?.value,
                  !code.isEmpty else {
                return false
            }
            finished = true
            onCode(code)
            return true
        }
    }
}

/// Bring in an existing owner key bundle as JSON.
struct ImportView: View {
    @EnvironmentObject private var glasses: Glasses
    @State private var text = ""
    @State private var picking = false

    var body: some View {
        Form {
            Section("Identity") {
                TextEditor(text: $text)
                    .font(.system(.footnote, design: .monospaced))
                    .frame(minHeight: 160)
                Button("Add") { glasses.importIdentity(text) }
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Open file") { picking = true }
            }
        }
        .navigationTitle("Import identity")
        .fileImporter(isPresented: $picking, allowedContentTypes: [.json, .plainText]) { result in
            guard case .success(let url) = result else { return }
            let opened = url.startAccessingSecurityScopedResource()
            defer { if opened { url.stopAccessingSecurityScopedResource() } }
            if let json = try? String(contentsOf: url, encoding: .utf8) { glasses.importIdentity(json) }
        }
    }
}

/// A key and no glasses yet: iOS names nearby glasses by its own id, so the user picks them once.
struct NearbyView: View {
    @EnvironmentObject private var glasses: Glasses
    let pair: GlassesPair

    var body: some View {
        List {
            Section(pair.serial) {
                if glasses.nearby.isEmpty {
                    HStack {
                        ProgressView()
                        Text("Looking for glasses")
                    }
                }
                ForEach(glasses.nearby, id: \.identifier) { found in
                    Button {
                        glasses.link(pair, to: found)
                    } label: {
                        HStack {
                            Text(found.name)
                            Spacer()
                            Text("\(found.rssi) dBm").foregroundStyle(.secondary)
                        }
                    }
                }
            }
            Section {
                Button("Forget", role: .destructive) { glasses.forget(pair) }
            }
        }
        .onAppear { glasses.scan() }
        .onDisappear { glasses.stopScan() }
    }
}

/// The pair, the link and what the glasses report.
struct StatusView: View {
    @EnvironmentObject private var glasses: Glasses
    let pair: GlassesPair

    var body: some View {
        let state = glasses.state
        List {
            Section(pair.serial) {
                row("Link", state.map { linkName($0.link) } ?? "Off")
                if let reason = state?.reason, !reason.isEmpty { row("Reason", reason) }
                if let state, state.battery >= 0 { row("Battery", "\(state.battery)%" + (state.charging ? ", charging" : "")) }
                if let state, state.caseBattery >= 0 { row("Case", "\(state.caseBattery)%") }
                if let state, !state.model.isEmpty { row("Model", state.model) }
                if let state, !state.build.isEmpty { row("Firmware", state.build) }
            }
            Section {
                if state?.link == "READY" || state?.link == "CONNECTING" {
                    Button("Disconnect") { glasses.disconnect() }
                } else {
                    Button("Connect") { glasses.connect() }
                }
                Button("Forget", role: .destructive) { glasses.forget(pair) }
            }
        }
    }

    private func row(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title)
            Spacer()
            Text(value).foregroundStyle(.secondary)
        }
    }

    private func linkName(_ link: String) -> String {
        switch link {
        case "READY": return "Connected"
        case "CONNECTING", "LINK_SETUP", "TRUST": return "Connecting"
        case "LOST": return "Lost, trying again"
        default: return "Off"
        }
    }
}
