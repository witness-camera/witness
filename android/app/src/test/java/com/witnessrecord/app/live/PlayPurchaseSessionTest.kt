package com.witnessrecord.app.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** A subscriber's session request carries its Play purchase tokens; the relay checks them with Google. */
class PlayPurchaseSessionTest {
    private lateinit var server: MockWebServer
    private val signer = object : LiveUploader.Signer {
        override fun publicKeyBase64() = "KEY"
        override fun sign(data: ByteArray) = "SIG"
    }

    @Before fun start() {
        LiveSession.reset()
        server = MockWebServer().also { it.start() }
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"token":"T","entitled":true,"expires":"${Instant.now().plusSeconds(12 * 3600)}"}"""))
    }

    @After fun stop() { server.shutdown() }

    private fun base() = server.url("/").toString().trimEnd('/')

    @Test fun sessionRequestCarriesThePurchaseTokens() {
        val grant = LiveSession.token(OkHttpClient(), base(), signer, playPurchases = listOf("tok-1", "tok-2"))
        assertNotNull(grant)
        assertTrue(grant!!.entitled)
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(listOf("tok-1", "tok-2"), body["playPurchases"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun noPurchaseSendsNoField() {
        assertNotNull(LiveSession.token(OkHttpClient(), base(), signer))
        assertFalse(server.takeRequest().body.readUtf8().contains("playPurchases"))
    }
}
