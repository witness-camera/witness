package com.witnessrecord.app.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Ships segments to the relay. The iOS build's `LiveUploader`
 * (spec: Witness_Realtime_Spec.md section 9).
 *
 *  - Every segment is sealed, then spooled to disk before upload, so a crash
 *    or a killed app loses nothing that was encoded.
 *  - The init segment goes first, then the newest segment, then the backlog
 *    oldest-first ([LiveQueue]), so viewers stay live and gaps fill in behind.
 *  - Two uploads in flight at most; failures retry with backoff.
 *  - A relay session ([LiveSession]) meters the minutes; with none, nothing
 *    is sent and everything waits in the spool.
 *
 * Whatever goes wrong here stays here: recording and the cloud upload never
 * wait on this class. Every public method returns at once.
 */
class LiveUploader(
    private val base: String,
    private val spool: File,
    private val signer: Signer,
    private val meter: Meter,
    private val listener: Listener = Listener.None,
    private val contactEmails: List<String> = emptyList(),
    private val protectedMode: Boolean = true,
    /** Whether a paid plan is active; only then are minutes not counted against the free allowance. */
    private val entitled: Boolean = false,
    // A segment is a few hundred kilobytes: the connection is given ten idle
    // seconds, not ten seconds in all, so a slow link still gets one through.
    private val http: OkHttpClient = com.witnessrecord.app.service.HttpClients.shared.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS).callTimeout(0, TimeUnit.MILLISECONDS).build(),
    private val log: (event: String, detail: String?) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    /** Proof the app and phone are genuine, sent with the session request for the free minutes. */
    private val attester: LiveSession.Attester? = null,
    private val purchaseTokens: () -> List<String> = { emptyList() },
) {
    /** The device key: its public half to introduce it, and signatures. */
    interface Signer {
        fun publicKeyBase64(): String?
        fun sign(data: ByteArray): String?
    }

    /** The free minutes' counter. */
    interface Meter {
        val remainingSeconds: Double
        fun sync(remaining: Double)
        fun consume(seconds: Double)
    }

    interface Listener {
        fun onStarted(viewerUrl: String) {}
        fun onHealth(health: LiveQueue.Health) {}
        fun onContactsNotified(count: Int) {}
        /** The relay says this stream is protected, so the setting locks on for good. */
        fun onProtected() {}
        fun onEnded(stoppedForQuota: Boolean) {}
        /** The free minutes ran out mid-stream: nothing more is sent, the recording goes on. */
        fun onQuotaExhausted() {}
        /** The stream never got going (the live encoder couldn't start); the watch link was never valid. */
        fun onAbandoned() {}

        object None : Listener
    }

    val streamID: String = LiveCrypto.newStreamID()
    private val streamKeys = LiveCrypto.StreamKeys.make(contacts = contactEmails.size)

    /** The watch link. The key travels only in the `#fragment`, which browsers never send to a server. */
    val viewerUrl: String get() = "$base/live/$streamID#${streamKeys.fragment}"

    /** Set once a free user's monthly minutes run out; the capture side then stops feeding segments. */
    @Volatile var quotaExhausted = false
        private set

    // All state below is touched only on [worker].
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "witness-live-uploader").apply { isDaemon = true }
    }
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "witness-live-session").apply { isDaemon = true } }
    private val queue = LiveQueue()
    private val json = Json { ignoreUnknownKeys = true }
    private var grant: LiveSession.Grant? = null
    private var fetchingSession = false
    private var notifiedContacts = false
    private var nextSeq = 0
    private var prevHash = "0"
    private var lastHealth = LiveQueue.Health.GOOD
    /** True once the relay has accepted anything: before that, the watch link points at nothing. */
    private var anyDelivered = false
    private var endRequested = false
    private var ended = false

    init {
        spool.mkdirs()
        log("realtime.stream_started", streamID)
        listener.onStarted(viewerUrl)
        post { refreshSession() }
    }

    // ---------------------------------------------------------------------- input

    /** Called by the segmenter, in encode order. */
    fun enqueue(data: ByteArray, isInit: Boolean, codecs: String?, duration: Double?) {
        post {
            if (ended) return@post
            // The allowance is used up: nothing more is sent, so nothing more is sealed or spooled
            // (before this, each further segment was uploaded just to be refused with a 402).
            if (quotaExhausted && !isInit) return@post
            val seq = nextSeq++
            val item = runCatching {
                val sealed = LiveCrypto.seal(data, streamKeys, streamID, seq, isInit)
                val sha = LiveCrypto.hex(LiveCrypto.sha256(sealed))
                val time = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(now() / 1000))
                val line = LiveCrypto.manifestLine(streamID, seq, isInit, sha, prevHash, time)
                val item = LiveQueue.Item(seq, isInit, codecs, duration, sha, prevHash, time, signer.sign(line))
                writeSpool(seq, sealed)
                prevHash = sha
                item
            }.getOrElse {
                log("realtime.spool_failed", it.message)
                return@post
            }
            queue.add(item)
            if (!isInit && duration != null && !entitled) {
                meter.consume(duration)
                if (meter.remainingSeconds <= 0) exhaust()
            }
            reportHealth()
            pump()
        }
    }

    /** Sends `end` once everything queued so far has been delivered. */
    fun finish() {
        post { endRequested = true; pump() }
    }

    /** Lets go of the threads once the stream has ended. */
    fun close() {
        later(1_000) { worker.shutdown(); io.shutdown() }
    }

    // ----------------------------------------------------------------- scheduling

    /** Runs on [worker]; quietly nothing once the stream is closed. */
    private fun post(block: () -> Unit) {
        try { worker.execute(block) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun later(delayMs: Long, block: () -> Unit) {
        try { worker.schedule(block, delayMs, TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun spoolFile(seq: Int) = File(spool, "$seq.seg")

    private fun writeSpool(seq: Int, bytes: ByteArray) {
        val partial = File(spool, "$seq.seg.partial")
        partial.writeBytes(bytes)
        if (!partial.renameTo(spoolFile(seq))) throw IOException("could not spool segment $seq")
    }

    /** Gets (or renews) the relay session, then resumes uploading. Runs on [worker]. */
    private var lastSessionError: String? = null

    private fun refreshSession() {
        if (fetchingSession || ended) return
        fetchingSession = true
        io.execute {
            val outcome = runCatching { LiveSession.token(http, base, signer, now, attester, purchaseTokens()) }
            val result = outcome.getOrNull()
            post {
                outcome.exceptionOrNull()?.let { error ->
                    val message = "${error.javaClass.simpleName}: ${error.message}"
                    // Once per distinct failure, not every 3 seconds.
                    if (message != lastSessionError) { lastSessionError = message; log("realtime.session_failed", message) }
                }
                fetchingSession = false
                if (result != null) {
                    grant = result
                    if (!result.entitled && result.remainingSeconds <= 0) exhaust()
                    if (!result.entitled) meter.sync(result.remainingSeconds)
                    pump()
                } else if (!ended) {
                    later(3_000) { refreshSession() }
                }
            }
        }
    }

    private fun pump() {
        val current = grant ?: return
        while (true) {
            val item = queue.next() ?: break
            upload(item, current)
        }
        if (endRequested && !ended && queue.isEmpty) {
            ended = true
            val request = Request.Builder().url("$base/v1/streams/$streamID/end")
                .header("Authorization", "Bearer ${current.token}")
                .post(ByteArray(0).toRequestBody(null)).build()
            http.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cleanUp()
                override fun onResponse(call: Call, response: Response) { response.close(); cleanUp() }
                private fun cleanUp() { spool.deleteRecursively() }
            })
            log("realtime.stream_ended", streamID)
            listener.onEnded(quotaExhausted)
        }
    }

    /** Marks the allowance used up, and says so once. */
    private fun exhaust() {
        if (quotaExhausted) return
        quotaExhausted = true
        listener.onQuotaExhausted()
        // Refused before the relay took a single segment: the link would play nothing, so forget it.
        if (!anyDelivered) listener.onAbandoned()
    }

    /** The stream will never run: tells the listener so it can forget the link, and stops. */
    fun abandon() {
        post {
            ended = true
            listener.onAbandoned()
        }
    }

    private fun reportHealth() {
        val health = queue.health()
        if (health != lastHealth) {
            lastHealth = health
            listener.onHealth(health)
        }
    }

    /** The headers one segment goes with (spec section 6). */
    internal fun headers(item: LiveQueue.Item): Map<String, String> = buildMap {
        put("X-Segment-Type", if (item.isInit) "init" else "media")
        item.codecs?.let { put("X-Codecs", it) }
        item.duration?.let { put("X-Duration", "%.3f".format(java.util.Locale.US, it)) }
        put("X-Sha256", item.sha256)
        put("X-Prev-Hash", item.prevHash)
        put("X-Device-Time", item.deviceTime)
        item.signature?.let { put("X-Device-Sig", it) }
        if (item.seq == 0) {
            signer.publicKeyBase64()?.let { put("X-Device-Key", it) }
            put("X-Read-Token-Hash", streamKeys.readTokenHashes)
            if (protectedMode) put("X-Protected", "1")
        }
    }

    private fun upload(item: LiveQueue.Item, session: LiveSession.Grant) {
        val file = spoolFile(item.seq)
        if (!file.exists()) { queue.dropped(item.seq); return }
        val request = Request.Builder().url("$base/v1/streams/$streamID/seg/${item.seq}")
            .header("Authorization", "Bearer ${session.token}")
            .apply { headers(item).forEach { (k, v) -> header(k, v) } }
            .put(file.asRequestBody("application/octet-stream".toMediaType()))
            .build()
        val started = now()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                post { retry(item) }
            }

            override fun onResponse(call: Call, response: Response) {
                val code = response.code
                val body = response.use { runCatching { it.body?.string() }.getOrNull() }
                post { handle(item, code, body, started) }
            }
        })
    }

    private fun handle(item: LiveQueue.Item, code: Int, body: String?, startedAt: Long) {
        try {
            when {
                code == 200 -> {
                    anyDelivered = true
                    queue.delivered(item.seq)
                    spoolFile(item.seq).delete()
                    val reply = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                    reply?.get("remainingSeconds")?.jsonPrimitive?.doubleOrNull?.let { remaining ->
                        if (grant?.entitled == false) meter.sync(remaining)
                    }
                    if (item.seq == 0) {
                        if (reply?.get("protected")?.jsonPrimitive?.booleanOrNull == true) {
                            listener.onProtected()
                        }
                        notifyContacts()
                    }
                    val seconds = (now() - startedAt) / 1000.0
                    if (seconds > 2.5) log("realtime.slow_segment", "seq ${item.seq} %.1fs".format(java.util.Locale.US, seconds))
                    pump()
                }
                code == 402 -> {
                    // The relay's allowance is used up: stop streaming.
                    queue.dropped(item.seq)
                    exhaust()
                    meter.sync(0.0)
                    queue.dropMedia()
                    pump()
                }
                code == 401 -> {
                    // Session expired or rejected: get a new one and carry on.
                    queue.release(item.seq)
                    LiveSession.reset()
                    grant = null
                    refreshSession()
                }
                code == 409 || code == 403 || code == 413 -> {
                    // Not retryable; drop it so the stream keeps moving.
                    queue.dropped(item.seq)
                    log("realtime.segment_rejected", "seq ${item.seq} HTTP $code")
                    pump()
                }
                else -> retry(item)
            }
        } finally {
            reportHealth()
        }
    }

    private fun retry(item: LiveQueue.Item) {
        val again = queue.failed(item)
        reportHealth()
        val delay = (queue.backoffSeconds(again) * 1000).toLong()
        later(delay) { pump() }
    }

    /**
     * Emails the watch link to every emergency contact with an address, via the
     * relay, as soon as the stream exists there. Once per stream. Each contact
     * gets a link with their own read token.
     */
    private fun notifyContacts() {
        val session = grant ?: return
        if (notifiedContacts || contactEmails.isEmpty()) return
        notifiedContacts = true
        // Contacts added by QR code or link who have Witness also get an
        // in-app alert: the same link, sealed so only their phone can open it.
        val paired = runCatching {
            com.witnessrecord.app.model.EmergencyContact.load(com.witnessrecord.app.WitnessApplication.appContext)
        }.getOrDefault(emptyList())
        val senderName = runCatching { ContactExchange.myCard?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Witness"
        val recipients = JsonArray(
            contactEmails.zip(streamKeys.contactTokens).map { (email, token) ->
                val link = "$base/live/$streamID#${streamKeys.fragment(token)}"
                val contact = paired.firstOrNull { it.email?.trim()?.equals(email.trim(), ignoreCase = true) == true }
                val h = contact?.pushHandle
                val k = contact?.pushKey
                // An alert that can't be sealed never holds up the email.
                val box = if (h != null && k != null) runCatching { PushBox.seal(PushBox.Message(n = senderName, l = link), k, h) }.getOrNull() else null
                buildJsonObject {
                    put("email", email)
                    put("link", link)
                    if (h != null && box != null) put("push", buildJsonObject { put("h", h); put("b", box) })
                }
            }
        )
        val body = buildJsonObject {
            put("recipients", recipients)
            // Email language: the server uses en/de/es/fr/it, else English.
            put("lang", java.util.Locale.getDefault().language)
        }.toString()
        val request = Request.Builder().url("$base/v1/streams/$streamID/notify")
            .header("Authorization", "Bearer ${session.token}")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val count = contactEmails.size
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                log("realtime.contacts_notified", "failed: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                val code = response.use { it.code }
                log("realtime.contacts_notified", "HTTP $code, $count contact(s)")
                listener.onContactsNotified(if (code == 200) count else 0)
            }
        })
    }
}
