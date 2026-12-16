import CryptoKit
import Foundation

/// Adding each other as emergency contacts with one QR scan.
///
/// Alice's phone shows `https://<relay>/c/<code>#v=1&n=…&e=…&p=…&k=…`: her
/// card and a one-time key, all in the #fragment, which never leaves the
/// phones. Bob scans it and adds her. If he chooses, his app seals his own
/// card with that key and leaves it on the relay under the code (PUT
/// /v1/pair/<code>); Alice's phone collects it (GET) and asks her whether to
/// add him back. The relay only ever holds ciphertext, takes one reply per
/// code and drops it after 10 minutes.
///
/// Wire format, shared with Android: body = AES-256-GCM combined box
/// (12-byte nonce ‖ ciphertext ‖ 16-byte tag), additional data "WC1|<code>",
/// plaintext JSON {"v":1,"n":name,"e":email,"p":phone?}.
enum ContactExchange {
    struct Card: Codable, Equatable {
        var name: String
        var email: String
        var phone: String?
        /// The person's push handle and public key, when their phone has
        /// Witness alerts on. Not shown; used to alert them in the app.
        var pushHandle: String? = nil
        var pushKey: String? = nil

        var initials: String {
            let parts = name.split(separator: " ").prefix(2)
            return parts.compactMap(\.first).map(String.init).joined().uppercased()
        }

        /// Cards come from QR codes anyone can print, so they're bounded and
        /// checked before they're shown.
        var isValid: Bool {
            let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
            let e = email.trimmingCharacters(in: .whitespacesAndNewlines)
            return !n.isEmpty && n.count <= 80
                && e.count <= 254 && e.contains("@") && !e.hasPrefix("@") && !e.hasSuffix("@") && !e.contains(" ")
                && (phone ?? "").count <= 32
                && (pushHandle ?? "").count <= 40 && (pushKey ?? "").count <= 100
        }

        /// Both halves present and well formed, or neither is used.
        var push: (handle: String, key: String)? {
            guard let h = pushHandle, let k = pushKey,
                  h.range(of: "^[A-Za-z0-9_-]{22}$", options: .regularExpression) != nil,
                  k.range(of: "^[A-Za-z0-9_-]{80,100}$", options: .regularExpression) != nil else { return nil }
            return (h, k)
        }

        func asContact() -> EmergencyContact {
            EmergencyContact(id: UUID(), name: name.trimmingCharacters(in: .whitespacesAndNewlines),
                             email: email.trimmingCharacters(in: .whitespacesAndNewlines),
                             phone: phone?.trimmingCharacters(in: .whitespacesAndNewlines),
                             pushHandle: push?.handle, pushKey: push?.key)
        }
    }

    /// The card as it travels inside a sealed reply: {"v":1,"n","e","p"},
    /// plus "h" and "x" (push handle and key) when the sender has alerts on.
    /// Older apps ignore the extra fields.
    private struct Wire: Codable {
        var v = 1
        var n: String
        var e: String
        var p: String?
        var h: String?
        var x: String?
    }

    // MARK: Your own card

    private static let myCardKey = "contactExchange.myCard"
    private static let includePhoneKey = "contactExchange.includePhone"

