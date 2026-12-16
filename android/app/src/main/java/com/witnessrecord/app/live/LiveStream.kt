package com.witnessrecord.app.live

import android.media.MediaCodec
import android.media.MediaFormat
import com.witnessrecord.app.capture.EncoderSink
import com.witnessrecord.app.service.EventLogger
import java.io.File
import java.nio.ByteBuffer

/**
 * One live stream, from encoder output to relay: the single object the capture
 * side talks to. It joins the pieces built for Realtime:
 *
 *   encoders -> [videoSink] / [audioSink] -> [LiveSegmenter] -> [LiveUploader] -> relay
 *
 * The sinks are ordinary [EncoderSink]s, so wiring one in is the same as the
 * muxer sink the chunk writer already uses. Nothing here can touch recording:
 * every failure is caught and logged, and a stream that fails just stops.
 *
 * What it needs from capture is an encoder made for live: H.264, about 720p at
 * 1.2 Mbps, a keyframe every 2 seconds (`KEY_I_FRAME_INTERVAL = 2`), no B-frames
 * (`KEY_MAX_B_FRAMES = 0`), and AAC mono at 64 kbps. The recording's own encoder
 * is 1080p and far too heavy to send. Where that encoder gets its frames from
 * is the open question (see `Witness_Realtime_Spec.md`, section 3).
 */
class LiveStream private constructor(
    private val uploader: LiveUploader,
    expectsAudio: Boolean,
) {
    val streamID: String get() = uploader.streamID

    /** The watch link, with the key in its fragment. */
    val viewerUrl: String get() = uploader.viewerUrl

    /** True once the free minutes have run out; capture then stops feeding the stream. */
    val quotaExhausted: Boolean get() = uploader.quotaExhausted

    private val lock = Any()
    private var finished = false
    private var videoSize: Pair<Int, Int> = 0 to 0

    private val segmenter = LiveSegmenter(expectsAudio) { data, isInit, codecs, duration ->
        uploader.enqueue(data, isInit, codecs, duration)
    }

    /** Give this to the live video encoder. */
    val videoSink = object : EncoderSink {
        override fun onFormat(format: MediaFormat) = guarded("video format") {
            synchronized(lock) {
                videoSize = format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT)
                segmenter.setVideoFormat(videoSize.first, videoSize.second, bytes(format, "csd-0"), bytes(format, "csd-1"))
            }
        }

        override fun onSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = guarded("video sample") {
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return@guarded
            val frame = ByteArray(info.size).also { buffer.get(it) }
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            synchronized(lock) { if (!finished && !uploader.quotaExhausted) segmenter.onVideo(frame, info.presentationTimeUs, key) }
        }
    }

    /** Give this to the live audio encoder. */
    val audioSink = object : EncoderSink {
        override fun onFormat(format: MediaFormat) = guarded("audio format") {
            synchronized(lock) {
                segmenter.setAudioFormat(
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    bytes(format, "csd-0"),
                )
            }
        }

        override fun onSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = guarded("audio sample") {
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return@guarded
            val frame = ByteArray(info.size).also { buffer.get(it) }
            synchronized(lock) { if (!finished && !uploader.quotaExhausted) segmenter.onAudio(frame, info.presentationTimeUs) }
        }
    }

    /** No microphone: start the stream as video only. */
    fun giveUpOnAudio() = guarded("audio gave up") { synchronized(lock) { segmenter.giveUpOnAudio() } }

    /** Sends the last partial segment and ends the stream on the relay once everything is delivered. */
    fun finish() = guarded("finish") {
        synchronized(lock) {
            if (finished) return@guarded
            finished = true
            segmenter.finish()
        }
        uploader.finish()
        uploader.close()
    }

    /** The stream never got going (the live encoder couldn't start): let go without ending anything on the relay. */
    fun abandon() = guarded("abandon") {
        synchronized(lock) { finished = true }
        uploader.abandon()
        uploader.close()
    }

    private fun bytes(format: MediaFormat, key: String): ByteArray {
        val buffer = format.getByteBuffer(key) ?: return ByteArray(0)
        return ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
    }

    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (error: Throwable) {
            EventLogger.log("realtime.stream_error", detail = "$what: ${error.message}")
        }
    }

    companion object {
        /**
         * A stream for the recording starting now, or null when this recording
         * doesn't stream (no relay in the build, the person's mode, no minutes left).
         * Decided by [RealtimeSettings.beginRecording], which capture calls first.
         */
        fun startForCurrentRecording(
            spoolRoot: File,
            contactEmails: List<String>,
            expectsAudio: Boolean,
            listener: LiveUploader.Listener = LiveUploader.Listener.None,
        ): LiveStream? {
            if (!RealtimeSettings.activeRecordingStreams) return null
            val base = RealtimeSettings.relayBaseUrl ?: return null
            val emails = if (RealtimeSettings.autoSendLinkToContacts) contactEmails.take(8) else emptyList()
            val protectedListener = object : LiveUploader.Listener by listener {
                override fun onStarted(viewerUrl: String) {
                    // The link carries the key, so it is only ever written down in a debug build.
                    if (com.witnessrecord.app.BuildConfig.DEBUG) EventLogger.log("realtime.debug_link", detail = viewerUrl)
                    listener.onStarted(viewerUrl)
                }

                override fun onProtected() {
                    RealtimeSettings.ProtectedMode.lock()
                    listener.onProtected()
                }
            }
            val uploader = LiveUploader(
                base = base,
                spool = File(spoolRoot, "live-spool/${System.currentTimeMillis()}"),
                signer = LiveSigner,
                meter = RealtimeSettings.FreeMinutes,
                listener = protectedListener,
                contactEmails = emails,
                protectedMode = RealtimeSettings.ProtectedMode.isOn,
                entitled = RealtimeSettings.isEntitled,
                log = { event, detail -> EventLogger.log(event, detail = detail) },
                attester = PlayIntegrity.takeIf { !RealtimeSettings.isEntitled },
                purchaseTokens = { RealtimeSettings.purchaseTokens() },
            )
            return LiveStream(uploader, expectsAudio)
        }
    }
}
