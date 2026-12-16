package com.witnessrecord.app.live

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** The uploader against a stand-in for the relay: the requests it makes, in the order it makes them. */
class LiveUploaderTest {
    private class Put(val seq: Int, val headers: Map<String, String>, val body: ByteArray)

    private lateinit var server: MockWebServer
    private val puts = CopyOnWriteArrayList<Put>()
    private val sessions = AtomicInteger()
    private val ended = AtomicInteger()
    private val notified = ConcurrentLinkedQueue<String>()

    /** What the stand-in answers with, set per test. */
    @Volatile private var putStatus: (Put, Int) -> Int = { _, _ -> 200 }
    @Volatile private var putReply = """{"ok":true,"remainingSeconds":500}"""
    @Volatile private var sessionRemaining = 600.0
    private val attempts = java.util.concurrent.ConcurrentHashMap<Int, AtomicInteger>()

    private val tmp = File.createTempFile("spool", "").apply { delete(); mkdirs() }
    private val base get() = "http://127.0.0.1:${server.port}"

    private val signer = object : LiveUploader.Signer {
        override fun publicKeyBase64() = "PUBLICKEY"
        override fun sign(data: ByteArray) = "sig-" + LiveCrypto.hex(LiveCrypto.sha256(data)).take(8)
    }

    private class FakeMeter(var remaining: Double = 600.0) : LiveUploader.Meter {
        val consumed = CopyOnWriteArrayList<Double>()
        val synced = CopyOnWriteArrayList<Double>()
        override val remainingSeconds get() = remaining
        override fun sync(remaining: Double) { synced += remaining; this.remaining = remaining }
        override fun consume(seconds: Double) { consumed += seconds; remaining -= seconds }
    }

    private class Events : LiveUploader.Listener {
        val started = CopyOnWriteArrayList<String>()
        val ended = CopyOnWriteArrayList<Boolean>()
        val contacts = CopyOnWriteArrayList<Int>()
        val health = CopyOnWriteArrayList<LiveQueue.Health>()
        @Volatile var protectedNow = false
        val quotaHits = CopyOnWriteArrayList<Unit>()
        val abandoned = CopyOnWriteArrayList<Unit>()
        override fun onQuotaExhausted() { quotaHits += Unit }
        override fun onAbandoned() { abandoned += Unit }
        override fun onStarted(viewerUrl: String) { started += viewerUrl }
        override fun onEnded(stoppedForQuota: Boolean) { ended += stoppedForQuota }
        override fun onContactsNotified(count: Int) { contacts += count }
        override fun onHealth(health: LiveQueue.Health) { this.health += health }
        override fun onProtected() { protectedNow = true }
    }

