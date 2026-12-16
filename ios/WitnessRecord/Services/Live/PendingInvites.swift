import CryptoKit
import Foundation

/// Pairing links sent by email or message, waiting for the other person to
/// open them. Unlike a QR shown face to face, the reply may come days later,
/// so the relay holds the code for 30 days and the app checks for replies
/// whenever it comes to the foreground.
///
/// A reply fills in the push details of the contact the link was made for,
/// which turns on instant alerts to them. Name and email stay as the user
/// typed them.
enum PendingInvites {
    struct Item: Codable {
        let code: String
        let key: String
        let relay: URL
        let contactID: UUID
        let created: Date
    }

    private static let storeKey = "contactExchange.pendingInvites"
    private static let lifetime: TimeInterval = 30 * 86400

    private static var items: [Item] {
        get {
            guard let data = UserDefaults.standard.data(forKey: storeKey),
                  let list = try? JSONDecoder().decode([Item].self, from: data) else { return [] }
            return list.filter { -$0.created.timeIntervalSinceNow < lifetime }
        }
        set { UserDefaults.standard.set(try? JSONEncoder().encode(newValue), forKey: storeKey) }
    }

    /// A link that adds this phone's owner as the other person's contact and
    /// pairs the two phones for instant alerts. Nil if the user has no
    /// contact card yet or the relay can't be reached.
    static func makeLink(for contactID: UUID) async -> URL? {
        await PushRegistry.shared.ensureRegistered()
        guard let card = ContactExchange.sharedCard,
              let offer = ContactExchange.makeOffer(for: card),
              let grant = try? await LiveSession.token(base: offer.relay) else { return nil }
        var req = URLRequest(url: offer.relay.appendingPathComponent("v1/pair/\(offer.code)/hold"))
        req.httpMethod = "POST"
        req.setValue("Bearer \(grant.token)", forHTTPHeaderField: "Authorization")
        req.timeoutInterval = 15
        guard let (_, resp) = try? await URLSession.shared.data(for: req),
              (resp as? HTTPURLResponse)?.statusCode == 204 else { return nil }
        let key = offer.key.withUnsafeBytes { ContactExchange.b64u(Data($0)) }
        items = items.filter { $0.contactID != contactID }
            + [Item(code: offer.code, key: key, relay: offer.relay, contactID: contactID, created: Date())]
        return offer.url
    }

    static func isPending(_ contactID: UUID) -> Bool { items.contains { $0.contactID == contactID } }

    /// Collects replies that have arrived and turns on alerts for those contacts.
    static func collect() async {
        for item in items {
            guard let keyData = ContactExchange.b64uDecode(item.key) else { continue }
            let offer = ContactExchange.Offer(code: item.code, key: SymmetricKey(data: keyData),
                                              relay: item.relay, url: item.relay)
            guard let card = try? await ContactExchange.fetchReply(offer) else { continue }
            await MainActor.run {
                var contacts = EmergencyContact.load()
                if let i = contacts.firstIndex(where: { $0.id == item.contactID }), let push = card.push {
                    contacts[i].pushHandle = push.handle
                    contacts[i].pushKey = push.key
                    if (contacts[i].phone ?? "").isEmpty, let phone = card.phone { contacts[i].phone = phone }
                    EmergencyContact.save(contacts)
                }
                items = items.filter { $0.code != item.code }
            }
        }
    }
}

/// Sends a test alert to a contact who gets instant alerts.
enum PushTest {
    static func send(to contact: EmergencyContact) async -> Bool {
        guard let base = RealtimeSettings.relayBaseURL,
              let h = contact.pushHandle, let k = contact.pushKey else { return false }
        let name = ContactExchange.myCard?.name ?? ""
        guard let box = PushBox.seal(.init(n: name.isEmpty ? String(localized: "Witness") : name, l: ""), toKey: k, handle: h),
              let grant = try? await LiveSession.token(base: base) else { return false }
        var req = URLRequest(url: base.appendingPathComponent("v1/push/test"))
        req.httpMethod = "POST"
        req.setValue("Bearer \(grant.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["h": h, "b": box])
        req.timeoutInterval = 15
        return ((try? await URLSession.shared.data(for: req))?.1 as? HTTPURLResponse)?.statusCode == 200
    }
}
