package com.witnessrecord.app.live

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Writes the two kinds of piece a live stream is made of: one initialisation
 * segment (what the codecs are) and then media segments of a couple of seconds
 * each (`moof` + `mdat`), the way Apple's HLS writer does on iOS, so the same
 * web viewer plays both.
 *
 * Android's `MediaMuxer` can only write a finished file, not fragments, hence
 * this. It does only what a live stream needs: one H.264 track, optionally one
 * AAC track, no edit lists, no B-frames (every sample is decoded in the order
 * it is shown, which the live encoder is set up to guarantee).
 */
class FragmentedMp4Writer(
    private val video: VideoConfig,
    private val audio: AudioConfig?,
) {
    class VideoConfig(
        val width: Int,
        val height: Int,
        /** The sequence parameter set NAL unit, without a start code. */
        val sps: ByteArray,
        /** The picture parameter set NAL unit, without a start code. */
        val pps: ByteArray,
    ) {
        companion object {
            const val TIMESCALE = 90_000
        }
    }

    class AudioConfig(
        val sampleRate: Int,
        val channels: Int,
        /** The AudioSpecificConfig the AAC encoder reported. */
        val specificConfig: ByteArray,
    ) {
        /** Audio ticks are one per sample. */
        val timescale: Int get() = sampleRate
    }

    /** One encoded frame. [duration] is in the track's own timescale. */
    class Sample(val data: ByteArray, val duration: Int, val keyframe: Boolean = true)

    /** RFC 6381 codecs string for the viewer's MediaSource, read from the SPS so it matches what the encoder chose. */
    val codecs: String
        get() {
            val avc = "avc1.%02x%02x%02x".format(video.sps[1], video.sps[2], video.sps[3])
            return if (audio != null) "$avc,mp4a.40.2" else avc
        }

    // ---------------------------------------------------------------- init segment

    fun initSegment(): ByteArray {
        val ftyp = box("ftyp", ascii("isom"), int(0x200), ascii("isom"), ascii("iso6"), ascii("avc1"), ascii("mp41"))
        val tracks = mutableListOf(videoTrack())
        val trex = mutableListOf(trex(VIDEO_TRACK))
        if (audio != null) {
            tracks += audioTrack(audio)
            trex += trex(AUDIO_TRACK)
        }
        val moov = box("moov", mvhd(if (audio != null) 3 else 2), *tracks.toTypedArray(), box("mvex", *trex.toTypedArray()))
        return ftyp + moov
    }

    private fun mvhd(nextTrack: Int): ByteArray = fullBox(
        "mvhd", 0, 0,
        int(0), int(0), int(1000), int(0),
        int(0x00010000), short(0x0100), short(0), int(0), int(0),
        matrix(), ByteArray(24), int(nextTrack),
    )

    private fun matrix(): ByteArray =
        int(0x00010000) + int(0) + int(0) + int(0) + int(0x00010000) + int(0) + int(0) + int(0) + int(0x40000000)

    private fun tkhd(trackID: Int, volume: Int, width: Int, height: Int): ByteArray = fullBox(
        "tkhd", 0, 7,
        int(0), int(0), int(trackID), int(0), int(0),
        int(0), int(0), short(0), short(0), short(volume), short(0),
        matrix(), int(width shl 16), int(height shl 16),
    )

    private fun mdhd(timescale: Int): ByteArray =
        fullBox("mdhd", 0, 0, int(0), int(0), int(timescale), int(0), short(0x55C4), short(0))

    private fun hdlr(type: String, name: String): ByteArray =
        fullBox("hdlr", 0, 0, int(0), ascii(type), ByteArray(12), (name + "\u0000").toByteArray())

    private fun emptyStbl(sampleEntry: ByteArray): ByteArray = box(
        "stbl",
        fullBox("stsd", 0, 0, int(1), sampleEntry),
        fullBox("stts", 0, 0, int(0)),
        fullBox("stsc", 0, 0, int(0)),
        fullBox("stsz", 0, 0, int(0), int(0)),
        fullBox("stco", 0, 0, int(0)),
    )

    private fun dinf(): ByteArray = box("dinf", fullBox("dref", 0, 0, int(1), fullBox("url ", 0, 1)))

    private fun videoTrack(): ByteArray {
        val minf = box("minf", fullBox("vmhd", 0, 1, short(0), short(0), short(0), short(0)), dinf(), emptyStbl(avc1()))
        return box(
            "trak",
            tkhd(VIDEO_TRACK, 0, video.width, video.height),
            box("mdia", mdhd(VideoConfig.TIMESCALE), hdlr("vide", "Witness video"), minf),
        )
    }

    private fun audioTrack(config: AudioConfig): ByteArray {
        val minf = box("minf", fullBox("smhd", 0, 0, short(0), short(0)), dinf(), emptyStbl(mp4a(config)))
        return box(
            "trak",
            tkhd(AUDIO_TRACK, 0x0100, 0, 0),
            box("mdia", mdhd(config.timescale), hdlr("soun", "Witness audio"), minf),
        )
    }

    private fun trex(trackID: Int): ByteArray = fullBox("trex", 0, 0, int(trackID), int(1), int(0), int(0), int(0))

    private fun avc1(): ByteArray = box(
        "avc1",
        ByteArray(6), short(1), short(0), short(0), ByteArray(12),
        short(video.width), short(video.height),
        int(0x00480000), int(0x00480000), int(0), short(1), ByteArray(32), short(0x0018), short(-1),
        avcC(),
    )

    private fun avcC(): ByteArray {
        val profile = video.sps[1].toInt() and 0xFF
        val out = ByteArrayOutputStream()
        out.write(1)
        out.write(video.sps[1].toInt())
        out.write(video.sps[2].toInt())
        out.write(video.sps[3].toInt())
        out.write(0xFF) // four-byte NAL lengths
        out.write(0xE1) // one SPS
        out.write(short(video.sps.size)); out.write(video.sps)
        out.write(1) // one PPS
        out.write(short(video.pps.size)); out.write(video.pps)
        // The high profiles carry their chroma format and bit depth here:
        // 4:2:0 and 8-bit, which is all a phone's encoder makes.
        if (profile == 100 || profile == 110 || profile == 122 || profile == 144) {
            out.write(0xFD); out.write(0xF8); out.write(0xF8); out.write(0)
        }
        return box("avcC", out.toByteArray())
    }

    private fun mp4a(config: AudioConfig): ByteArray = box(
        "mp4a",
        ByteArray(6), short(1), ByteArray(8), short(config.channels), short(16), short(0), short(0),
        int(config.sampleRate shl 16),
        esds(config.specificConfig),
    )

    private fun esds(specificConfig: ByteArray): ByteArray {
        fun descriptor(tag: Int, body: ByteArray): ByteArray {
            require(body.size < 128) { "descriptor too long" }
            return byteArrayOf(tag.toByte(), body.size.toByte()) + body
        }
        val decoderSpecific = descriptor(0x05, specificConfig)
        val decoderConfig = descriptor(
            0x04,
            byteArrayOf(0x40, 0x15) + byteArrayOf(0, 0, 0) + int(0) + int(0) + decoderSpecific,
        )
        val sl = descriptor(0x06, byteArrayOf(0x02))
        val es = descriptor(0x03, short(0) + byteArrayOf(0) + decoderConfig + sl)
        return fullBox("esds", 0, 0, es)
    }

    // -------------------------------------------------------------- media segment

    /**
     * One media segment. [videoStart] and [audioStart] are where each track's
     * first sample sits on the stream's clock, in that track's timescale: they
     * are what keep a segment in place if the one before it never arrived.
     */
    fun mediaSegment(
        sequence: Int,
        videoStart: Long, videoSamples: List<Sample>,
        audioStart: Long, audioSamples: List<Sample>,
    ): ByteArray {
        val parts = mutableListOf<Part>()
        if (videoSamples.isNotEmpty()) parts += Part(VIDEO_TRACK, videoStart, videoSamples, withKeyframes = true)
        if (audio != null && audioSamples.isNotEmpty()) parts += Part(AUDIO_TRACK, audioStart, audioSamples, withKeyframes = false)

        // The size of the moof doesn't depend on the offsets inside it, so it
        // is measured with placeholders and then written again with the real ones.
        val measured = moof(sequence, parts, IntArray(parts.size)).size
        val offsets = IntArray(parts.size)
        var cursor = measured + 8
        parts.forEachIndexed { i, part ->
            offsets[i] = cursor
            cursor += part.samples.sumOf { it.data.size }
        }
        val moof = moof(sequence, parts, offsets)

        val payload = ByteArrayOutputStream()
        parts.forEach { part -> part.samples.forEach { payload.write(it.data) } }
        return moof + box("mdat", payload.toByteArray())
    }

    private class Part(val trackID: Int, val start: Long, val samples: List<Sample>, val withKeyframes: Boolean)

    private fun moof(sequence: Int, parts: List<Part>, offsets: IntArray): ByteArray {
        val trafs = parts.mapIndexed { i, part -> traf(part, offsets[i]) }
        return box("moof", fullBox("mfhd", 0, 0, int(sequence)), *trafs.toTypedArray())
    }

    private fun traf(part: Part, dataOffset: Int): ByteArray {
        // default-base-is-moof: offsets are measured from the start of the moof.
        val tfhd = fullBox("tfhd", 0, 0x020000, int(part.trackID))
        val tfdt = fullBox("tfdt", 1, 0, long(part.start))
        val flags = if (part.withKeyframes) 0x000F01 else 0x000701
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeInt(part.samples.size)
        data.writeInt(dataOffset)
        for (sample in part.samples) {
            data.writeInt(sample.duration)
            data.writeInt(sample.data.size)
            data.writeInt(if (sample.keyframe) 0x02000000 else 0x01010000)
            if (part.withKeyframes) data.writeInt(0) // composition offset: shown as decoded
        }
        return box("traf", tfhd, tfdt, fullBox("trun", 0, flags, out.toByteArray()))
    }

    // -------------------------------------------------------------------- bytes

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val out = ByteArrayOutputStream(size)
        out.write(int(size)); out.write(ascii(type))
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun fullBox(type: String, version: Int, flags: Int, vararg parts: ByteArray): ByteArray =
        box(type, byteArrayOf(version.toByte(), (flags shr 16).toByte(), (flags shr 8).toByte(), flags.toByte()), *parts)

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)
    private fun int(value: Int) = byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
    private fun short(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
    private fun long(value: Long) = int((value shr 32).toInt()) + int(value.toInt())

    companion object {
        private const val VIDEO_TRACK = 1
        private const val AUDIO_TRACK = 2
    }
}
