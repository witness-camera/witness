package com.witnessrecord.app.live

import android.content.Context
import com.witnessrecord.app.BuildConfig
import com.witnessrecord.app.model.EmergencyContact
import com.witnessrecord.app.service.Prefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Adding each other as emergency contacts with one QR scan. The iOS build's
 * `ContactExchange`, byte for byte on the wire.
 *
 * Alice's phone shows `https://<relay>/c/<code>#v=1&n=…&e=…&p=…&h=…&x=…&k=…`:
 * her card and a one-time key, all in the #fragment, which never leaves the
 * phones. Bob scans it and adds her. If he chooses, his app seals his own card
 * with that key and leaves it on the relay under the code (PUT
 * /v1/pair/<code>); Alice's phone collects it (GET) and asks her whether to add
 * him back. The relay only ever holds ciphertext.
 *
 * Wire format: body = AES-256-GCM (12-byte nonce ‖ ciphertext ‖ 16-byte tag),
 * additional data "WC1|<code>", plaintext JSON {"v":1,"n","e","p"?,"h"?,"x"?}.
 * "h"/"x" are the sender's push handle and public key, when their phone has
 * Witness alerts on.
 */
object ContactExchange {

    data class Card(
        val name: String,
        val email: String,
        val phone: String? = null,
        val pushHandle: String? = null,
        val pushKey: String? = null,
    ) {
        val initials: String
            get() = name.trim().split(" ").filter { it.isNotEmpty() }.take(2)
                .joinToString("") { it.first().uppercase() }

        /** Cards come from QR codes anyone can print, so they're bounded and checked. */
        val isValid: Boolean
            get() {
                val n = name.trim()
                val e = email.trim()
                return n.isNotEmpty() && n.length <= 80 &&
                    e.length <= 254 && e.contains("@") && !e.startsWith("@") && !e.endsWith("@") && !e.contains(" ") &&
                    (phone ?: "").length <= 32 &&
                    (pushHandle ?: "").length <= 40 && (pushKey ?: "").length <= 100
            }

        /** Both halves present and well formed, or neither is used. */
        val push: Pair<String, String>?
            get() {
                val h = pushHandle ?: return null
                val k = pushKey ?: return null
                if (!HANDLE.matches(h) || !PUBKEY.matches(k)) return null
                return h to k
            }

        fun asContact(): EmergencyContact = EmergencyContact.newContact(
            name.trim(), email.trim(), phone?.trim()?.takeIf { it.isNotEmpty() },
        ).copy(pushHandle = push?.first, pushKey = push?.second)
    }

    @Serializable
    private data class Wire(
        val v: Int = 1,
        val n: String,
        val e: String,
        val p: String? = null,
        val h: String? = null,
        val x: String? = null,
    )

    private val HANDLE = Regex("^[A-Za-z0-9_-]{22}$")
    private val PUBKEY = Regex("^[A-Za-z0-9_-]{80,100}$")
    private val CODE = Regex("^[A-Za-z0-9_-]{22}$")
    // encodeDefaults: iOS requires "v" to be present.
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    // MARK: Your own card

    private const val MY_CARD_KEY = "contactExchange.myCard"
    private const val INCLUDE_PHONE_KEY = "contactExchange.includePhone"

    @Serializable
    private data class Stored(val name: String, val email: String, val phone: String? = null)

    var myCard: Card?
        get() = Prefs.getString(MY_CARD_KEY)?.let { raw ->
            runCatching { json.decodeFromString<Stored>(raw) }.getOrNull()?.let { Card(it.name, it.email, it.phone) }
        }
        set(value) = Prefs.setString(MY_CARD_KEY, value?.let { json.encodeToString(Stored(it.name, it.email, it.phone)) })

    /** Off by default: a phone number is only shared when the person asks. */
    var includePhone: Boolean
        get() = Prefs.getBool(INCLUDE_PHONE_KEY, false)
        set(value) = Prefs.setBool(INCLUDE_PHONE_KEY, value)

    /** The card as it is actually shared: push details once registered, phone only if switched on. */
    val sharedCard: Card?
        get() {
            var card = myCard?.takeIf { it.isValid } ?: return null
            val handle = PushBox.handle
            val key = PushBox.publicKeyIfExists
            if (handle != null && key != null) card = card.copy(pushHandle = handle, pushKey = key)
            if (!includePhone || card.phone.isNullOrBlank()) card = card.copy(phone = null)
            return card
        }

    val isAvailable: Boolean get() = RealtimeSettings.relayBaseUrl != null

    // MARK: Offer (the QR you show)

    class Offer(val code: String, val key: ByteArray, val relay: String, val url: String)

    fun makeOffer(card: Card): Offer? {
        val relay = RealtimeSettings.relayBaseUrl ?: return null
        val code = b64u(randomBytes(16))
        val key = randomBytes(32)
        val items = mutableListOf("v" to "1", "n" to card.name, "e" to card.email)
        card.phone?.takeIf { it.isNotEmpty() }?.let { items += "p" to it }
        card.push?.let { (h, x) -> items += "h" to h; items += "x" to x }
        items += "k" to b64u(key)
        // Form encoding: a space becomes "+", a literal plus "%2B" - what the
        // iOS parser expects.
        val fragment = items.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        return Offer(code, key, relay, "${relay.trimEnd('/')}/c/$code#$fragment")
    }

