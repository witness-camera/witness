package com.witnessrecord.app.live

import android.content.Context
import com.witnessrecord.app.WitnessApplication
import com.witnessrecord.app.model.EmergencyContact
import com.witnessrecord.app.service.EventLogger
import com.witnessrecord.app.service.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit

private val http = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

/** A relay session token for one-off requests (invites, holds, test alerts). Blocking. */
private fun sessionToken(base: String): String? =
    LiveSession.token(
        http, base, LiveSigner,
        attester = PlayIntegrity.takeIf { !RealtimeSettings.isEntitled },
        playPurchases = RealtimeSettings.purchaseTokens(),
    )?.token

/**
 * Lets someone know, by email, that they were just added as an emergency
 * contact, with links to get the app and a one-tap pairing link for instant
 * alerts. The iOS build's `ContactInvite`. Sent through the relay, which caps
 * how often it sends. Best effort: if it fails, the contact still gets the
 * watch link when a stream starts.
 */
object ContactInvite {
    suspend fun send(context: Context, email: String, contactId: String) = withContext(Dispatchers.IO) {
        val address = email.trim()
        val base = RealtimeSettings.relayBaseUrl ?: return@withContext
        if (!address.contains("@")) return@withContext
        val pair = PendingInvites.makeLink(context, contactId)
        val token = sessionToken(base) ?: return@withContext
        val body = buildJsonObject {
            put("email", address)
            put("name", ContactExchange.myCard?.name ?: "")
            put("lang", Locale.getDefault().language)
            if (pair != null) put("pair", pair)
        }.toString()
        val req = Request.Builder().url("$base/v1/contacts/invite")
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val code = runCatching { http.newCall(req).execute().use { it.code } }.getOrDefault(0)
        EventLogger.log("contacts.invite", detail = "HTTP $code, pair ${pair != null}")
    }
}

/**
 * Pairing links sent by email or message, waiting for the other person to
 * open them. The iOS build's `PendingInvites`: the relay holds the code for 30
 * days and the app checks for replies whenever it comes to the foreground. A
 * reply fills in the push details of the contact the link was made for.
 */
object PendingInvites {
    @Serializable
    private data class Item(val code: String, val key: String, val relay: String, val contactId: String, val created: Long)

    private const val STORE_KEY = "contactExchange.pendingInvites"
    private const val LIFETIME_MS = 30L * 86_400_000
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    private var items: List<Item>
        get() = Prefs.getString(STORE_KEY)?.let { raw ->
            runCatching { json.decodeFromString(ListSerializer(Item.serializer()), raw) }.getOrNull()
        }.orEmpty().filter { System.currentTimeMillis() - it.created < LIFETIME_MS }
        set(value) = Prefs.setString(STORE_KEY, json.encodeToString(ListSerializer(Item.serializer()), value))

    /**
     * A link that adds this phone's owner as the other person's contact and
     * pairs the two phones. Null if there's no contact card yet or the relay
     * can't be reached.
     */
    suspend fun makeLink(context: Context, contactId: String): String? = withContext(Dispatchers.IO) {
        PushRegistry.ensureRegistered(context)
        val card = ContactExchange.sharedCard ?: return@withContext null
        val offer = ContactExchange.makeOffer(card) ?: return@withContext null
        val token = sessionToken(offer.relay) ?: return@withContext null
        if (!ContactExchange.hold(offer, token)) return@withContext null
        synchronized(lock) {
            items = items.filter { it.contactId != contactId } +
                Item(offer.code, ContactExchange.b64u(offer.key), offer.relay, contactId, System.currentTimeMillis())
        }
        offer.url
    }

    fun isPending(contactId: String): Boolean = items.any { it.contactId == contactId }

    /** Collects replies that have arrived and turns on alerts for those contacts. */
    suspend fun collect() = withContext(Dispatchers.IO) {
        val context = WitnessApplication.appContext
        for (item in items) {
            val key = ContactExchange.b64uDecode(item.key) ?: continue
            val offer = ContactExchange.Offer(item.code, key, item.relay, item.relay)
            val card = runCatching { ContactExchange.fetchReply(offer) }.getOrNull() ?: continue
            synchronized(lock) {
                val push = card.push
                if (push != null) {
                    val contacts = EmergencyContact.load(context).map { c ->
                        if (c.id != item.contactId) c
                        else c.copy(
                            pushHandle = push.first, pushKey = push.second,
                            phone = c.phone?.takeIf { it.isNotBlank() } ?: card.phone,
                        )
                    }
                    EmergencyContact.save(context, contacts)
                }
                items = items.filter { it.code != item.code }
            }
        }
    }
}

/** Sends a test alert to a contact who gets instant alerts. */
object PushTest {
    suspend fun send(contact: EmergencyContact, fallbackName: String): Boolean = withContext(Dispatchers.IO) {
        val base = RealtimeSettings.relayBaseUrl ?: return@withContext false
        val h = contact.pushHandle ?: return@withContext false
        val k = contact.pushKey ?: return@withContext false
        val name = ContactExchange.myCard?.name?.takeIf { it.isNotBlank() } ?: fallbackName
        val box = PushBox.seal(PushBox.Message(n = name, l = ""), k, h) ?: return@withContext false
        val token = sessionToken(base) ?: return@withContext false
        val body = buildJsonObject { put("h", h); put("b", box) }.toString()
        val req = Request.Builder().url("$base/v1/push/test")
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        runCatching { http.newCall(req).execute().use { it.code == 200 } }.getOrDefault(false)
    }
}
