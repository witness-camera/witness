import Foundation
import CryptoKit
import Security

/// Witness Realtime, phase 1: end-to-end encryption and the evidence chain
/// (spec: Witness_Realtime_Spec.md §4 and §6).
///
/// - Every segment is sealed with AES-256-GCM under a key made on this phone
///   for this one stream. The key only ever leaves the phone inside the watch
///   link's `#fragment`, which browsers never send to a server, so the relay
///   stores ciphertext it cannot read.
/// - Each segment's ciphertext hash is chained to the previous one and signed
///   with a device key, so a dropped, reordered or altered segment shows.
enum LiveCrypto {

    /// Format tag bound into every segment's AAD; bump on any format change.
    static let formatTag = "WL1"

    struct StreamKeys {
        let key: SymmetricKey
        /// 4 random bytes; with the 8-byte seq forms the 12-byte GCM nonce.
        let salt: Data
        /// 16 random bytes; the server stores only its SHA-256. This one is
        /// the owner's (saved in the app's Live streams list).
        let readToken: Data
        /// One more per emergency contact, so each person gets a distinct
        /// link: a forwarded link can be traced to whoever forwarded it.
        let contactTokens: [Data]

        static func make(contacts: Int = 0) -> StreamKeys {
            StreamKeys(key: SymmetricKey(size: .bits256),
                       salt: randomBytes(4),
                       readToken: randomBytes(16),
                       contactTokens: (0..<min(contacts, 8)).map { _ in randomBytes(16) })
        }

        var keyData: Data { key.withUnsafeBytes { Data($0) } }

        /// The part after `#` in the watch link: key, salt and read token.
        var fragment: String { fragment(readToken) }

        func fragment(_ token: Data) -> String {
            "k=\(keyData.base64URL)&s=\(salt.base64URL)&r=\(token.base64URL)"
        }

        /// Owner first, then contacts, comma-separated: what the relay will
        /// accept as read tokens for this stream.
        var readTokenHashes: String {
            ([readToken] + contactTokens).map { SHA256.hash(data: $0).hex }.joined(separator: ",")
        }
    }

    static func nonce(salt: Data, seq: Int) -> Data {
        var be = UInt64(seq).bigEndian
        return salt + Data(bytes: &be, count: 8)
    }

    static func aad(streamID: String, seq: Int, isInit: Bool) -> Data {
        Data("\(formatTag)|\(streamID)|\(seq)|\(isInit ? "init" : "media")".utf8)
    }

    /// ciphertext ‖ 16-byte tag (the nonce is derived, never sent).
    static func seal(_ plain: Data, keys: StreamKeys, streamID: String, seq: Int, isInit: Bool) throws -> Data {
        let box = try AES.GCM.seal(
            plain, using: keys.key,
            nonce: AES.GCM.Nonce(data: nonce(salt: keys.salt, seq: seq)),
            authenticating: aad(streamID: streamID, seq: seq, isInit: isInit))
        return box.ciphertext + box.tag
    }

    /// What the device signs for each segment, as one UTF-8 line.
    static func manifestLine(streamID: String, seq: Int, isInit: Bool, sha256: String,
                             prevHash: String, deviceTime: String) -> Data {
        Data("\(formatTag)|\(streamID)|\(seq)|\(isInit ? "init" : "media")|\(sha256)|\(prevHash)|\(deviceTime)".utf8)
    }

    static func randomBytes(_ n: Int) -> Data {
        var bytes = [UInt8](repeating: 0, count: n)
        _ = SecRandomCopyBytes(kSecRandomDefault, n, &bytes)
        return Data(bytes)
    }
}

/// The per-install signing key. Kept in the Secure Enclave where there is one
/// (every supported iPhone), so it can't be copied off the device; falls back
/// to a software key in the Keychain on the simulator.
enum LiveSigner {
    private static let tag = "com.witnessrecord.realtime.devicekey"

    private enum Key {
        case enclave(SecureEnclave.P256.Signing.PrivateKey)
        case software(P256.Signing.PrivateKey)
        var publicKey: P256.Signing.PublicKey {
            switch self { case .enclave(let k): k.publicKey; case .software(let k): k.publicKey }
        }
        func sign(_ data: Data) throws -> P256.Signing.ECDSASignature {
            switch self { case .enclave(let k): try k.signature(for: data); case .software(let k): try k.signature(for: data) }
        }
    }

    private static let key: Key? = {
        if let stored = loadRepresentation() {
            if SecureEnclave.isAvailable, let k = try? SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: stored) {
                return .enclave(k)
            }
            if let k = try? P256.Signing.PrivateKey(rawRepresentation: stored) { return .software(k) }
        }
        if SecureEnclave.isAvailable, let k = try? SecureEnclave.P256.Signing.PrivateKey() {
            save(k.dataRepresentation); return .enclave(k)
        }
        let k = P256.Signing.PrivateKey()
        save(k.rawRepresentation)
        return .software(k)
    }()

    /// Base64url of the X9.63 public key, sent with the init segment.
    static var publicKeyBase64: String? { key?.publicKey.x963Representation.base64URL }

    /// Base64url DER signature, or nil if no key could be made.
    static func sign(_ data: Data) -> String? {
        try? key?.sign(data).derRepresentation.base64URL
    }

    // The enclave key's `dataRepresentation` is an opaque handle, useless off
    // this device; the software fallback is the raw key, kept device-only.
    private static func loadRepresentation() -> Data? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: tag,
                                kSecReturnData as String: true]
        var out: CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    private static func save(_ data: Data) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: tag,
                                kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                                kSecValueData as String: data]
        SecItemDelete(q as CFDictionary)
        SecItemAdd(q as CFDictionary, nil)
    }
}

extension Data {
    var base64URL: String {
        base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

extension Digest {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}
