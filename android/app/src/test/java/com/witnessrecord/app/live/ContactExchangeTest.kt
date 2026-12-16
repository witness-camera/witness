package com.witnessrecord.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.util.Base64

/** Wire compatibility with the iOS build: fixtures below were sealed by CryptoKit. */
class ContactExchangeTest {

    @Test fun hkdfMatchesRfc5869EmptySaltVector() {
        val okm = PushBox.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), 42)
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            okm.joinToString("") { "%02x".format(it) },
        )
    }

    @Test fun opensAPairReplySealedOnIos() {
        val key = ByteArray(32) { it.toByte() }
        val box = Base64.getDecoder().decode(
            "jGL9Z4/qk/JX7p7u3NuF9QHeEd6SKrU90AclcwxtDebFfuKXJZ+rsUA1v3qQR5nPfCpPVsQkosd2ym3dohvJOwN6oZVgby1iLLNX7qi2oOBCy4U1CqrBwfZ3i0Vi4+GdU+E/joMZ")
        val plain = ContactExchange.open(box, key, "WC1|abcdefghijklmnopqrstuv")
        assertEquals("""{"v":1,"n":"Bob Leroy","e":"bob@example.com","h":"AAAAAAAAAAAAAAAAAAAAAA"}""", plain?.toString(Charsets.UTF_8))
        assertNull(ContactExchange.open(box, key, "WC1|another-code-entirely1"))
    }

    @Test fun pairSealRoundTrips() {
        val key = ContactExchange.randomBytes(32)
        val sealed = ContactExchange.seal("hello".toByteArray(), key, "WC1|x")
        assertEquals("hello", ContactExchange.open(sealed, key, "WC1|x")?.toString(Charsets.UTF_8))
    }

    @Test fun opensALiveAlertSealedOnIos() {
        val params = (KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair().public as ECPublicKey).params
        val d = BigInteger(1, ByteArray(32) { (it + 1).toByte() })
        val priv = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(d, params))
        val sealed = ContactExchange.b64u(Base64.getDecoder().decode(
            "BCP9Tq9/h3fncX48EpjsX+h0e0bx0kUG0xafywAROUNEX1Hft0vXFHNrg4dxZ9skusVZNUvenIismyv71HT6FphVT+HXjDp7I23nW+o6pNNRWoVb4v+znf3+wl7H7w86w5gpLeV+P6qg0mwEcC3WVEPaeFtF"))
        val msg = PushBox.openWith(sealed, "HHHHHHHHHHHHHHHHHHHHHH", priv)
        assertNotNull(msg)
        assertEquals("Bob", msg!!.n)
        assertNull(PushBox.openWith(sealed, "IIIIIIIIIIIIIIIIIIIIII", priv))
    }

    @Test fun sealsAnAlertTheRecipientCanOpen() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pub = pair.public as ECPublicKey
        fun fixed(n: BigInteger) = n.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }
        val x963 = byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)
        val sealed = PushBox.seal(PushBox.Message(n = "Alice", l = ""), ContactExchange.b64u(x963), "HHHHHHHHHHHHHHHHHHHHHH")
        assertEquals("Alice", PushBox.openWith(sealed!!, "HHHHHHHHHHHHHHHHHHHHHH", pair.private)?.n)
    }

    @Test fun sealedAlertCarriesTheVersionIosRequires() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pub = pair.public as ECPublicKey
        fun fixed(n: BigInteger) = n.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }
        val x963 = byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)
        val sealed = ContactExchange.b64uDecode(PushBox.seal(PushBox.Message(n = "A", l = ""), ContactExchange.b64u(x963), "H")!!)!!
        val eph = java.security.KeyFactory.getInstance("EC")
        // Re-derive and read the plaintext the iPhone will decode.
        val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
        val ephPub = (KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public as ECPublicKey).params.let { params ->
            eph.generatePublic(java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(
                BigInteger(1, sealed.copyOfRange(1, 33)), BigInteger(1, sealed.copyOfRange(33, 65))), params))
        }
        ka.init(pair.private); ka.doPhase(ephPub, true)
        val key = PushBox.hkdf(ka.generateSecret(), "WP1|H".toByteArray(), 32)
        val plain = ContactExchange.open(sealed.copyOfRange(65, sealed.size), key, "WP1|H")!!.toString(Charsets.UTF_8)
        assert(plain.contains("\"v\":1")) { plain }
    }

    @Test fun cardValidation() {
        assertEquals(true, ContactExchange.Card("Bob", "bob@example.com").isValid)
        assertEquals(false, ContactExchange.Card("", "bob@example.com").isValid)
        assertEquals(false, ContactExchange.Card("Bob", "bob").isValid)
        assertNull(ContactExchange.Card("Bob", "b@x.com", pushHandle = "short", pushKey = "k").push)
    }
}
