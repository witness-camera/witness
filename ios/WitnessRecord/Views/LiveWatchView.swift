import Photos
import SwiftUI
import WebKit

/// A Witness Realtime watch link, opened inside the app.
///
/// The link arrives as a Universal Link (https://relay.witnesscamera.com/live/…
/// tapped in Mail or Messages) or from the watch page's "Open" button
/// (witnessrecord://live?u=<the full link>). The link's #fragment holds the
/// decryption key, so it is never logged, stored or sent anywhere: it goes
/// straight into the web view, which plays it with the same viewer as the
/// browser (decryption, signature and chain checks all happen there).
struct WatchLink: Identifiable, Equatable {
    let url: URL
    var id: String { url.absoluteString }

    /// Accepts only watch links on a Witness relay, with the key fragment.
    init?(_ incoming: URL) {
        var candidate = incoming
        if incoming.scheme == "witnessrecord", incoming.host == "live",
           let inner = URLComponents(url: incoming, resolvingAgainstBaseURL: false)?
               .queryItems?.first(where: { $0.name == "u" })?.value,
           let url = URL(string: inner) {
            candidate = url
        }
        guard let host = candidate.host?.lowercased(),
              Self.isRelayHost(host),
              candidate.scheme == "https" || (Self.allowsPlainHTTP && candidate.scheme == "http"),
              candidate.pathComponents.count == 3, candidate.pathComponents[1] == "live",
              let fragment = candidate.fragment, fragment.contains("k="), fragment.contains("r=")
        else { return nil }
        url = candidate
    }

    /// Hosts of Witness relays: production, staging, the configured one,
    /// and `wrangler dev` in debug builds. Also used for contact QR links.
    static func isRelayHost(_ host: String) -> Bool {
        var hosts: Set<String> = ["relay.witnesscamera.com", "staging.relay.example"]
        if let configured = RealtimeSettings.relayBaseURL?.host?.lowercased() { hosts.insert(configured) }
        #if DEBUG
        hosts.formUnion(["localhost", "127.0.0.1"])   // `wrangler dev`
        #endif
        return hosts.contains(host)
    }

    static var allowsPlainHTTP: Bool {
        #if DEBUG
        return true
        #else
        return false
        #endif
    }
}

struct LiveWatchView: View {
    let link: WatchLink
    @Environment(\.dismiss) private var dismiss
    @StateObject private var model = LiveWatchModel()

    var body: some View {
        NavigationStack {
            LiveWatchWebView(url: link.url, model: model)
                .ignoresSafeArea(edges: .bottom)
                .background(Color(red: 0.035, green: 0.035, blue: 0.043))
                .navigationTitle("Witness Realtime")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .primaryAction) {
                        Button {
                            model.reload()
                        } label: {
                            Image(systemName: "arrow.clockwise")
                        }
                        .accessibilityLabel("Reload")
                    }
                }
                .overlay(alignment: .bottom) {
                    if let note = model.note {
                        Text(note)
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 16).padding(.vertical, 10)
                            .background(.ultraThinMaterial, in: Capsule())
                            .padding(.bottom, 30)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .animation(.easeOut(duration: 0.2), value: model.note)
                .confirmationDialog("Recording downloaded", isPresented: $model.askWhereToSave, titleVisibility: .visible) {
                    Button("Save to Photos") { model.saveToPhotos() }
                    Button("Save to Files or share…") { model.share = true }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Keep a copy somewhere safe: the link is deleted after 30 days.")
                }
                .sheet(isPresented: $model.share) {
                    if let file = model.downloaded { WatchShareSheet(items: [file]) }
                }
        }
        .preferredColorScheme(.dark)
        .onDisappear { model.cleanUp() }
    }
}

@MainActor
final class LiveWatchModel: NSObject, ObservableObject {
    @Published var askWhereToSave = false
    @Published var share = false
    @Published var note: String?
    private(set) var downloaded: URL?
    weak var webView: WKWebView?
    private var pending: [ObjectIdentifier: URL] = [:]

