package com.witnessrecord.app.live

import java.io.ByteArrayOutputStream

/**
 * Witness Realtime: cuts a stream of encoded frames into the roughly 2-second
 * segments the relay takes. The iOS build's `LiveSegmenter`, except that on iOS
 * Apple's writer does the cutting; here it is done from the encoders' output.
 *
 * It knows nothing about cameras or codecs' objects, only bytes and times, so it
 * can be tested without a phone. The capture side feeds it:
 *
 *  - [setVideoFormat] and (if there is a microphone) [setAudioFormat], when the
 *    encoders report what they are producing;
 *  - [onVideo] and [onAudio] for every encoded frame, in the order they come.
 *
 * The first output is the initialisation segment, sent once every expected
 * track is known. After that a segment is closed at the first keyframe that
 * arrives once [SEGMENT_SECONDS] have gone by, so each one starts with a
 * keyframe and can be decoded on its own.
 *
 * Not thread safe: call it from one thread (or hold a lock).
 */
class LiveSegmenter(
    private val expectsAudio: Boolean,
    private val onSegment: (data: ByteArray, isInit: Boolean, codecs: String?, duration: Double?) -> Unit,
) {
    companion object {
        const val SEGMENT_SECONDS = 2.0

        /**
         * How long a segment must be before the next keyframe may end it. A hair under
         * the nominal 2 s: phone encoders put keyframes at 1.9996 s and the like, and
         * with an exact 2.0 s test every segment would swallow a second keyframe and
         * come out 4 s long (measured on the ZTE).
         */
        const val CUT_AFTER_US = (SEGMENT_SECONDS * 1_000_000).toLong() - 150_000L

        /** One AAC-LC frame is 1024 samples. */
        private const val AAC_FRAME = 1024
    }

    private class VideoFrame(val avcc: ByteArray, val ptsUs: Long, val keyframe: Boolean)
    private class AudioFrame(val data: ByteArray, val ptsUs: Long)

    private var videoConfig: FragmentedMp4Writer.VideoConfig? = null
    private var audioConfig: FragmentedMp4Writer.AudioConfig? = null
    private var writer: FragmentedMp4Writer? = null
    private var sequence = 1

    /** Presentation time of the first video frame: the stream's zero. */
    private var originUs: Long? = null
    private val video = mutableListOf<VideoFrame>()
    private val audio = mutableListOf<AudioFrame>()

    /** Where the last audio segment ended, in samples, to keep the track gapless. */
    private var audioNext: Long? = null
    private var lastVideoDurationUs = 33_333L

    var failed = false
        private set

    /** [csd0] and [csd1] are the encoder's SPS and PPS, as it reports them (start codes allowed). */
    fun setVideoFormat(width: Int, height: Int, csd0: ByteArray, csd1: ByteArray?) {
        if (videoConfig != null) return
        val nals = AnnexB.split(csd0) + (csd1?.let { AnnexB.split(it) } ?: emptyList())
        val sps = nals.firstOrNull { AnnexB.type(it) == AnnexB.SPS }
        val pps = nals.firstOrNull { AnnexB.type(it) == AnnexB.PPS }
        if (sps == null || pps == null || sps.size < 4) {
            failed = true
            return
        }
        videoConfig = FragmentedMp4Writer.VideoConfig(width, height, sps, pps)
        startIfReady()
    }

    fun setAudioFormat(sampleRate: Int, channels: Int, specificConfig: ByteArray) {
        if (audioConfig != null) return
        audioConfig = FragmentedMp4Writer.AudioConfig(sampleRate, channels, specificConfig)
        startIfReady()
    }

    /**
     * Called when audio will not be coming (no permission, no microphone), so the
     * stream starts as video only rather than waiting for a track that never arrives.
     */
    fun giveUpOnAudio() {
        if (audioConfig == null) startIfReady(force = true)
    }

    private fun startIfReady(force: Boolean = false) {
        if (writer != null) return
        val v = videoConfig ?: return
        if (expectsAudio && audioConfig == null && !force) return
        val w = FragmentedMp4Writer(v, if (expectsAudio) audioConfig else null)
        writer = w
        onSegment(w.initSegment(), true, w.codecs, null)
    }

    /** [annexB] is one encoded frame as the encoder gives it: NAL units behind start codes. */
    fun onVideo(annexB: ByteArray, ptsUs: Long, keyframe: Boolean) {
        if (failed || writer == null) return
        val avcc = AnnexB.toAvcc(annexB)
        if (avcc.isEmpty()) return
        val origin = originUs ?: run {
            // The stream starts on a keyframe, or there is nothing to decode it from.
            if (!keyframe) return
            originUs = ptsUs
            ptsUs
        }
        if (keyframe && video.isNotEmpty() && (ptsUs - video.first().ptsUs) >= CUT_AFTER_US) {
            flush(boundaryUs = ptsUs, origin = origin)
        }
        video += VideoFrame(avcc, ptsUs, keyframe)
    }

    fun onAudio(frame: ByteArray, ptsUs: Long) {
        if (failed || writer == null || audioConfig == null || frame.isEmpty()) return
        val origin = originUs ?: return
        if (ptsUs < origin) return // before the video began
        audio += AudioFrame(frame, ptsUs)
    }

    /** Sends whatever is left as a last, shorter segment. */
    fun finish() {
        val origin = originUs ?: return
        if (video.isNotEmpty()) flush(boundaryUs = null, origin = origin)
    }

    private fun flush(boundaryUs: Long?, origin: Long) {
        val w = writer ?: return
        val frames = video.toList()
        video.clear()

        // Each frame lasts until the next one; the last until the boundary, or as long as the one before.
        val videoSamples = frames.mapIndexed { i, f ->
            val nextUs = frames.getOrNull(i + 1)?.ptsUs ?: boundaryUs
            val durationUs = if (nextUs != null) nextUs - f.ptsUs else lastVideoDurationUs
            if (i == frames.lastIndex) lastVideoDurationUs = maxOf(1L, durationUs.coerceAtMost(100_000L))
            FragmentedMp4Writer.Sample(
                f.avcc, ticks(maxOf(1L, durationUs), FragmentedMp4Writer.VideoConfig.TIMESCALE).toInt(), f.keyframe,
            )
        }
        val videoStart = ticks(frames.first().ptsUs - origin, FragmentedMp4Writer.VideoConfig.TIMESCALE)
        val spanUs = (boundaryUs ?: (frames.last().ptsUs + lastVideoDurationUs)) - frames.first().ptsUs

        val ac = audioConfig
        var audioSamples = emptyList<FragmentedMp4Writer.Sample>()
        var audioStart = 0L
        if (expectsAudio && ac != null && audio.isNotEmpty()) {
            val taken = audio.toList()
            audio.clear()
            // Continue where the last segment's audio stopped, so there is no hole and no overlap.
            audioStart = audioNext ?: ticks(taken.first().ptsUs - origin, ac.timescale)
            audioSamples = taken.map { FragmentedMp4Writer.Sample(it.data, AAC_FRAME, keyframe = true) }
            audioNext = audioStart + AAC_FRAME.toLong() * taken.size
        }

        val data = w.mediaSegment(sequence++, videoStart, videoSamples, audioStart, audioSamples)
        onSegment(data, false, null, spanUs / 1_000_000.0)
    }

    private fun ticks(us: Long, timescale: Int): Long = us * timescale / 1_000_000L
}

