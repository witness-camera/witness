package com.witnessrecord.app.live

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Witness Realtime: end-to-end encryption and the evidence chain. The format
 * of the iOS build's `LiveCrypto`, byte for byte, so a stream made on either
 * phone plays in the same web viewer and checks out against the same relay
 * (spec: Witness_Realtime_Spec.md sections 4 and 6).
 *
 *  - Every segment is sealed with AES-256-GCM under a key made on this phone
 *    for this one stream. The key leaves the phone only inside the watch
 *    link's `#fragment`, which browsers never send to a server, so the relay
 *    stores ciphertext it cannot read.
 *  - Each segment's ciphertext hash is chained to the previous one and signed
 *    with the device key, so a dropped, reordered or altered segment shows.
 */
object LiveCrypto {
    /** Format tag bound into every segment's AAD; bump on any format change. */
    const val FORMAT_TAG = "WL1"

    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    fun base64Url(bytes: ByteArray): String = base64.encodeToString(bytes)

    fun fromBase64Url(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    class StreamKeys(
        /** 32 bytes: the AES-256 key for this stream. */
        val key: ByteArray,
        /** 4 random bytes; with the 8-byte seq forms the 12-byte GCM nonce. */
        val salt: ByteArray,
        /** 16 random bytes; the relay stores only its SHA-256. This one is the owner's. */
        val readToken: ByteArray,
        /**
         * One more per emergency contact, so each person gets a distinct link
         * and a forwarded link can be traced to whoever forwarded it.
         */
        val contactTokens: List<ByteArray>,
    ) {
        /** The part after `#` in the watch link: key, salt and read token. */
        val fragment: String get() = fragment(readToken)

        fun fragment(token: ByteArray): String =
            "k=${base64Url(key)}&s=${base64Url(salt)}&r=${base64Url(token)}"

        /** Owner first, then contacts, comma-separated: what the relay will accept as read tokens. */
        val readTokenHashes: String
            get() = (listOf(readToken) + contactTokens).joinToString(",") { hex(sha256(it)) }

        companion object {
            fun make(contacts: Int = 0): StreamKeys = StreamKeys(
                key = randomBytes(32),
                salt = randomBytes(4),
                readToken = randomBytes(16),
                contactTokens = List(contacts.coerceIn(0, 8)) { randomBytes(16) },
            )
        }
    }

    /** The 12-byte GCM nonce: the stream's 4-byte salt, then the segment number as 8 big-endian bytes. */
    fun nonce(salt: ByteArray, seq: Int): ByteArray {
        require(salt.size == 4) { "salt must be 4 bytes" }
        val out = ByteArray(12)
        salt.copyInto(out)
        var value = seq.toLong()
        for (i in 11 downTo 4) {
            out[i] = (value and 0xFF).toByte()
            value = value shr 8
        }
        return out
    }

    private fun kind(isInit: Boolean) = if (isInit) "init" else "media"

    /** Binds a segment to its stream, place and kind, so the relay can't reorder or swap them. */
    fun aad(streamID: String, seq: Int, isInit: Boolean): ByteArray =
        "$FORMAT_TAG|$streamID|$seq|${kind(isInit)}".toByteArray(Charsets.UTF_8)

    /** Ciphertext followed by the 16-byte tag. The nonce is derived, never sent. */
    fun seal(plain: ByteArray, keys: StreamKeys, streamID: String, seq: Int, isInit: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"),
            GCMParameterSpec(128, nonce(keys.salt, seq)),
        )
        cipher.updateAAD(aad(streamID, seq, isInit))
        return cipher.doFinal(plain)
    }

    /** The inverse of [seal]; throws if the bytes, the place or the kind were changed. */
    fun open(sealed: ByteArray, keys: StreamKeys, streamID: String, seq: Int, isInit: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, SecretKeySpec(keys.key, "AES"),
            GCMParameterSpec(128, nonce(keys.salt, seq)),
        )
        cipher.updateAAD(aad(streamID, seq, isInit))
        return cipher.doFinal(sealed)
    }

    /** What the device signs for each segment, as one UTF-8 line. */
    fun manifestLine(
        streamID: String, seq: Int, isInit: Boolean, sha256: String, prevHash: String, deviceTime: String,
    ): ByteArray = "$FORMAT_TAG|$streamID|$seq|${kind(isInit)}|$sha256|$prevHash|$deviceTime"
        .toByteArray(Charsets.UTF_8)

    /** A stream id: 16 random bytes, base64url. Unguessable, since it is part of the link. */
    fun newStreamID(): String = base64Url(randomBytes(16))
}