    func reload() { webView?.reload() }

    func flash(_ text: String) {
        note = text
        Task { try? await Task.sleep(for: .seconds(2.5)); if note == text { note = nil } }
    }

    func saveToPhotos() {
        guard let file = downloaded else { return }
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else {
                Task { @MainActor in self.flash(String(localized: "Photos access is off. Use Save to Files instead.")) }
                return
            }
            PHPhotoLibrary.shared().performChanges {
                _ = PHAssetCreationRequest.creationRequestForAssetFromVideo(atFileURL: file)
            } completionHandler: { ok, _ in
                Task { @MainActor in self.flash(ok ? String(localized: "Saved to Photos") : String(localized: "Couldn't save to Photos")) }
            }
        }
    }

    /// Downloads live only in this app's temporary folder until the user
    /// chooses where to keep them.
    func cleanUp() {
        if let downloaded { try? FileManager.default.removeItem(at: downloaded) }
    }
}

extension LiveWatchModel: WKNavigationDelegate, WKDownloadDelegate, WKUIDelegate {
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                             preferences: WKWebpagePreferences,
                             decisionHandler: @escaping @MainActor (WKNavigationActionPolicy, WKWebpagePreferences) -> Void) {
        if action.shouldPerformDownload {
            decisionHandler(.download, preferences); return
        }
        // Anything that isn't the viewer itself (the website link in the
        // footer, the App Store) opens outside the app.
        if let url = action.request.url, action.navigationType == .linkActivated,
           url.scheme == "https" || url.scheme == "http" {
            Task { @MainActor in UIApplication.shared.open(url) }
            decisionHandler(.cancel, preferences); return
        }
        decisionHandler(.allow, preferences)
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        Task { @MainActor in download.delegate = self }
    }

    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        Task { @MainActor in download.delegate = self }
    }

    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse,
                              suggestedFilename: String) async -> URL? {
        let name = suggestedFilename.isEmpty ? "witness-realtime.mp4" : suggestedFilename
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("realtime-downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let dest = dir.appendingPathComponent(name)
        try? FileManager.default.removeItem(at: dest)
        await MainActor.run { pending[ObjectIdentifier(download)] = dest }
        return dest
    }

    func downloadDidFinish(_ download: WKDownload) {
        Task { @MainActor in
            guard let file = pending.removeValue(forKey: ObjectIdentifier(download)) else { return }
            if let old = downloaded, old != file { try? FileManager.default.removeItem(at: old) }
            downloaded = file
            askWhereToSave = true
        }
    }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        Task { @MainActor in
            pending.removeValue(forKey: ObjectIdentifier(download))
            flash(String(localized: "Download failed. Try again."))
        }
    }

    /// target="_blank" links (the website in the footer) open in Safari.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                             for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = action.request.url { Task { @MainActor in UIApplication.shared.open(url) } }
        return nil
    }
}

private struct LiveWatchWebView: UIViewRepresentable {
    let url: URL
    let model: LiveWatchModel

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        // Nothing from a watch link is kept: no cookies, cache or storage.
        config.websiteDataStore = .nonPersistent()
        // Tells the page it is inside the app, so it hides its "open in the
        // app" bar. Keeps Safari's own tokens so playback paths stay the same.
        config.applicationNameForUserAgent = "Mobile/15E148 Safari/604.1 WitnessApp/1"
        let web = WKWebView(frame: .zero, configuration: config)
        web.isOpaque = false
        web.backgroundColor = UIColor(red: 0.035, green: 0.035, blue: 0.043, alpha: 1)
        web.scrollView.backgroundColor = web.backgroundColor
        web.navigationDelegate = model
        web.uiDelegate = model
        web.allowsBackForwardNavigationGestures = false
        model.webView = web
        web.load(URLRequest(url: url))
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {}

    static func dismantleUIView(_ web: WKWebView, coordinator: ()) {
        // Stops playback and the live connection as soon as the viewer closes.
        web.stopLoading()
        web.loadHTMLString("", baseURL: nil)
    }
}

private struct WatchShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
