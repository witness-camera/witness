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

    private init() {}

    func requestImmediateRecording() {
        autoStartRequested = true
        if AppSettings.quickStartViewfinder, !capture.isRecording {
            capture.setViewfinderPreference(true)
        }
        // If the UI is already up, don't wait for the view to react.
        if !capture.isRecording {
            Task { await capture.startRecording() }
        }
    }

    func handleDeepLink(_ url: URL) {
        if url.scheme == "witnessrecord", url.host == "start" {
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

    func acceptCrewInvite() {
        guard let crew = pendingCrewInvite else { return }
        pendingCrewInvite = nil
        CrewStore.shared.receive(crew)
        showCrew = true
    }
}
