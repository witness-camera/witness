package com.witnessrecord.app.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

class LiveCryptoTest {
    // The same inputs the iOS code was run on (see the Swift reference in the
    // session notes): its sealed bytes are the expected values below.
    private val keys = LiveCrypto.StreamKeys(
        key = ByteArray(32) { it.toByte() },
        salt = byteArrayOf(0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte()),
        readToken = ByteArray(16) { (16 + it).toByte() },
        contactTokens = emptyList(),
    )
    private val streamID = "AbCdEfGhIjKlMnOpQrStUv"
    private val plain = "hello witness segment".toByteArray()

    private fun hex(b: ByteArray) = LiveCrypto.hex(b)

    @Test fun sealedBytesMatchWhatIosProduces() {
        assertEquals(
            "a6bbf6cd17da1d247d83d7767c4bfafb03905bb22e0f382f6f6177f9fdcfb12ff44c420fde",
            hex(LiveCrypto.seal(plain, keys, streamID, 7, isInit = false)),
        )
        assertEquals(
            "ea665984f3beb46d7fe5b6ddae3b3b6f64ffe4f8bc154a0523460197d6130be9d8f2ec0582",
            hex(LiveCrypto.seal(plain, keys, streamID, 0, isInit = true)),
        )
        // A seq past one byte: the nonce's counter is eight big-endian bytes.
        assertEquals(
            "b83030f09b4e3948d0ade76c084ea76ec211b1683ff1b89df6d343aa6b54cbdaa545df703d",
            hex(LiveCrypto.seal(plain, keys, streamID, 300, isInit = false)),
        )
    }

    @Test fun readTokenHashMatchesIos() {
        assertEquals("fc2e2c73072bfa2bda03ff9307472debd3cc8105028a8a9e235e35ba8d2e37f4", keys.readTokenHashes)
    }

    @Test fun nonceIsSaltThenBigEndianSeq() {
        assertEquals("a1b2c3d400000000000001 2c".replace(" ", ""), hex(LiveCrypto.nonce(keys.salt, 300)))
    }

    @Test fun sealThenOpenReturnsTheSegment() {
        val sealed = LiveCrypto.seal(plain, keys, streamID, 3, isInit = false)
        assertEquals(plain.size + 16, sealed.size)
        assertArrayEquals(plain, LiveCrypto.open(sealed, keys, streamID, 3, isInit = false))
    }

    @Test fun aSegmentCannotBeMovedKindChangedOrTampered() {
        val sealed = LiveCrypto.seal(plain, keys, streamID, 3, isInit = false)
        for (attempt in listOf<() -> Unit>(
            { LiveCrypto.open(sealed, keys, streamID, 4, isInit = false) },
            { LiveCrypto.open(sealed, keys, streamID, 3, isInit = true) },
            { LiveCrypto.open(sealed, keys, "someOtherStream", 3, isInit = false) },
            { LiveCrypto.open(sealed.copyOf().also { it[0] = (it[0] + 1).toByte() }, keys, streamID, 3, isInit = false) },
        )) {
            try {
                attempt()
                fail("should not open")
            } catch (_: java.security.GeneralSecurityException) {
            }
        }
    }

    @Test fun theLinkFragmentCarriesKeySaltAndReadToken() {
        val fragment = keys.fragment
        val parts = fragment.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        assertArrayEquals(keys.key, LiveCrypto.fromBase64Url(parts.getValue("k")))
        assertArrayEquals(keys.salt, LiveCrypto.fromBase64Url(parts.getValue("s")))
        assertArrayEquals(keys.readToken, LiveCrypto.fromBase64Url(parts.getValue("r")))
        assertTrue('=' !in parts.getValue("k"))
    }

    @Test fun eachContactGetsTheirOwnTokenAndTheRelayKnowsAllOfThem() {
        val made = LiveCrypto.StreamKeys.make(contacts = 3)
        assertEquals(3, made.contactTokens.size)
        assertEquals(4, made.readTokenHashes.split(",").size)
        assertTrue(made.fragment(made.contactTokens[0]) != made.fragment)
        assertEquals(8, LiveCrypto.StreamKeys.make(contacts = 20).contactTokens.size)
    }

    @Test fun manifestLineIsTheSameTextIosSigns() {
        val line = String(LiveCrypto.manifestLine("abc", 5, false, "deadbeef", "0", "2026-12-04T10:00:00Z"))
        assertEquals("WL1|abc|5|media|deadbeef|0|2026-12-04T10:00:00Z", line)
        assertTrue(String(LiveCrypto.manifestLine("abc", 0, true, "x", "0", "t")).startsWith("WL1|abc|0|init|"))
    }

    @Test fun publicKeyPointIsSixtyFiveBytesWhateverTheCoordinates() {
        val short = LiveSigner.x963(BigInteger.ONE, BigInteger.TWO)
        assertEquals(65, short.size)
        assertEquals(4, short[0].toInt())
        assertEquals(1, short[32].toInt())
        assertEquals(2, short[64].toInt())
        // A coordinate with its top bit set comes out of BigInteger with a leading zero.
        val high = BigInteger(1, ByteArray(32) { 0xFF.toByte() })
        val point = LiveSigner.x963(high, high)
        assertEquals(65, point.size)
        assertTrue(point.drop(1).all { it == 0xFF.toByte() })
    }

    @Test fun streamIdsAreLongAndDifferent() {
        val a = LiveCrypto.newStreamID()
        assertEquals(22, a.length)
        assertTrue(a != LiveCrypto.newStreamID())
    }
}