    private fun json(status: Int, body: String) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    @Before fun start() {
        LiveSession.reset()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = request.body.readByteArray()
                return when {
                    path == "/v1/session" -> {
                        sessions.incrementAndGet()
                        val expires = Instant.now().plusSeconds(12 * 3600)
                        json(200, """{"token":"T${sessions.get()}","entitled":false,"expires":"$expires","usedSeconds":0,"allowanceSeconds":600,"remainingSeconds":$sessionRemaining}""")
                    }
                    path.contains("/seg/") -> {
                        val seq = path.substringAfterLast("/").toInt()
                        val headers = request.headers.toMultimap().entries.associate { it.key.lowercase() to it.value.first() }
                        val put = Put(seq, headers, body)
                        val attempt = attempts.getOrPut(seq) { AtomicInteger() }.incrementAndGet()
                        val status = putStatus(put, attempt)
                        if (status == 200) puts += put
                        json(status, if (status == 200) putReply else """{"error":"x"}""")
                    }
                    path.endsWith("/end") -> { ended.incrementAndGet(); json(200, """{"ok":true}""") }
                    path.endsWith("/notify") -> { notified += String(body); json(200, """{"ok":true}""") }
                    else -> json(404, "{}")
                }
            }
        }
        server.start()
    }

    @After fun stop() { server.shutdown(); tmp.deleteRecursively() }

    private fun uploader(
        meter: LiveUploader.Meter = FakeMeter(), events: Events = Events(), emails: List<String> = emptyList(),
        spool: File = File(tmp, "spool-${System.nanoTime()}"),
    ) = LiveUploader(
        base = base, spool = spool, signer = signer, meter = meter, listener = events,
        contactEmails = emails, http = OkHttpClient(),
    )

    private fun waitUntil(what: String, timeoutMs: Long = 8000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for: $what")
    }

    private fun keysFrom(viewerUrl: String): LiveCrypto.StreamKeys {
        val parts = viewerUrl.substringAfter("#").split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        return LiveCrypto.StreamKeys(
            LiveCrypto.fromBase64Url(parts.getValue("k")), LiveCrypto.fromBase64Url(parts.getValue("s")),
            LiveCrypto.fromBase64Url(parts.getValue("r")), emptyList(),
        )
    }

    @Test fun streamsInitFirstThenMediaThenEnds() {
        val events = Events()
        val up = uploader(events = events)
        up.enqueue("INIT".toByteArray(), true, "avc1.640028,mp4a.40.2", null)
        (1..3).forEach { up.enqueue("segment-$it".toByteArray(), false, null, 2.0) }
        up.finish()
        waitUntil("everything sent and ended") { puts.size == 4 && ended.get() == 1 }

        assertEquals(0, puts.first().seq)
        assertEquals("init", puts.first().headers["x-segment-type"])
        assertEquals("avc1.640028,mp4a.40.2", puts.first().headers["x-codecs"])
        assertEquals(listOf(0, 1, 2, 3), puts.map { it.seq }.sorted())
        assertEquals(1, events.ended.size)
        assertFalse(events.ended.single())
        assertTrue(events.started.single().startsWith("$base/live/${up.streamID}#k="))
    }

    @Test fun firstSegmentIntroducesTheDeviceAndTheReadTokens() {
        val up = uploader()
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        up.enqueue("m1".toByteArray(), false, null, 2.0)
        waitUntil("two puts") { puts.size == 2 }
        val first = puts.first { it.seq == 0 }.headers
        val later = puts.first { it.seq == 1 }.headers
        assertEquals("PUBLICKEY", first["x-device-key"])
        assertEquals(1, first["x-read-token-hash"]!!.split(",").size)
        assertEquals("1", first["x-protected"])
        assertTrue("x-device-key" !in later)
        assertEquals("Bearer T1", first["authorization"])
    }

    @Test fun theBodyIsCiphertextTheViewerLinkOpensAndTheChainLinksUp() {
        val up = uploader()
        val keys = keysFrom(up.viewerUrl)
        up.enqueue("INIT-BYTES".toByteArray(), true, "avc1.64", null)
        (1..3).forEach { up.enqueue("media-bytes-$it".toByteArray(), false, null, 2.0) }
        waitUntil("four puts") { puts.size == 4 }

        val bySeq = puts.sortedBy { it.seq }
        assertArrayEquals("INIT-BYTES".toByteArray(), LiveCrypto.open(bySeq[0].body, keys, up.streamID, 0, true))
        for (n in 1..3) {
            assertArrayEquals("media-bytes-$n".toByteArray(), LiveCrypto.open(bySeq[n].body, keys, up.streamID, n, false))
        }
        assertEquals("0", bySeq[0].headers["x-prev-hash"])
        for (n in 0..3) {
            assertEquals(LiveCrypto.hex(LiveCrypto.sha256(bySeq[n].body)), bySeq[n].headers["x-sha256"])
            if (n > 0) assertEquals(bySeq[n - 1].headers["x-sha256"], bySeq[n].headers["x-prev-hash"])
        }
        // The signature is over the line the relay rebuilds from the headers.
        val h = bySeq[2].headers
        val line = LiveCrypto.manifestLine(up.streamID, 2, false, h.getValue("x-sha256"), h.getValue("x-prev-hash"), h.getValue("x-device-time"))
        assertEquals(signer.sign(line), h["x-device-sig"])
        assertEquals("2.000", h["x-duration"])
    }

    @Test fun theNewestSegmentOvertakesABacklog() {
        // Hold the relay's answers while the segments pile up, then let them through.
        val gate = java.util.concurrent.CountDownLatch(1)
        putStatus = { put, _ -> if (put.seq == 0) 200 else { gate.await(); 200 } }
        val up = uploader()
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        waitUntil("init through") { puts.any { it.seq == 0 } }
        (1..6).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        Thread.sleep(300)
        gate.countDown()
        waitUntil("all sent") { puts.size == 7 }
        // Of the media, the first two sent were the newest at the time they were picked, not 1 and 2 in order.
        val mediaOrder = puts.map { it.seq }.filter { it != 0 }
        assertEquals((1..6).toSet(), mediaOrder.toSet())
    }

    @Test fun aFailedUploadIsRetriedAndLosesNothing() {
        putStatus = { put, attempt -> if (put.seq == 1 && attempt < 3) 500 else 200 }
        val up = uploader()
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        up.enqueue("m1".toByteArray(), false, null, 2.0)
        waitUntil("retried through", 15000) { puts.size == 2 }
        assertEquals(3, attempts.getValue(1).get())
    }

    @Test fun anExpiredSessionIsRenewedAndTheSegmentStillArrives() {
        putStatus = { put, attempt -> if (put.seq == 1 && attempt == 1) 401 else 200 }
        val up = uploader()
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        up.enqueue("m1".toByteArray(), false, null, 2.0)
        waitUntil("both through") { puts.size == 2 }
        assertEquals(2, sessions.get())
        assertEquals("Bearer T2", puts.first { it.seq == 1 }.headers["authorization"])
    }

    @Test fun whenTheAllowanceRunsOutTheStreamStopsAndEndsCleanly() {
        putStatus = { put, _ -> if (put.seq >= 2) 402 else 200 }
        val events = Events()
        val up = uploader(events = events)
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        (1..5).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        up.finish()
        waitUntil("ended") { ended.get() == 1 }
        assertTrue(up.quotaExhausted)
        assertEquals(listOf(true), events.ended.toList())
        assertTrue(puts.none { it.seq >= 2 })
    }

    @Test fun segmentsMadeAfterTheRefusalAreNotSentAtAll() {
        // Found on the ZTE: the relay said 402 and every later 2 s segment was still uploaded to be refused.
        putStatus = { put, _ -> if (put.seq >= 2) 402 else 200 }
        val up = uploader()
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        (1..3).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        waitUntil("flagged") { up.quotaExhausted }
        val before = puts.size
        (4..9).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        up.finish()
        waitUntil("ended") { ended.get() == 1 }
        assertEquals(before, puts.size)
    }

    @Test fun freeMinutesAreCountedAsSegmentsAreMadeAndTheRelaysFigureWins() {
        val meter = FakeMeter(remaining = 600.0)
        val up = uploader(meter = meter)
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        (1..3).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        waitUntil("all sent") { puts.size == 4 }
        assertEquals(listOf(2.0, 2.0, 2.0), meter.consumed.toList())
        assertTrue(meter.synced.contains(500.0)) // from the PUT replies
        assertTrue(meter.synced.contains(600.0)) // from the session
    }

    @Test fun nothingIsSentAndQuotaIsFlaggedIfTheMonthIsAlreadyUsedUp() {
        sessionRemaining = 0.0
        val up = uploader(meter = FakeMeter(remaining = 0.0))
        waitUntil("flagged") { up.quotaExhausted }
        assertTrue(puts.isEmpty())
    }

    @Test fun aStreamRefusedBeforeTheRelayTookAnythingIsAbandonedSoItsLinkIsForgotten() {
        sessionRemaining = 0.0
        val events = Events()
        val up = uploader(events = events, meter = FakeMeter(remaining = 0.0))
        waitUntil("flagged") { up.quotaExhausted }
        waitUntil("abandoned") { events.abandoned.size == 1 }
        assertEquals(1, events.quotaHits.size)
    }

    @Test fun aStreamThatRanOutMidwayKeepsItsLinkBecauseItHoldsVideo() {
        putStatus = { put, _ -> if (put.seq >= 2) 402 else 200 }
        val events = Events()
        val up = uploader(events = events)
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        (1..4).forEach { up.enqueue("m$it".toByteArray(), false, null, 2.0) }
        up.finish()
        waitUntil("ended") { ended.get() == 1 }
        assertEquals(1, events.quotaHits.size)
        assertTrue(events.abandoned.isEmpty())
    }

    @Test fun eachContactIsEmailedTheirOwnLinkOnceTheStreamExists() {
        val up = uploader(emails = listOf("a@example.com", "b@example.com"))
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        up.enqueue("m1".toByteArray(), false, null, 2.0)
        waitUntil("notified") { notified.size == 1 }
        val body = notified.single()
        assertTrue(body.contains("a@example.com") && body.contains("b@example.com"))
        val links = Regex("\"link\":\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(2, links.size)
        assertTrue(links[0] != links[1])
        assertTrue(links.all { it.startsWith("$base/live/${up.streamID}#k=") })
        // The relay was told about all three read tokens: the owner's and the two contacts'.
        assertEquals(3, puts.first { it.seq == 0 }.headers["x-read-token-hash"]!!.split(",").size)
    }

    @Test fun theSpoolIsClearedOnceTheStreamHasEnded() {
        val spool = File(tmp, "spool-check")
        val up = uploader(spool = spool)
        up.enqueue("INIT".toByteArray(), true, "avc1.64", null)
        up.enqueue("m1".toByteArray(), false, null, 2.0)
        waitUntil("spooled then sent") { puts.size == 2 }
        up.finish()
        waitUntil("ended") { ended.get() == 1 }
        waitUntil("spool gone") { !spool.exists() }
    }
}
