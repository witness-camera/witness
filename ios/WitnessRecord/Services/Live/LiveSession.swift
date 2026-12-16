import DeviceCheck
import os
import Foundation
import StoreKit

/// Witness Realtime, phase 2: the relay session (spec §5).
///
/// The relay accepts uploads only with a session token. To get one the phone
/// signs "WS1|session|<time>" with its device key and sends its StoreKit
/// signed transactions; the relay checks Apple's signatures itself, decides
/// whether this is a subscriber, and meters minutes per account. Tokens last
/// 12 hours and are reused until shortly before they expire.
enum LiveSession {

    struct Grant: Decodable {
        let token: String
        let entitled: Bool
        let expires: Date
        let usedSeconds: Double
        let allowanceSeconds: Double
        let remainingSeconds: Double
    }

    private static let cache = OSAllocatedUnfairLock<(base: URL, grant: Grant)?>(initialState: nil)

    /// Product IDs whose signed transactions the relay needs to see.
    private static var relevantProducts: Set<String> {
        get async { await MainActor.run { Set(ProEntitlement.realtimePlanProductIDs) } }
    }

    /// A valid token for `base`, fetching a new one when needed.
    static func token(base: URL) async throws -> Grant {
        if let c = cache.withLock({ $0 }), c.base == base, c.grant.expires.timeIntervalSinceNow > 10 * 60 {
            return c.grant
        }

        let relevantProducts = await relevantProducts
        var transactions: [String] = []
        for await result in Transaction.currentEntitlements {
            if case .verified(let t) = result, relevantProducts.contains(t.productID) {
                transactions.append(result.jwsRepresentation)
            }
        }
        guard let deviceKey = LiveSigner.publicKeyBase64 else { throw URLError(.userAuthenticationRequired) }
        let time = ISO8601DateFormatter().string(from: Date())
        guard let sig = LiveSigner.sign(Data("WS1|session|\(time)".utf8)) else { throw URLError(.userAuthenticationRequired) }

        var req = URLRequest(url: base.appendingPathComponent("v1/session"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        var payload: [String: Any] = [
            "deviceKey": deviceKey, "time": time, "sig": sig, "transactions": transactions,
        ]
        // Without a subscription, the relay gives free minutes once per
        // iPhone per month, which Apple's DeviceCheck tracks across
        // reinstalls. Subscribers don't need it.
        if transactions.isEmpty, let token = await deviceCheckToken() {
            payload["deviceToken"] = token
            #if DEBUG
            payload["deviceTokenEnv"] = "development"
            #endif
        }
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)
        req.timeoutInterval = 10
        let (data, response) = try await URLSession.shared.data(for: req)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { d in
            let s = try d.singleValueContainer().decode(String.self)
            let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
            return f.date(from: s) ?? ISO8601DateFormatter().date(from: s) ?? Date()
        }
        let grant = try decoder.decode(Grant.self, from: data)
        cache.withLock { $0 = (base, grant) }
        if !grant.entitled { RealtimeSettings.FreeMinutes.sync(remaining: grant.remainingSeconds) }
        return grant
    }

    private static func deviceCheckToken() async -> String? {
        guard DCDevice.current.isSupported else { return nil }
        return try? await DCDevice.current.generateToken().base64EncodedString()
    }

    /// Forget the token (after a 401, or when purchases change).
    static func reset() { cache.withLock { $0 = nil } }
}
