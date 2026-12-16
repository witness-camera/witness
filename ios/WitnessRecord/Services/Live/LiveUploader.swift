import Foundation
import CryptoKit
import UIKit

/// Witness Realtime proof of concept: ships segments to the relay
/// (spec: Witness_Realtime_Spec.md §9).
///
/// - Every segment is spooled to disk before upload, so a crash or killed app
///   loses nothing that was encoded.
/// - The init segment goes first, then the **newest** segment, then the
///   backlog oldest-first, so viewers stay live and gaps fill in behind.
/// - Two uploads in flight at most; failures retry with backoff.
///
/// Phase 1 seals each segment with AES-GCM before it is spooled. Phase 2
/// uploads with a relay session (`LiveSession`), which meters minutes on the
/// server, and emails the watch link to emergency contacts once the stream
/// has started.
final class LiveUploader {

    // MARK: Dev configuration (Settings ▸ Diagnostics ▸ Realtime, DEBUG builds)

    static let baseURLKey = "realtime.poc.baseURL"
    static let lastViewerURLKey = "realtime.poc.lastViewerURL"

    /// A stream for this recording, or nil when `RealtimeSettings` decided
    /// at start that this recording doesn't stream (or no relay exists).
    static func makeForCurrentRecording() -> LiveUploader? {
        guard RealtimeSettings.activeRecordingStreams,
              let base = RealtimeSettings.relayBaseURL else { return nil }
        return LiveUploader(base: base)
    }

    /// Set once a free user's monthly minutes run out; the capture side then
    /// stops feeding segments. Subscribers are never cut off here.
    private(set) var quotaExhausted = false
    private var lastHealth: RealtimeStatus.Health = .good

    // MARK: State

    let streamID: String
    /// The watch link. The decryption key travels only in the `#fragment`,
    /// which browsers never send to the server.
    var viewerURL: URL {
        var c = URLComponents(url: base.appendingPathComponent("live").appendingPathComponent(streamID),
                              resolvingAgainstBaseURL: false)!
        c.fragment = keys.fragment
        return c.url!
    }

    /// Phase 1: this stream's key, nonce salt and read token.
    private let contactEmails: [String]
    private let keys: LiveCrypto.StreamKeys
    /// Hash of the previous segment's ciphertext; "0" before the first.
    private var prevHash = "0"
    private let deviceTimeFormatter = ISO8601DateFormatter()

    private let base: URL
    /// Relay session; uploads wait until it arrives.
    private var grant: LiveSession.Grant?
    private var fetchingSession = false
    private var notifiedContacts = false
    private let protected = RealtimeSettings.ProtectedMode.isOn
    private let spool: URL
    private let queue = DispatchQueue(label: "realtime.uploader")
    private let session: URLSession

    private struct Item {
        let seq: Int; let isInit: Bool; let codecs: String?; let duration: Double?
        let sha256: String; let prevHash: String; let deviceTime: String; let signature: String?
        var attempts = 0
    }
    private var pending: [Int: Item] = [:]
    private var inFlight: Set<Int> = []
    private var newestSeq = -1
    private var nextSeq = 0
    private var endRequested = false
    private var ended = false
    private let maxInFlight = 2

    private init(base: URL) {
        self.base = base
        contactEmails = RealtimeSettings.autoSendLinkToContacts ? Array(RealtimeSettings.contactsForLink.prefix(8)) : []
        keys = LiveCrypto.StreamKeys.make(contacts: contactEmails.count)
        var bytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        streamID = Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let lib = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0]
        spool = lib.appendingPathComponent("LiveSpool").appendingPathComponent(streamID)
        try? FileManager.default.createDirectory(at: spool, withIntermediateDirectories: true)

        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        config.waitsForConnectivity = false
        config.httpMaximumConnectionsPerHost = 4
        session = URLSession(configuration: config)