/** Just enough of H.264's byte-stream format to turn an encoder's output into an MP4's. */
object AnnexB {
    const val SPS = 7
    const val PPS = 8
    private const val AUD = 9

    fun type(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1F

    /** The NAL units in [data], without their start codes. */
    fun split(data: ByteArray): List<ByteArray> {
        val starts = mutableListOf<Pair<Int, Int>>() // (index of start code, its length)
        var i = 0
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    starts += i to 3; i += 3; continue
                }
                if (i + 3 < data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    starts += i to 4; i += 4; continue
                }
            }
            i++
        }
        if (starts.isEmpty()) return if (data.isEmpty()) emptyList() else listOf(data)
        return starts.mapIndexed { n, (at, length) ->
            val from = at + length
            var to = if (n + 1 < starts.size) starts[n + 1].first else data.size
            // A trailing zero belongs to the next start code, not to this unit.
            while (to > from && data[to - 1].toInt() == 0 && n + 1 < starts.size) to--
            data.copyOfRange(from, to)
        }.filter { it.isNotEmpty() }
    }

    /**
     * The frame in MP4's layout: each NAL unit behind a four-byte length. The
     * parameter sets live in the init segment, and access-unit delimiters are
     * not needed, so both are left out.
     */
    fun toAvcc(frame: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(frame.size + 16)
        for (nal in split(frame)) {
            val kind = type(nal)
            if (kind == SPS || kind == PPS || kind == AUD) continue
            out.write(nal.size ushr 24); out.write(nal.size ushr 16); out.write(nal.size ushr 8); out.write(nal.size)
            out.write(nal)
        }
        return out.toByteArray()
    }
}
