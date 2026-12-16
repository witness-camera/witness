package com.witnessrecord.app.live

import com.witnessrecord.app.service.SecureStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Sealing a live alert so only one contact's phone can open it. The iOS
 * build's `PushBox`, same wire format "WP1":
 *
 * ephemeral public key (X9.63 uncompressed, 65 bytes) ‖ AES-256-GCM box
 * (nonce ‖ ciphertext ‖ tag). Key = HKDF-SHA256(ECDH secret, salt empty,
 * info "WP1|<handle>", 32 bytes); additional data "WP1|<handle>"; plaintext
 * JSON {"v":1,"n":name,"l":link}.
 *
 * The private key is generated in software (Android 11 has no Keystore ECDH)
 * and kept encrypted under the hardware-backed key in [SecureStore].
 */
object PushBox {
    @Serializable
    data class Message(val v: Int = 1, val n: String, val l: String)

    // encodeDefaults: iOS requires "v" to be present.
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    // MARK: This phone's key

    private fun privateKey(create: Boolean): Pair<PrivateKey, ECPublicKey>? = synchronized(lock) {
        SecureStore.string(SecureStore.Key.PUSH_PRIVATE_KEY)?.let { stored ->
            runCatching {
                val (priv, pub) = stored.split(".")
                val kf = KeyFactory.getInstance("EC")
                val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv)))
                val publicKey = decodePublic(Base64.getDecoder().decode(pub)) ?: error("bad public key")
                return privateKey to publicKey
            }
        }
        if (!create) return null
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val pair = gen.generateKeyPair()
        val pub = pair.public as ECPublicKey
        SecureStore.set(
            Base64.getEncoder().encodeToString(pair.private.encoded) + "." + Base64.getEncoder().encodeToString(x963(pub)),
            SecureStore.Key.PUSH_PRIVATE_KEY,
        )
        pair.private to pub
    }

    /** This phone's public key as shared on its contact card (base64url), created if needed. */
    val publicKey: String? get() = privateKey(create = true)?.let { ContactExchange.b64u(x963(it.second)) }

    /** The public key only if one already exists (never creates one). */
    val publicKeyIfExists: String? get() = privateKey(create = false)?.let { ContactExchange.b64u(x963(it.second)) }

    /** The handle this phone registered with the relay, if any. */
    var handle: String?
        get() = SecureStore.string(SecureStore.Key.PUSH_HANDLE)
        set(value) = if (value == null) SecureStore.delete(SecureStore.Key.PUSH_HANDLE) else SecureStore.set(value, SecureStore.Key.PUSH_HANDLE)

    // MARK: Sealing and opening

    fun seal(message: Message, toKey: String, handle: String): String? = runCatching {
        val recipient = decodePublic(ContactExchange.b64uDecode(toKey) ?: return null) ?: return null
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val eph = gen.generateKeyPair()
        val info = "WP1|$handle"
        val key = derive(eph.private, recipient, info)
        val box = ContactExchange.seal(json.encodeToString(message).toByteArray(Charsets.UTF_8), key, info)
        ContactExchange.b64u(x963(eph.public as ECPublicKey) + box)
    }.getOrNull()

    fun open(sealed: String, handle: String): Message? =
        privateKey(create = false)?.let { openWith(sealed, handle, it.first) }

    internal fun openWith(sealed: String, handle: String, mine: PrivateKey): Message? = runCatching {
        val data = ContactExchange.b64uDecode(sealed) ?: return null
        if (data.size <= 65 + 28) return null
        val eph = decodePublic(data.copyOfRange(0, 65)) ?: return null
        val info = "WP1|$handle"
        val key = derive(mine, eph, info)
        val plain = ContactExchange.open(data.copyOfRange(65, data.size), key, info) ?: return null
        json.decodeFromString<Message>(String(plain, Charsets.UTF_8)).takeIf { it.n.length <= 80 && it.l.length <= 400 }
    }.getOrNull()

    // MARK: Helpers

    private fun derive(priv: PrivateKey, pub: PublicKey, info: String): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH").apply { init(priv); doPhase(pub, true) }
        return hkdf(ka.generateSecret(), info.toByteArray(Charsets.UTF_8), 32)
    }

    /** HKDF-SHA256 with an empty salt (RFC 5869), as CryptoKit's hkdfDerivedSymmetricKey. */
    internal fun hkdf(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32), "HmacSHA256")) }
        val prk = extract.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        var t = ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        var i = 1
        while (out.size() < length) {
            mac.update(t); mac.update(info); mac.update(i.toByte())
            t = mac.doFinal()
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun x963(pub: ECPublicKey): ByteArray {
        fun fixed(n: BigInteger): ByteArray {
            val b = n.toByteArray()
            return when {
                b.size == 32 -> b
                b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
                else -> ByteArray(32 - b.size) + b
            }
        }
        return byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)
    }

    private fun decodePublic(raw: ByteArray): ECPublicKey? = runCatching {
        if (raw.size != 65 || raw[0] != 4.toByte()) return null
        val params = (KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair().public as ECPublicKey).params
        val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params)) as ECPublicKey
    }.getOrNull()
}