    /** Collects a reply to this offer, if one has arrived. */
    fun fetchReply(offer: Offer): Card? {
        val req = Request.Builder().url(pairUrl(offer.relay, offer.code)).header("Cache-Control", "no-cache").build()
        val body = http.newCall(req).execute().use { resp ->
            if (resp.code != 200) return null
            resp.body?.bytes()?.takeIf { it.isNotEmpty() } ?: return null
        }
        val plain = open(body, offer.key, "WC1|${offer.code}") ?: return null
        val wire = runCatching { json.decodeFromString<Wire>(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return null
        return Card(wire.n, wire.e, wire.p?.takeIf { it.isNotEmpty() }, wire.h, wire.x).takeIf { it.isValid }
    }

    /**
     * Keeps a code open on the relay for 30 days (instead of 10 minutes), so a
     * link sent by email or message can be answered later. Signed-in apps only.
     */
    fun hold(offer: Offer, sessionToken: String): Boolean {
        val req = Request.Builder().url(pairUrl(offer.relay, offer.code) + "/hold")
            .header("Authorization", "Bearer $sessionToken")
            .post(ByteArray(0).toRequestBody(null)).build()
        return runCatching { http.newCall(req).execute().use { it.code == 204 } }.getOrDefault(false)
    }

    // MARK: Incoming (a QR you scanned, or a link you opened)

    class Incoming(val card: Card, val code: String, val key: ByteArray, val relay: String)

    /** Accepts only contact links on a Witness relay with a complete card. */
    fun parse(raw: String?): Incoming? {
        if (raw.isNullOrBlank() || raw.length > 4096) return null
        var uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (uri.scheme == "witnessrecord" && uri.host == "contact") {
            val inner = queryValue(uri.rawQuery, "u") ?: return null
            uri = runCatching { URI(inner) }.getOrNull() ?: return null
        }
        val host = uri.host?.lowercase() ?: return null
        val configured = RealtimeSettings.relayBaseUrl?.let { runCatching { URI(it).host?.lowercase() }.getOrNull() }
        if (!WatchLink.isRelayHost(host, configured, BuildConfig.DEBUG)) return null
        val plainOk = BuildConfig.DEBUG && host in setOf("localhost", "127.0.0.1") && uri.scheme == "http"
        if (uri.scheme != "https" && !plainOk) return null
        val parts = (uri.rawPath ?: "").trim('/').split("/")
        if (parts.size != 2 || parts[0] != "c" || !CODE.matches(parts[1])) return null
        val fragment = uri.rawFragment ?: return null
        val values = fragment.split("&").mapNotNull { pair ->
            val i = pair.indexOf('=')
            if (i <= 0) null else pair.substring(0, i) to
                (runCatching { URLDecoder.decode(pair.substring(i + 1), "UTF-8") }.getOrNull() ?: return@mapNotNull null)
        }.distinctBy { it.first }.toMap()
        if (values["v"] != "1") return null
        val key = b64uDecode(values["k"] ?: "")?.takeIf { it.size == 32 } ?: return null
        val card = Card(values["n"] ?: "", values["e"] ?: "", values["p"]?.takeIf { it.isNotEmpty() }, values["h"], values["x"])
        if (!card.isValid) return null
        val port = if (uri.port != -1) ":${uri.port}" else ""
        return Incoming(card, parts[1], key, "${uri.scheme}://${uri.host}$port")
    }

    /** Sends your card back to the person whose code you scanned. Throws on failure. */
    fun sendReply(card: Card, incoming: Incoming) {
        val push = card.push
        val plain = json.encodeToString(Wire(n = card.name, e = card.email, p = card.phone, h = push?.first, x = push?.second))
        val sealed = seal(plain.toByteArray(Charsets.UTF_8), incoming.key, "WC1|${incoming.code}")
        val req = Request.Builder().url(pairUrl(incoming.relay, incoming.code))
            .put(sealed.toRequestBody("application/octet-stream".toMediaType())).build()
        http.newCall(req).execute().use { if (it.code != 204 && it.code != 200) error("pair reply ${it.code}") }
    }

    // MARK: Saving

    enum class AddResult { ADDED, UPDATED }

    /** Adds the card, or fills in a contact already on the list with the same email. */
    fun add(context: Context, card: Card): AddResult {
        val contacts = EmergencyContact.load(context).toMutableList()
        val email = card.email.trim().lowercase()
        val i = contacts.indexOfFirst { it.email?.trim()?.lowercase() == email }
        if (i >= 0) {
            val old = contacts[i]
            contacts[i] = old.copy(
                name = card.name.trim(),
                phone = card.phone?.takeIf { it.isNotBlank() } ?: old.phone,
                pushHandle = card.push?.first ?: old.pushHandle,
                pushKey = card.push?.second ?: old.pushKey,
            )
            EmergencyContact.save(context, contacts)
            return AddResult.UPDATED
        }
        contacts += card.asContact()
        EmergencyContact.save(context, contacts)
        return AddResult.ADDED
    }

    // MARK: Helpers

    private fun pairUrl(relay: String, code: String) = "${relay.trimEnd('/')}/v1/pair/$code"

    internal fun seal(plain: ByteArray, key: ByteArray, aad: String): ByteArray {
        val nonce = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return nonce + cipher.doFinal(plain)
    }

    internal fun open(box: ByteArray, key: ByteArray, aad: String): ByteArray? = runCatching {
        require(box.size > 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, box, 0, 12))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        cipher.doFinal(box, 12, box.size - 12)
    }.getOrNull()

    private fun queryValue(rawQuery: String?, name: String): String? =
        rawQuery?.split('&')?.firstNotNullOfOrNull { pair ->
            val i = pair.indexOf('=')
            if (i > 0 && pair.substring(0, i) == name) runCatching { URLDecoder.decode(pair.substring(i + 1), "UTF-8") }.getOrNull() else null
        }

    private val random = SecureRandom()
    internal fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    internal fun b64u(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    internal fun b64uDecode(s: String): ByteArray? = runCatching { Base64.getUrlDecoder().decode(s.trimEnd('=')) }.getOrNull()
}
