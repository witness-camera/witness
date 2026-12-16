import Foundation

/// Lets someone know, by email, that they were just added as an emergency
/// contact, with links to get the app and a one-tap pairing link for
/// instant alerts. Sent through the Realtime relay, which caps how often it
/// sends so it can't be used for spam. Best effort: if it fails, the contact
/// still gets the watch link when a stream starts.
enum ContactInvite {

    static func send(to email: String, contactID: UUID) {
        let email = email.trimmingCharacters(in: .whitespaces)
        guard email.contains("@"), let base = RealtimeSettings.relayBaseURL else { return }
        let name = ContactExchange.myCard?.name ?? ""
        let lang = Bundle.main.preferredLocalizations.first ?? "en"
        Task {
            let pair = await PendingInvites.makeLink(for: contactID)
            guard let grant = try? await LiveSession.token(base: base) else { return }
            var req = URLRequest(url: base.appendingPathComponent("v1/contacts/invite"))
            req.httpMethod = "POST"
            req.setValue("Bearer \(grant.token)", forHTTPHeaderField: "Authorization")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            var body: [String: Any] = ["email": email, "name": name, "lang": lang]
            if let pair { body["pair"] = pair.absoluteString }
            req.httpBody = try? JSONSerialization.data(withJSONObject: body)
            req.timeoutInterval = 15
            let code = ((try? await URLSession.shared.data(for: req))?.1 as? HTTPURLResponse)?.statusCode ?? 0
            await EventLogger.shared.log("contacts.invite", detail: "HTTP \(code), pair \(pair != nil)")
        }
    }
}
