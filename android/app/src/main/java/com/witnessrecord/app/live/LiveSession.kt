package com.witnessrecord.app.live

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * The relay session. The iOS build's `LiveSession`.
 *
 * The relay takes uploads only with a session token. To get one the phone signs
 * "WS1|session|<time>" with its device key; the relay checks that, decides
 * whether this is a subscriber (iOS sends signed App Store transactions; Android
 * sends its Play purchase tokens, which the relay checks with Google) and meters minutes
 * per account. A phone with no plan is metered by its device key, on the free
 * monthly minutes. Tokens last 12 hours and are reused until shortly before
 * they expire. A phone with no plan also sends a Play Integrity token ([Attester])
 * so the free minutes are once per genuine phone per month, not once per install.
 */
object LiveSession {
    @Serializable
    class Grant(
        val token: String,
        val entitled: Boolean,
        val expires: String,
        val usedSeconds: Double = 0.0,
        val allowanceSeconds: Double = 0.0,
        val remainingSeconds: Double = 0.0,
    ) {
        val expiresAtMillis: Long
            get() = runCatching { Instant.from(DateTimeFormatter.ISO_INSTANT.parse(expires)).toEpochMilli() }.getOrDefault(0L)
    }

    /**
     * Proof that the app and phone are genuine, for the free minutes (Play
     * Integrity on a real phone). Null from [token] means "couldn't get one":
     * the request goes without it and the relay decides.
     */
    interface Attester {
        fun token(requestHash: String): String?
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private var cached: Pair<String, Grant>? = null

    /** The request body: the device key, the time, and the key's signature over both. */
    fun requestBody(
        deviceKey: String, time: String, sig: String,
        transactions: List<String> = emptyList(), integrityToken: String? = null,
        playPurchases: List<String> = emptyList(),
    ): String =
        buildJsonObject {
            put("deviceKey", deviceKey)
            put("time", time)
            put("sig", sig)
            put("transactions", JsonArray(transactions.map { JsonPrimitive(it) }))
            if (integrityToken != null) put("integrityToken", integrityToken)
            if (playPurchases.isNotEmpty()) put("playPurchases", JsonArray(playPurchases.map { JsonPrimitive(it) }))
        }.toString()

    /** The text the device signs to prove it holds its key. */
    fun sessionLine(time: String): ByteArray = "WS1|session|$time".toByteArray(Charsets.UTF_8)

    /**
     * A valid token for [base]: the cached one, or a new one. Blocks on the
     * network, so call it off the main thread. Null if the relay can't be reached
     * or turns the phone down.
     */
    fun token(
        http: OkHttpClient, base: String, signer: LiveUploader.Signer,
        now: () -> Long = System::currentTimeMillis,
        attester: Attester? = null,
        playPurchases: List<String> = emptyList(),
    ): Grant? {
        synchronized(lock) {
            cached?.let { (url, grant) ->
                if (url == base && grant.expiresAtMillis - now() > 10 * 60_000) return grant
            }
        }
        val deviceKey = signer.publicKeyBase64() ?: return null
        val time = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(now()))
        val sig = signer.sign(sessionLine(time)) ?: return null
        // A phone with no plan is on the free minutes and carries the integrity
        // token; a subscriber sends its Play purchase tokens instead, which the
        // relay checks with Google.
        val integrityToken = attester?.token(PlayIntegrity.requestHash(time, deviceKey))
        val request = Request.Builder()
            .url("$base/v1/session")
            .post(requestBody(deviceKey, time, sig, integrityToken = integrityToken, playPurchases = playPurchases).toRequestBody("application/json".toMediaType()))
            .build()
        val grant = runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                json.decodeFromString(Grant.serializer(), response.body?.string().orEmpty())
            }
        }.getOrNull() ?: return null
        synchronized(lock) { cached = base to grant }
        return grant
    }

    /** Forget the token (after a 401, or when purchases change). */
    fun reset() = synchronized(lock) { cached = null }
}
