import CryptoKit
import Foundation
import Security

/// Sealing a watch link so only one contact's phone can open it.
///
/// Each phone keeps a P-256 key pair in the Keychain, shared with its
/// notification extension. The public half travels with the push handle in
/// the contact QR exchange. A streamer seals {name, link} to it; the relay and
/// Apple carry the box but can't read it.
///
/// Wire format "WP1", shared with Android: ephemeral public key (X9.63, 65
/// bytes) ‖ AES-256-GCM combined box (nonce ‖ ciphertext ‖ tag). Key =
/// HKDF-SHA256(ECDH secret, salt empty, info "WP1|<handle>", 32 bytes);
/// additional data "WP1|<handle>"; plaintext JSON {"v":1,"n":name,"l":link}.
enum PushBox {
    struct Message: Codable {
        var v = 1
        var n: String
        var l: String
    }

    // MARK: This phone's key

    /// Team prefix + group, as in both targets' keychain-access-groups.
    static let accessGroup = "9F652A2DMG.com.witnessrecord.app.shared"
    private static let service = "com.witnessrecord.pushkey"

    static func privateKey(create: Bool) -> P256.KeyAgreement.PrivateKey? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccessGroup as String: accessGroup,
            kSecReturnData as String: true,
        ]
        var out: CFTypeRef?
        if SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let data = out as? Data,
           let key = try? P256.KeyAgreement.PrivateKey(rawRepresentation: data) {
            return key
        }
        guard create else { return nil }
        let key = P256.KeyAgreement.PrivateKey()
        let add: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccessGroup as String: accessGroup,
            // The extension runs while the phone is locked.
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            kSecValueData as String: key.rawRepresentation,
        ]
        SecItemDelete(query.filter { $0.key != kSecReturnData as String } as CFDictionary)
        guard SecItemAdd(add as CFDictionary, nil) == errSecSuccess else { return nil }
        return key
    }

    /// This phone's public key as shared on its contact card (base64url).
    static var publicKey: String? {
        privateKey(create: true).map { b64u($0.publicKey.x963Representation) }
    }

    // MARK: Sealing and opening

    static func seal(_ message: Message, toKey publicKey: String, handle: String) -> String? {
        guard let raw = b64uDecode(publicKey),
              let recipient = try? P256.KeyAgreement.PublicKey(x963Representation: raw),
              let plain = try? JSONEncoder().encode(message) else { return nil }
        let eph = P256.KeyAgreement.PrivateKey()
        guard let secret = try? eph.sharedSecretFromKeyAgreement(with: recipient) else { return nil }
        let info = Data("WP1|\(handle)".utf8)
        let key = secret.hkdfDerivedSymmetricKey(using: SHA256.self, salt: Data(), sharedInfo: info, outputByteCount: 32)
        guard let box = try? AES.GCM.seal(plain, using: key, authenticating: info).combined else { return nil }
        return b64u(eph.publicKey.x963Representation + box)
    }

    static func open(_ sealed: String, handle: String) -> Message? {
        guard let data = b64uDecode(sealed), data.count > 65 + 28,
              let mine = privateKey(create: false),
              let eph = try? P256.KeyAgreement.PublicKey(x963Representation: data.prefix(65)),
              let secret = try? mine.sharedSecretFromKeyAgreement(with: eph) else { return nil }
        let info = Data("WP1|\(handle)".utf8)
        let key = secret.hkdfDerivedSymmetricKey(using: SHA256.self, salt: Data(), sharedInfo: info, outputByteCount: 32)
        guard let box = try? AES.GCM.SealedBox(combined: data.dropFirst(65)),
              let plain = try? AES.GCM.open(box, using: key, authenticating: info),
              let msg = try? JSONDecoder().decode(Message.self, from: plain),
              msg.n.count <= 80, msg.l.count <= 400 else { return nil }
        return msg
    }

    // MARK: Handle (written by the app, read by the extension)

    /// The handle this phone registered, kept in the shared Keychain so the
    /// extension can bind the box to it.
    static var handle: String? {
        get {
            let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service + ".handle",
                                    kSecAttrAccessGroup as String: accessGroup,
                                    kSecReturnData as String: true]
            var out: CFTypeRef?
            guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
            return String(data: d, encoding: .utf8)
        }
        set {
            let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service + ".handle",
                                    kSecAttrAccessGroup as String: accessGroup]
            SecItemDelete(q as CFDictionary)
            guard let newValue else { return }
            var add = q
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            add[kSecValueData as String] = Data(newValue.utf8)
            SecItemAdd(add as CFDictionary, nil)
        }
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
