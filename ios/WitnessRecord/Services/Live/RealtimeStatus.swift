import Foundation

/// What the UI shows about the current Realtime stream. Written by
/// `LiveUploader` (hopping to the main actor), read by the record screen.
@MainActor
final class RealtimeStatus: ObservableObject {
    static let shared = RealtimeStatus()
    private init() {}

    enum Health { case good, slow, backlog }

    @Published private(set) var isLive = false
    @Published private(set) var viewerURL: URL?
    @Published private(set) var health: Health = .good
    /// Set when a free user's minutes ran out mid-recording: Realtime
    /// stopped, recording and cloud upload carried on.
    @Published private(set) var stoppedForQuota = false
    @Published private(set) var freeSecondsRemaining = RealtimeSettings.FreeMinutes.remainingSeconds
    /// Contacts the relay emailed the watch link to for the current stream.
    @Published private(set) var contactsEmailed = 0

    /// The free-minutes nudge to show on Home once a recording is over.
    enum Prompt: String, Identifiable { case halfway, used; var id: String { rawValue } }
    @Published var prompt: Prompt?

    func started(viewer: URL) {
        SavedStreams.shared.add(id: viewer.lastPathComponent, link: viewer)
        isLive = true; viewerURL = viewer; health = .good; stoppedForQuota = false; contactsEmailed = 0
        refreshFreeMinutes()
    }
    func ended(quota: Bool = false) {
        isLive = false
        if let viewerURL { SavedStreams.shared.markEnded(link: viewerURL) }
        if quota { stoppedForQuota = true }
        refreshFreeMinutes()
        decidePrompt()
    }
    func contactsNotified(_ count: Int) { contactsEmailed = count }

    /// After the recording that crosses 5 free minutes, and again after the
    /// one that uses the last of the 10: each at most once a month.
    private func decidePrompt() {
        guard !AppSettings.isRealtimeEntitled else { return }
        let used = RealtimeSettings.FreeMinutes.usedSeconds
        let month = String(ISO8601DateFormatter().string(from: Date()).prefix(7))
        let d = UserDefaults.standard
        func once(_ p: Prompt) -> Bool {
            let key = "realtime.prompt.\(p.rawValue)"
            if d.string(forKey: key) == month { return false }
            d.set(month, forKey: key); return true
        }
        if used >= RealtimeSettings.FreeMinutes.monthlyAllowanceSeconds {
            if once(.used) { prompt = .used; _ = once(.halfway) }
        } else if used >= 5 * 60, once(.halfway) {
            prompt = .halfway
        }
    }
    func update(health: Health) { if self.health != health { self.health = health } }
    func refreshFreeMinutes() { freeSecondsRemaining = RealtimeSettings.FreeMinutes.remainingSeconds }
}
