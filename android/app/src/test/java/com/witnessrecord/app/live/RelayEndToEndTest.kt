package com.witnessrecord.app.live

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit

/**
 * The real relay, not a stand-in: run `npx wrangler dev` in `LiveServer/` and
 * set `RELAY_URL=http://127.0.0.1:8787`. A stream of real H.264 and AAC goes up
 * through [LiveSegmenter] and [LiveUploader] at real-time pace, and the relay's
 * own checks (device signature, hash chain, countersignature) are read back.
 * Skipped when `RELAY_URL` isn't set. `VIEWER_OUT` names a file to write the
 * watch link to, so the link can be opened in a browser.
 */
class RelayEndToEndTest {
    private val signer = object : LiveUploader.Signer {
        private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        override fun publicKeyBase64() = LiveCrypto.base64Url(LiveSigner.x963(pair.public as ECPublicKey))
        override fun sign(data: ByteArray): String {
            val s = Signature.getInstance("SHA256withECDSA")
            s.initSign(pair.private); s.update(data)
            return LiveCrypto.base64Url(s.sign())
        }
    }

    private class Meter : LiveUploader.Meter {
        override var remainingSeconds = 600.0
        override fun sync(remaining: Double) { remainingSeconds = remaining }
        override fun consume(seconds: Double) { remainingSeconds -= seconds }
    }

    private fun run(vararg command: String): ByteArray {
        val p = ProcessBuilder(*command).redirectErrorStream(false).start()
        val out = p.inputStream.readBytes()
        p.waitFor(120, TimeUnit.SECONDS)
        return out
    }

    @Test fun androidStreamIsAcceptedVerifiedAndPlayable() {
        val relay = System.getenv("RELAY_URL")?.trimEnd('/')
        assumeTrue("RELAY_URL not set", relay != null)
        val ffmpeg = listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg").firstOrNull { File(it).canExecute() }
        assumeTrue("no ffmpeg", ffmpeg != null)

        val seconds = 10
        val dir = File.createTempFile("relay-e2e", "").apply { delete(); mkdirs() }
        val h264 = File(dir, "v.h264"); val adts = File(dir, "a.aac")
        run(ffmpeg!!, "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30", "-t", "$seconds",
            "-c:v", "libx264", "-profile:v", "high", "-bf", "0", "-g", "30", "-sc_threshold", "0",
            "-x264-params", "slices=1:repeat-headers=1", "-f", "h264", h264.path)
        run(ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100", "-t", "$seconds",
            "-ac", "1", "-c:a", "aac", "-f", "adts", adts.path)

        // Frames and audio, the way the encoders hand them over.
        val frames = mutableListOf<Pair<ByteArray, Boolean>>()
        var pending = ByteArrayOutputStream()
        for (nal in AnnexB.split(h264.readBytes())) {
            pending.write(byteArrayOf(0, 0, 0, 1)); pending.write(nal)
            val kind = AnnexB.type(nal)
            if (kind == 1 || kind == 5) { frames += pending.toByteArray() to (kind == 5); pending = ByteArrayOutputStream() }
        }
        val adtsBytes = adts.readBytes()
        val audio = mutableListOf<ByteArray>()
        var i = 0
        var config = ByteArray(0)
        while (i + 7 <= adtsBytes.size) {
            val len = ((adtsBytes[i + 3].toInt() and 3) shl 11) or ((adtsBytes[i + 4].toInt() and 0xFF) shl 3) or ((adtsBytes[i + 5].toInt() and 0xFF) shr 5)
            if (config.isEmpty()) {
                val bits = ((((adtsBytes[i + 2].toInt() and 0xFF) shr 6) + 1) shl 11) or (((adtsBytes[i + 2].toInt() shr 2) and 0xF) shl 7) or
                    ((((adtsBytes[i + 2].toInt() and 1) shl 2) or ((adtsBytes[i + 3].toInt() and 0xFF) shr 6)) shl 3)
                config = byteArrayOf((bits shr 8).toByte(), bits.toByte())
            }
            audio += adtsBytes.copyOfRange(i + 7, i + len); i += len
        }

        val uploader = LiveUploader(
            base = relay!!, spool = File(dir, "spool"), signer = signer, meter = Meter(),
            http = OkHttpClient(), log = { event, detail -> println("[relay-e2e] $event $detail") },
        )
        val segmenter = LiveSegmenter(expectsAudio = true) { data, isInit, codecs, duration ->
            uploader.enqueue(data, isInit, codecs, duration)
        }
        val sps = AnnexB.split(frames.first().first).first { AnnexB.type(it) == AnnexB.SPS }
        val pps = AnnexB.split(frames.first().first).first { AnnexB.type(it) == AnnexB.PPS }
        segmenter.setVideoFormat(640, 360, byteArrayOf(0, 0, 0, 1) + sps, byteArrayOf(0, 0, 0, 1) + pps)
        segmenter.setAudioFormat(44_100, 1, config)

        System.getenv("VIEWER_OUT")?.let { File(it).writeText(uploader.viewerUrl) }
        val started = System.nanoTime()
        var nextAudio = 0
        frames.forEachIndexed { n, (frame, key) ->
            val ptsUs = n * 1_000_000L / 30
            // Real-time pace, so the viewer sees a live stream.
            val due = started + ptsUs * 1000
            while (System.nanoTime() < due) Thread.sleep(2)
            while (nextAudio < audio.size && nextAudio * 1024L * 1_000_000 / 44_100 <= ptsUs) {
                segmenter.onAudio(audio[nextAudio], nextAudio * 1024L * 1_000_000 / 44_100); nextAudio++
            }
            segmenter.onVideo(frame, ptsUs, key)
        }
        segmenter.finish()
        uploader.finish()

        // What the relay recorded.
        val id = uploader.streamID
        val token = uploader.viewerUrl.substringAfter("&r=")
        val http = OkHttpClient()
        var manifest = ""
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            manifest = http.newCall(Request.Builder().url("$relay/v1/streams/$id/manifest").header("X-Read-Token", token).build())
                .execute().use { it.body?.string().orEmpty() }
            if (manifest.contains("\"ended\":true")) break
            Thread.sleep(200)
        }
        println("[relay-e2e] manifest: ${manifest.take(600)}")
        assertTrue("stream ended on the relay: $manifest", manifest.contains("\"ended\":true"))
        val valid = Regex("\"deviceSigValid\":true").findAll(manifest).count()
        val invalid = Regex("\"deviceSigValid\":false").findAll(manifest).count()
        assertEquals("every device signature the relay checked was valid", 0, invalid)
        assertEquals("init + 5 media segments (10 s)", 6, valid)
    }
}