    static var myCard: Card? {
        get {
            guard let data = UserDefaults.standard.data(forKey: myCardKey) else { return nil }
            return try? JSONDecoder().decode(Card.self, from: data)
        }
        set {
            UserDefaults.standard.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: myCardKey)
        }
    }

    /// Off by default: a phone number is only shared when the person asks.
    static var includePhone: Bool {
        get { UserDefaults.standard.bool(forKey: includePhoneKey) }
        set { UserDefaults.standard.set(newValue, forKey: includePhoneKey) }
    }

    /// The card as it is actually shared, phone number only if switched on.
    static var sharedCard: Card? {
        guard var card = myCard, card.isValid else { return nil }
        // Only once this phone is registered for alerts (PushRegistry).
        if let handle = PushBox.handle, let key = PushBox.publicKey {
            card.pushHandle = handle
            card.pushKey = key
        }
        if !includePhone || (card.phone ?? "").trimmingCharacters(in: .whitespaces).isEmpty { card.phone = nil }
        return card
    }

    // MARK: Offer (the QR you show)

    struct Offer: Equatable {
        let code: String
        let key: SymmetricKey
        let relay: URL
        let url: URL

        static func == (a: Offer, b: Offer) -> Bool { a.code == b.code }
    }

    static var isAvailable: Bool { RealtimeSettings.relayBaseURL != nil }

    static func makeOffer(for card: Card) -> Offer? {
        guard let relay = RealtimeSettings.relayBaseURL else { return nil }
        let code = randomB64(16)
        let key = SymmetricKey(size: .bits256)
        var items = [URLQueryItem(name: "v", value: "1"),
                     URLQueryItem(name: "n", value: card.name),
                     URLQueryItem(name: "e", value: card.email)]
        if let phone = card.phone, !phone.isEmpty { items.append(URLQueryItem(name: "p", value: phone)) }
        if let push = card.push {
            items.append(URLQueryItem(name: "h", value: push.handle))
            items.append(URLQueryItem(name: "x", value: push.key))
        }
        items.append(URLQueryItem(name: "k", value: key.withUnsafeBytes { b64u(Data($0)) }))
        var comps = URLComponents()
        comps.queryItems = items
        // Fragment values must not contain "&" or "=" unescaped; URLComponents
        // leaves "+" alone, which some decoders read as a space.
        let fragment = (comps.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B")
        guard let url = URL(string: relay.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                            + "/c/" + code + "#" + fragment) else { return nil }
        return Offer(code: code, key: key, relay: relay, url: url)
    }

    /// Collects a reply to this offer, if one has arrived.
    static func fetchReply(_ offer: Offer) async throws -> Card? {
        var req = URLRequest(url: pairURL(offer.relay, offer.code))
        req.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard (resp as? HTTPURLResponse)?.statusCode == 200, !data.isEmpty else { return nil }
        let box = try AES.GCM.SealedBox(combined: data)
        let plain = try AES.GCM.open(box, using: offer.key, authenticating: Data("WC1|\(offer.code)".utf8))
        let wire = try JSONDecoder().decode(Wire.self, from: plain)
        let card = Card(name: wire.n, email: wire.e, phone: wire.p.flatMap { $0.isEmpty ? nil : $0 },
                        pushHandle: wire.h, pushKey: wire.x)
        return card.isValid ? card : nil
    }

    // MARK: Incoming (a QR you scanned)

    struct Incoming: Identifiable, Equatable {
        let card: Card
        let code: String
        let key: SymmetricKey
        let relay: URL
        var id: String { code }

        static func == (a: Incoming, b: Incoming) -> Bool { a.code == b.code }

        /// Accepts only contact links on a Witness relay with a complete card.
        init?(_ incoming: URL) {
            var url = incoming
            if incoming.scheme == "witnessrecord", incoming.host == "contact",
               let inner = URLComponents(url: incoming, resolvingAgainstBaseURL: false)?
                   .queryItems?.first(where: { $0.name == "u" })?.value,
               let unwrapped = URL(string: inner) {
                url = unwrapped
            }
            guard let host = url.host?.lowercased(), WatchLink.isRelayHost(host),
                  url.scheme == "https" || WatchLink.allowsPlainHTTP,
                  url.pathComponents.count == 3, url.pathComponents[1] == "c",
                  url.pathComponents[2].range(of: "^[A-Za-z0-9_-]{22}$", options: .regularExpression) != nil,
                  let fragment = url.fragment(percentEncoded: true)
            else { return nil }
            var comps = URLComponents()
            // Form encoding: "+" is a space (a literal plus is always %2B).
            comps.percentEncodedQuery = fragment.replacingOccurrences(of: "+", with: "%20")
            let values = Dictionary((comps.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
            guard values["v"] == "1", let keyData = b64uDecode(values["k"] ?? ""), keyData.count == 32,
                  let base = URL(string: "\(url.scheme ?? "https")://\(url.host ?? "")\(url.port.map { ":\($0)" } ?? "")")
            else { return nil }
            let phone = values["p"].flatMap { $0.isEmpty ? nil : $0 }
            let card = Card(name: values["n"] ?? "", email: values["e"] ?? "", phone: phone,
                            pushHandle: values["h"], pushKey: values["x"])
            guard card.isValid else { return nil }
            self.card = card
            self.code = url.pathComponents[2]
            self.key = SymmetricKey(data: keyData)
            self.relay = base
        }
    }

    /// Sends your card back to the person whose code you scanned.
    static func sendReply(_ card: Card, to incoming: Incoming) async throws {
        let plain = try JSONEncoder().encode(Wire(n: card.name, e: card.email, p: card.phone,
                                                  h: card.push?.handle, x: card.push?.key))
        let sealed = try AES.GCM.seal(plain, using: incoming.key, authenticating: Data("WC1|\(incoming.code)".utf8))
        guard let body = sealed.combined else { throw URLError(.cannotCreateFile) }
        var req = URLRequest(url: pairURL(incoming.relay, incoming.code))
        req.httpMethod = "PUT"
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let (_, resp) = try await URLSession.shared.upload(for: req, from: body)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 204 || status == 200 else { throw URLError(.badServerResponse) }
    }

    // MARK: Saving

    enum AddResult { case added, updated }

    /// Adds the card to emergency contacts, or fills in a contact already on
    /// the list with the same email.
    @discardableResult
    static func add(_ card: Card) -> AddResult {
        var contacts = EmergencyContact.load()
        let email = card.email.trimmingCharacters(in: .whitespaces).lowercased()
        if let i = contacts.firstIndex(where: { $0.email?.lowercased() == email }) {
            contacts[i].name = card.name
            if let phone = card.phone, !phone.isEmpty { contacts[i].phone = phone }
            if let push = card.push {
                contacts[i].pushHandle = push.handle
                contacts[i].pushKey = push.key
            }
            EmergencyContact.save(contacts)
            return .updated
        }
        contacts.append(card.asContact())
        EmergencyContact.save(contacts)
        return .added
    }

    // MARK: Helpers

    private static func pairURL(_ relay: URL, _ code: String) -> URL {
        relay.appendingPathComponent("v1").appendingPathComponent("pair").appendingPathComponent(code)
    }

    private static func randomB64(_ count: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: count)
        _ = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        return b64u(Data(bytes))
    }

    static func b64u(_ data: Data) -> String {
        data.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    static func b64uDecode(_ s: String) -> Data? {
        var t = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while t.count % 4 != 0 { t += "=" }
        return Data(base64Encoded: t)
    }
}
