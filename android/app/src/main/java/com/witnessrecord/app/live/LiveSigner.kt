package com.witnessrecord.app.live

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.witnessrecord.app.service.EventLogger
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The per-install key that signs a stream's evidence chain and proves a phone
 * to the relay. The iOS build's `LiveSigner`: a P-256 key that cannot be copied
 * off the device. It is made in the Android Keystore, in the StrongBox secure
 * chip where the phone has one, and is never exported.
 *
 * The relay reads two things from it, in the same forms iOS sends: the public
 * key as an uncompressed X9.63 point (`04 || X || Y`), and signatures as DER.
 */
object LiveSigner : LiveUploader.Signer {
    private const val ALIAS = "com.witnessrecord.realtime.devicekey"

    /** Base64url of the X9.63 public key, sent with the first segment; null if no key could be made. */
    override fun publicKeyBase64(): String? =
        runCatching { LiveCrypto.base64Url(x963(entry().second)) }
            .onFailure { EventLogger.log("realtime.signer_failed", detail = it.message) }
            .getOrNull()

    /** Base64url DER signature of [data], or null if no key could be made. */
    override fun sign(data: ByteArray): String? = runCatching {
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(entry().first)
        signature.update(data)
        LiveCrypto.base64Url(signature.sign())
    }.onFailure { EventLogger.log("realtime.signer_failed", detail = it.message) }.getOrNull()

    /** The key, made on first use. */
    @Synchronized
    private fun entry(): Pair<PrivateKey, ECPublicKey> {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (existing != null) return existing.privateKey to (existing.certificate.publicKey as ECPublicKey)

        fun generate(strongBox: Boolean) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .apply { if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true) }
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
                .apply { initialize(spec) }
                .generateKeyPair()
        }
        // StrongBox is better where it exists; a phone without it says so by throwing.
        runCatching { generate(strongBox = true) }.onFailure { generate(strongBox = false) }
        val made = store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        return made.privateKey to (made.certificate.publicKey as ECPublicKey)
    }

    /** The uncompressed point: `04`, then X and Y as 32 bytes each. */
    fun x963(key: ECPublicKey): ByteArray = x963(key.w.affineX, key.w.affineY)

    fun x963(x: BigInteger, y: BigInteger): ByteArray {
        fun fixed(value: BigInteger): ByteArray {
            val raw = value.toByteArray() // may have a leading zero, or be short
            return when {
                raw.size == 32 -> raw
                raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
                else -> ByteArray(32 - raw.size) + raw
            }
        }
        return byteArrayOf(4) + fixed(x) + fixed(y)
    }
}