        let url = viewerURL.absoluteString
        #if DEBUG
        UserDefaults.standard.set(url, forKey: Self.lastViewerURLKey) // Diagnostics only
        #endif
        // Stream ID and relay host only: the link's #fragment holds the video key
        // and must never reach the event log (it can be shared for support).
        let logged = "\(streamID) via \(base.host ?? "?")"
        Task { await EventLogger.shared.log("realtime.stream_started", detail: logged) }
        let viewer = viewerURL
        Task { @MainActor in RealtimeStatus.shared.started(viewer: viewer) }
        #if DEBUG
        DispatchQueue.main.async { UIPasteboard.general.string = url }
        #endif
        queue.async { self.refreshSession() }
    }

    /// Gets (or renews) the relay session, then resumes uploading.
    private func refreshSession() {
        guard !fetchingSession else { return }
        fetchingSession = true
        Task {
            let result = try? await LiveSession.token(base: base)
            queue.async { [self] in
                fetchingSession = false
                if let result {
                    grant = result
                    if !result.entitled && result.remainingSeconds <= 0 { quotaExhausted = true }
                    pump()
                } else {
                    queue.asyncAfter(deadline: .now() + 3) { self.refreshSession() }
                }
            }
        }
    }

    /// Emails the watch link to every emergency contact with an address, via
    /// the relay, as soon as the stream exists there. Once per stream.
    private func notifyContacts() {
        guard !notifiedContacts, RealtimeSettings.autoSendLinkToContacts, let grant else { return }
        notifiedContacts = true
        let emails = contactEmails
        guard !emails.isEmpty else { return }
        // Contacts added by QR scan who have Witness also get an in-app
        // alert: the same link, sealed so only their phone can open it.
        let contacts = EmergencyContact.load()
        let senderName = ContactExchange.myCard?.name ?? ""
        let recipients: [[String: Any]] = zip(emails, keys.contactTokens).map { email, token in
            var c = URLComponents(url: base.appendingPathComponent("live").appendingPathComponent(streamID),
                                  resolvingAgainstBaseURL: false)!
            c.fragment = keys.fragment(token)
            let link = c.url!.absoluteString
            var r: [String: Any] = ["email": email, "link": link]
            if let contact = contacts.first(where: { $0.email?.lowercased() == email.lowercased() }),
               let h = contact.pushHandle, let k = contact.pushKey,
               let box = PushBox.seal(.init(n: senderName.isEmpty ? String(localized: "Witness") : senderName, l: link),
                                      toKey: k, handle: h) {
                r["push"] = ["h": h, "b": box]
            }
            return r
        }
        var req = URLRequest(url: base.appendingPathComponent("v1/streams/\(streamID)/notify"))
        req.httpMethod = "POST"
        req.setValue("Bearer \(grant.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: [
            "recipients": recipients,
            // The email goes out in the app's language (en/de/es/fr/it; else English).
            "lang": Bundle.main.preferredLocalizations.first ?? "en",
        ] as [String: Any])
        session.dataTask(with: req) { _, response, _ in
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            Task { await EventLogger.shared.log("realtime.contacts_notified", detail: "HTTP \(code), \(emails.count) contact(s)") }
            Task { @MainActor in RealtimeStatus.shared.contactsNotified(code == 200 ? emails.count : 0) }
        }.resume()
    }

    // MARK: Input

    /// Called by the segmenter, in encode order.
    func enqueue(_ data: Data, isInit: Bool, codecs: String?, duration: Double?) {
        queue.async { [self] in
            let seq = nextSeq
            nextSeq += 1
            do {
                let sealed = try LiveCrypto.seal(data, keys: keys, streamID: streamID, seq: seq, isInit: isInit)
                let sha = SHA256.hash(data: sealed).hex
                let time = deviceTimeFormatter.string(from: Date())
                let line = LiveCrypto.manifestLine(streamID: streamID, seq: seq, isInit: isInit,
                                                   sha256: sha, prevHash: prevHash, deviceTime: time)
                let item = Item(seq: seq, isInit: isInit, codecs: codecs, duration: duration,
                                sha256: sha, prevHash: prevHash, deviceTime: time,
                                signature: LiveSigner.sign(line))
                prevHash = sha
                try sealed.write(to: spool.appendingPathComponent("\(seq).seg"), options: .atomic)
                pending[seq] = item
            } catch {
                Task { await EventLogger.shared.log("realtime.spool_failed", detail: error.localizedDescription) }
                return
            }
            if !isInit { newestSeq = max(newestSeq, seq) }
            if !isInit, let duration, !AppSettings.isRealtimeEntitled {
                RealtimeSettings.FreeMinutes.consume(duration)
                if RealtimeSettings.FreeMinutes.remainingSeconds <= 0 { quotaExhausted = true }
                Task { @MainActor in RealtimeStatus.shared.refreshFreeMinutes() }
            }
            reportHealth()
            pump()
        }
    }

    /// Sends `end` once everything queued so far has been delivered.
    func finish() {
        queue.async { [self] in endRequested = true; pump() }
    }

    // MARK: Scheduling

    private func pickNext() -> Item? {
        let ready = pending.values.filter { !inFlight.contains($0.seq) }
        if let initItem = ready.filter(\.isInit).min(by: { $0.seq < $1.seq }) { return initItem }
        // An unsent init means media can't play yet; hold media behind it.
        if pending.values.contains(where: \.isInit) { return nil }
        if let newest = ready.first(where: { $0.seq == newestSeq }) { return newest }
        return ready.min(by: { $0.seq < $1.seq })
    }

    private func pump() {
        guard grant != nil else { return }
        while inFlight.count < maxInFlight, let item = pickNext() {
            inFlight.insert(item.seq)
            upload(item)
        }
        if endRequested, !ended, pending.isEmpty, inFlight.isEmpty {
            ended = true
            var req = URLRequest(url: base.appendingPathComponent("v1/streams/\(streamID)/end"))
            req.httpMethod = "POST"
            req.setValue("Bearer \(grant?.token ?? "")", forHTTPHeaderField: "Authorization")
            session.dataTask(with: req) { [spool] _, _, _ in
                try? FileManager.default.removeItem(at: spool)
            }.resume()
            Task { await EventLogger.shared.log("realtime.stream_ended", detail: streamID) }
            let quota = quotaExhausted
            Task { @MainActor in RealtimeStatus.shared.ended(quota: quota) }
        }
    }

    /// Green: nothing waiting. Amber: one or two segments behind. Red: a
    /// backlog building (the phone is on a poor connection).
    private func reportHealth() {
        let waiting = pending.values.filter { !$0.isInit }.count
        let health: RealtimeStatus.Health = waiting <= 1 ? .good : (waiting <= 4 ? .slow : .backlog)
        guard health != lastHealth else { return }
        lastHealth = health
        Task { @MainActor in RealtimeStatus.shared.update(health: health) }
    }

    private func upload(_ item: Item) {
        let file = spool.appendingPathComponent("\(item.seq).seg")
        var req = URLRequest(url: base.appendingPathComponent("v1/streams/\(streamID)/seg/\(item.seq)"))
        req.httpMethod = "PUT"
        req.setValue("Bearer \(grant?.token ?? "")", forHTTPHeaderField: "Authorization")
        req.setValue(item.isInit ? "init" : "media", forHTTPHeaderField: "X-Segment-Type")
        if let codecs = item.codecs { req.setValue(codecs, forHTTPHeaderField: "X-Codecs") }
        if let d = item.duration { req.setValue(String(format: "%.3f", d), forHTTPHeaderField: "X-Duration") }
        // Evidence chain (spec §6): the relay stores these and countersigns.
        req.setValue(item.sha256, forHTTPHeaderField: "X-Sha256")
        req.setValue(item.prevHash, forHTTPHeaderField: "X-Prev-Hash")
        req.setValue(item.deviceTime, forHTTPHeaderField: "X-Device-Time")
        if let sig = item.signature { req.setValue(sig, forHTTPHeaderField: "X-Device-Sig") }
        if item.seq == 0 {
            if let pub = LiveSigner.publicKeyBase64 { req.setValue(pub, forHTTPHeaderField: "X-Device-Key") }
            req.setValue(keys.readTokenHashes, forHTTPHeaderField: "X-Read-Token-Hash")
            if protected { req.setValue("1", forHTTPHeaderField: "X-Protected") }
        }
        let started = Date()
        session.uploadTask(with: req, fromFile: file) { [weak self] data, response, error in
            guard let self else { return }
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            self.queue.async {
                self.inFlight.remove(item.seq)
                defer { self.reportHealth() }
                if error == nil, code == 200 {
                    self.pending[item.seq] = nil
                    try? FileManager.default.removeItem(at: file)
                    let reply = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
                    if let remaining = reply?["remainingSeconds"] as? Double, self.grant?.entitled == false {
                        RealtimeSettings.FreeMinutes.sync(remaining: remaining)
                        Task { @MainActor in RealtimeStatus.shared.refreshFreeMinutes() }
                    }
                    if item.seq == 0 {
                        if reply?["protected"] as? Bool == true { RealtimeSettings.ProtectedMode.lock() }
                        self.notifyContacts()
                    }
                    let secs = Date().timeIntervalSince(started)
                    if secs > 2.5 {
                        Task { await EventLogger.shared.log(
                            "realtime.slow_segment", detail: "seq \(item.seq) \(String(format: "%.1f", secs))s") }
                    }
                    self.pump()
                } else if code == 402 {
                    // The relay's monthly allowance is used up: stop streaming.
                    self.pending[item.seq] = nil
                    self.quotaExhausted = true
                    RealtimeSettings.FreeMinutes.sync(remaining: 0)
                    Task { @MainActor in RealtimeStatus.shared.refreshFreeMinutes() }
                    self.pending = self.pending.filter { $0.value.isInit }
                    self.pump()
                } else if code == 401 {
                    // Session expired or rejected: get a new one and retry.
                    LiveSession.reset()
                    self.grant = nil
                    self.refreshSession()
                } else if code == 409 || code == 403 || code == 413 {
                    // Not retryable; drop it so the stream keeps moving.
                    self.pending[item.seq] = nil
                    Task { await EventLogger.shared.log("realtime.segment_rejected", detail: "seq \(item.seq) HTTP \(code)") }
                    self.pump()
                } else {
                    var retry = item
                    retry.attempts += 1
                    self.pending[item.seq] = retry
                    let delay = min(8.0, 0.5 * pow(2.0, Double(min(retry.attempts, 4))))
                    self.queue.asyncAfter(deadline: .now() + delay) { self.pump() }
                }
            }
        }.resume()
    }
}
