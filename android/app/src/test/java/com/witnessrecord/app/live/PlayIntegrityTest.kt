package com.witnessrecord.app.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Instant

class PlayIntegrityTest {
    private lateinit var server: MockWebServer

    private val signer = object : LiveUploader.Signer {
        override fun publicKeyBase64() = "KEY"
        override fun sign(data: ByteArray) = "SIG"
    }

    @Before fun start() {
        LiveSession.reset()
        server = MockWebServer().also { it.start() }
        val expires = Instant.now().plusSeconds(12 * 3600)
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"token":"T","entitled":false,"expires":"$expires"}"""))
    }

    @After fun stop() { server.shutdown() }

    private fun base() = server.url("/").toString().trimEnd('/')

    /** The relay (LiveServer/src/playintegrity.ts expectedRequestHash) computes the same value; this vector is checked there too. */
    @Test fun requestHashMatchesTheRelay() {
        assertEquals("ad1e248693d2edc8987c2ad50dc9e23ea09a3a7d2267180ed3388900928647f7",
            PlayIntegrity.requestHash("2026-12-05T10:00:00Z", "KEY"))
    }

    @Test fun sessionRequestCarriesTheTokenBoundToItsTimeAndKey() {
        var askedFor: String? = null
        val attester = object : LiveSession.Attester {
            override fun token(requestHash: String): String { askedFor = requestHash; return "INTEGRITY" }
        }
        assertNotNull(LiveSession.token(OkHttpClient(), base(), signer, attester = attester))
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("INTEGRITY", body["integrityToken"]!!.jsonPrimitive.content)
        assertEquals(PlayIntegrity.requestHash(body["time"]!!.jsonPrimitive.content, "KEY"), askedFor)
    }

    @Test fun noTokenMeansTheRequestGoesWithoutOne() {
        val attester = object : LiveSession.Attester { override fun token(requestHash: String): String? = null }
        assertNotNull(LiveSession.token(OkHttpClient(), base(), signer, attester = attester))
        assertFalse(server.takeRequest().body.readUtf8().contains("integrityToken"))
    }

    @Test fun noAttesterSendsNoToken() {
        assertNotNull(LiveSession.token(OkHttpClient(), base(), signer))
        assertFalse(server.takeRequest().body.readUtf8().contains("integrityToken"))
    }

    @Test fun aBuildWithoutACloudProjectGetsNoToken() {
        // PLAY_CLOUD_PROJECT_NUMBER is 0 unless local.properties sets it; either way a unit test has no Play Services.
        assertNull(runCatching { PlayIntegrity.token("h") }.getOrNull())
    }
}
