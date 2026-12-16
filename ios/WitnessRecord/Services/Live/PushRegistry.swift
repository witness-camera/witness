import Foundation
import UIKit
import UserNotifications

/// Registers this phone with the relay for "someone is streaming to you"
/// alerts, and keeps the registration current.
///
/// Asked for only when someone uses the contact QR exchange (showing or
/// scanning a code): that's when they become somebody's emergency contact.
/// After that the token is refreshed on every launch.
@MainActor
final class PushRegistry {
    static let shared = PushRegistry()

    private let secretKey = "push.secret"
    private var waiting: [CheckedContinuation<Data?, Never>] = []

    /// Whether this phone has a handle to share on its contact card.
    var isRegistered: Bool { PushBox.handle != nil }

    /// Asks permission if needed, then registers. Returns once registered,
    /// or after a few seconds if the phone or the relay doesn't answer.
    func ensureRegistered() async {
        guard RealtimeSettings.relayBaseURL != nil else { return }
        let center = UNUserNotificationCenter.current()
        let granted = (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        guard granted else { return }
        UIApplication.shared.registerForRemoteNotifications()
        _ = await withTaskGroup(of: Data?.self) { group in
            group.addTask { @MainActor in await withCheckedContinuation { self.waiting.append($0) } }
            group.addTask { try? await Task.sleep(for: .seconds(6)); return nil }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    /// On launch: if already registered, refresh the token silently.
    func refreshIfRegistered() {
        guard isRegistered else { return }
        Task {
            let settings = await UNUserNotificationCenter.current().notificationSettings()
            if settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional {
                UIApplication.shared.registerForRemoteNotifications()
            }
        }
    }

    func didRegister(token: Data) {
        Task {
            await upload(token: token)
            resume(token)
        }
    }

    func didFail() { resume(nil) }

    private func resume(_ token: Data?) {
        let w = waiting
        waiting = []
        w.forEach { $0.resume(returning: token) }
    }

    private func upload(token: Data) async {
        guard let base = RealtimeSettings.relayBaseURL else { return }
        var body: [String: String] = [
            "token": token.map { String(format: "%02x", $0) }.joined(),
            "env": Self.apnsEnvironment,
        ]
        if let h = PushBox.handle, let s = UserDefaults.standard.string(forKey: secretKey) {
            body["handle"] = h
            body["secret"] = s
        }
        var req = URLRequest(url: base.appendingPathComponent("v1/push/register"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONEncoder().encode(body)
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              (resp as? HTTPURLResponse)?.statusCode == 200,
              let r = try? JSONDecoder().decode([String: String].self, from: data),
              let h = r["handle"], let s = r["secret"] else { return }
        _ = PushBox.publicKey   // make sure the key exists before the handle is shared
        PushBox.handle = h
        UserDefaults.standard.set(s, forKey: secretKey)
    }

    /// Debug builds get development-environment tokens; TestFlight and the
    /// App Store get production ones.
    private static var apnsEnvironment: String {
        #if DEBUG
        return "sandbox"
        #else
        return "production"
        #endif
    }
}
