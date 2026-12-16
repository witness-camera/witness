import Foundation
import SwiftUI

/// Bridges the instant-start entry points (App Intent, Siri, lock screen
/// widget deep link) to the capture layer. The intent can fire before the
/// scene is active, so the request is latched and consumed by RootView.
@MainActor
final class AppState: ObservableObject {
    static let shared = AppState()

    let capture = CaptureViewModel()

    /// Set by any instant-start path; RootView consumes it and goes straight
    /// to black-screen recording, skipping all UI.
    @Published var autoStartRequested = false

    /// Set when a crew link is opened, so Home shows the crew it joined.
    @Published var showCrew = false

    /// A crew from a link, waiting for the user to say yes. Joining shares
    /// this phone's crew recordings with every member's email, so a link
    /// from a stranger must never join silently.
    @Published var pendingCrewInvite: Crew?

    /// A Witness Realtime watch link opened on this phone (Universal Link or
    /// the watch page's "Open" button). RootView shows it in the app.
    @Published var watchLink: WatchLink?

    /// A contact QR scanned with the Camera app or a contact link from a
    /// message. RootView asks before adding anyone.
    @Published var incomingContact: ContactExchange.Incoming?

    private init() {}

    func requestImmediateRecording() {
        autoStartRequested = true
        if AppSettings.quickStartViewfinder, !capture.isRecording {
            capture.setViewfinderPreference(true)
        }
        // If the UI is already up, don't wait for the view to react.
        if !capture.isRecording {
            Task { await capture.startRecording(emergency: true) }
        }
    }

    func handleDeepLink(_ url: URL) {
        if let link = WatchLink(url) {
            // RootView presents from the bottom of the stack, so close
            // anything open on top (Settings, a QR sheet) first; otherwise
            // the cover is silently dropped.
            Self.dismissPresentedScreens { self.watchLink = link }
        } else if let contact = ContactExchange.Incoming(url) {
            // Same as a watch link: a sheet open on top would swallow it.
            Self.dismissPresentedScreens { self.incomingContact = contact }
        } else if url.scheme == "witnessrecord", url.host == "start" {
            requestImmediateRecording()
        } else if let crew = CrewLink.crew(from: url) {
            if let known = CrewStore.shared.crews.first(where: { $0.id == crew.id }) {
                // An update to a crew already joined counts only if it
                // carries the crew's key: the id alone shows up in old links.
                guard known.secret == nil || known.secret == crew.secret else { return }
                CrewStore.shared.receive(crew)
                showCrew = true
            } else {
                pendingCrewInvite = crew
            }
        }
    }

    private static func dismissPresentedScreens(then done: @escaping () -> Void) {
        let root = UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.keyWindow?.rootViewController }
            .first
        guard let root, root.presentedViewController != nil else { done(); return }
        root.dismiss(animated: true, completion: done)
    }

    func acceptCrewInvite() {
        guard let crew = pendingCrewInvite else { return }
        pendingCrewInvite = nil
        CrewStore.shared.receive(crew)
        showCrew = true
    }
}
