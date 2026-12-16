package com.witnessrecord.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Feeds a real H.264 + AAC stream made by ffmpeg through [LiveSegmenter], then
 * has ffmpeg decode what comes out. If a browser's MediaSource would choke on
 * the segments, this is where it shows.
 */
class LiveSegmenterTest {
    private class Segment(val data: ByteArray, val isInit: Boolean, val codecs: String?, val duration: Double?)

    private fun tool(name: String): String? =
        listOf("/opt/homebrew/bin/$name", "/usr/local/bin/$name", "/usr/bin/$name").firstOrNull { File(it).canExecute() }

    private fun run(vararg command: String): Pair<Int, String> {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(120, TimeUnit.SECONDS)
        return process.exitValue() to output
    }

    private class Frame(val annexB: ByteArray, val keyframe: Boolean)

    /** Splits an Annex-B stream into frames: each one ends with its slice NAL. */
    private fun frames(stream: ByteArray): List<Frame> {
        val out = mutableListOf<Frame>()
        var pending = java.io.ByteArrayOutputStream()
        for (nal in AnnexB.split(stream)) {
            pending.write(byteArrayOf(0, 0, 0, 1)); pending.write(nal)
            val kind = AnnexB.type(nal)
            if (kind == 1 || kind == 5) {
                out += Frame(pending.toByteArray(), keyframe = kind == 5)
                pending = java.io.ByteArrayOutputStream()
            }
        }
        return out
    }

    /** ADTS to raw AAC frames, plus the AudioSpecificConfig the header implies. */
    private fun aac(adts: ByteArray): Pair<List<ByteArray>, ByteArray> {
        val frames = mutableListOf<ByteArray>()
        var i = 0
        var config = ByteArray(0)
        while (i + 7 <= adts.size) {
            val length = ((adts[i + 3].toInt() and 3) shl 11) or ((adts[i + 4].toInt() and 0xFF) shl 3) or ((adts[i + 5].toInt() and 0xFF) shr 5)
            val header = if (adts[i + 1].toInt() and 1 == 0) 9 else 7
            if (config.isEmpty()) {
                val objectType = ((adts[i + 2].toInt() and 0xFF) shr 6) + 1
                val rate = (adts[i + 2].toInt() shr 2) and 0xF
                val channels = ((adts[i + 2].toInt() and 1) shl 2) or ((adts[i + 3].toInt() and 0xFF) shr 6)
                val bits = (objectType shl 11) or (rate shl 7) or (channels shl 3)
                config = byteArrayOf((bits shr 8).toByte(), bits.toByte())
            }
            frames += adts.copyOfRange(i + header, i + length)
            i += length
        }
        return frames to config
    }

    private fun segmentsFor(withAudio: Boolean, seconds: Int = 7): Pair<List<Segment>, Int>? {
        val ffmpeg = tool("ffmpeg") ?: return null
        val dir = File.createTempFile("live", "").apply { delete(); mkdirs() }
        val h264 = File(dir, "v.h264")
        val adts = File(dir, "a.aac")
        val (code, log) = run(
            ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30", "-t", "$seconds",
            "-c:v", "libx264", "-profile:v", "high", "-bf", "0", "-g", "30", "-sc_threshold", "0",
            "-x264-params", "slices=1:repeat-headers=1", "-f", "h264", h264.path,
        )
        assumeTrue("ffmpeg could not make a test stream: $log", code == 0)
        if (withAudio) {
            val (c2, l2) = run(
                ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100", "-t", "$seconds",
                "-ac", "1", "-c:a", "aac", "-f", "adts", adts.path,
            )
            assumeTrue("ffmpeg could not make test audio: $l2", c2 == 0)
        }
        val video = frames(h264.readBytes())
        val segments = mutableListOf<Segment>()
        val segmenter = LiveSegmenter(expectsAudio = withAudio) { data, isInit, codecs, duration ->
            segments += Segment(data, isInit, codecs, duration)
        }
        val sps = AnnexB.split(video.first().annexB).first { AnnexB.type(it) == AnnexB.SPS }
        val pps = AnnexB.split(video.first().annexB).first { AnnexB.type(it) == AnnexB.PPS }
        segmenter.setVideoFormat(640, 360, byteArrayOf(0, 0, 0, 1) + sps, byteArrayOf(0, 0, 0, 1) + pps)
        var audio = emptyList<ByteArray>()
        if (withAudio) {
            val (frames, config) = aac(adts.readBytes())
            audio = frames
            segmenter.setAudioFormat(44_100, 1, config)
        }
        var nextAudio = 0
        video.forEachIndexed { i, frame ->
            val ptsUs = i * 1_000_000L / 30
            while (nextAudio < audio.size && nextAudio * 1024L * 1_000_000 / 44_100 <= ptsUs) {
                segmenter.onAudio(audio[nextAudio], nextAudio * 1024L * 1_000_000 / 44_100)
                nextAudio++
            }
            segmenter.onVideo(frame.annexB, ptsUs, frame.keyframe)
        }
        segmenter.finish()
        File(dir, "out.mp4").writeBytes(segments.fold(ByteArray(0)) { acc, s -> acc + s.data })
        return segments to video.size
    }

    private fun outFile(segments: List<Segment>): File =
        File.createTempFile("live-out", ".mp4").apply { writeBytes(segments.fold(ByteArray(0)) { acc, s -> acc + s.data }) }

    private fun decodes(file: File): String {
        val ffmpeg = tool("ffmpeg")!!
        val (_, log) = run(ffmpeg, "-v", "error", "-i", file.path, "-f", "null", "-")
        return log.trim()
    }

    @Test fun initThenTwoSecondSegmentsStartingOnKeyframes() {
        val (segments, frameCount) = segmentsFor(withAudio = true) ?: return assumeTrue("no ffmpeg", false)
        assertTrue(segments.first().isInit)
        assertTrue(segments.first().codecs!!.startsWith("avc1.64"))
        assertTrue(segments.first().codecs!!.endsWith(",mp4a.40.2"))
        val media = segments.drop(1)
        assertEquals(4, media.size) // 7 s: 2 + 2 + 2 + 1
        assertTrue(media.dropLast(1).all { kotlin.math.abs(it.duration!! - 2.0) < 0.05 })
        assertEquals(7.0, media.sumOf { it.duration!! }, 0.1)
        assertTrue(frameCount in 209..211)
    }

    @Test fun whatComesOutDecodesWithoutErrors() {
        val (segments, _) = segmentsFor(withAudio = true) ?: return assumeTrue("no ffmpeg", false)
        val file = outFile(segments)
        assertEquals("", decodes(file))
    }

    @Test fun probeSeesTheRightStreams() {
        val ffprobe = tool("ffprobe") ?: return assumeTrue("no ffprobe", false)
        val (segments, frameCount) = segmentsFor(withAudio = true) ?: return assumeTrue("no ffmpeg", false)
        val file = outFile(segments)
        val (_, json) = run(
            ffprobe, "-v", "error", "-count_packets", "-show_entries",
            "stream=codec_name,width,height,nb_read_packets,sample_rate,channels", "-of", "csv=p=0", file.path,
        )
        val lines = json.trim().lines()
        assertTrue("video line in: $json", lines.any { it.startsWith("h264,640,360") && it.endsWith(",$frameCount") })
        assertTrue("audio line in: $json", lines.any { it.startsWith("aac,44100,1") })
    }

    @Test fun everySegmentStartsWithAKeyframe() {
        val ffprobe = tool("ffprobe") ?: return assumeTrue("no ffprobe", false)
        val (segments, _) = segmentsFor(withAudio = false) ?: return assumeTrue("no ffmpeg", false)
        // Each media segment decodes by itself, behind the init.
        val init = segments.first().data
        for (media in segments.drop(1)) {
            val file = File.createTempFile("live-seg", ".mp4").apply { writeBytes(init + media.data) }
            assertEquals("segment decodes alone", "", decodes(file))
            val (_, flags) = run(ffprobe, "-v", "error", "-select_streams", "v", "-show_entries", "packet=flags", "-of", "csv=p=0", file.path)
            assertTrue("first packet is a keyframe: $flags", flags.trim().lines().first().startsWith("K"))
        }
    }

    @Test fun videoOnlyWorksWhenThereIsNoMicrophone() {
        val (segments, _) = segmentsFor(withAudio = false) ?: return assumeTrue("no ffmpeg", false)
        assertFalse(segments.first().codecs!!.contains("mp4a"))
        assertEquals("", decodes(outFile(segments)))
    }

    @Test fun theStreamWaitsForTheAudioFormatBeforeSendingTheInit() {
        val sent = mutableListOf<Boolean>()
        val segmenter = LiveSegmenter(expectsAudio = true) { _, isInit, _, _ -> sent += isInit }
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x28, 0x01)
        val pps = byteArrayOf(0x68, 0x01)
        segmenter.setVideoFormat(640, 360, byteArrayOf(0, 0, 0, 1) + sps, byteArrayOf(0, 0, 0, 1) + pps)
        assertTrue(sent.isEmpty())
        segmenter.setAudioFormat(44_100, 1, byteArrayOf(0x12, 0x08))
        assertEquals(listOf(true), sent)
    }

    @Test fun noMicrophoneStartsTheInitAsVideoOnly() {
        val sent = mutableListOf<String?>()
        val segmenter = LiveSegmenter(expectsAudio = true) { _, _, codecs, _ -> sent += codecs }
        segmenter.setVideoFormat(
            640, 360, byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0x01), byteArrayOf(0, 0, 0, 1, 0x68, 0x01),
        )
        segmenter.giveUpOnAudio()
        assertEquals(1, sent.size)
        assertFalse(sent.single()!!.contains("mp4a"))
    }

    /**
     * The ZTE's encoder puts keyframes every 1.9996 s, not 2.0. Cutting only at
     * a keyframe 2.0 s or more after the last cut made every segment span two of them.
     */
    @Test fun keyframesJustUnderTwoSecondsStillCutEverySegment() {
        val durations = mutableListOf<Double?>()
        val segmenter = LiveSegmenter(expectsAudio = false) { _, isInit, _, duration -> if (!isInit) durations += duration }
        segmenter.setVideoFormat(
            640, 360, byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0x01), byteArrayOf(0, 0, 0, 1, 0x68, 0x01),
        )
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
        val delta = byteArrayOf(0, 0, 0, 1, 0x41, 1, 2, 3)
        val frameUs = 33_333L
        for (n in 0 until 30 * 12) {
            val keyframe = n % 60 == 0 // 60 frames of 33.333 ms is 1.99998 s; jitter it under
            val pts = n * frameUs - (n / 60) * 400L
            segmenter.onVideo(if (keyframe) idr else delta, pts, keyframe)
        }
        segmenter.finish()
        // 12 s of video: five or six segments of about 2 s, never one of 4.
        assertTrue(durations.toString(), durations.size >= 5)
        assertTrue(durations.toString(), durations.dropLast(1).all { it!! in 1.8..2.2 })
    }

    @Test fun annexBSplitsOnThreeAndFourByteStartCodes() {
        val data = byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 9)
        val nals = AnnexB.split(data)
        assertEquals(listOf(7, 8, 5), nals.map { AnnexB.type(it) })
        assertEquals(listOf<Byte>(0x67, 1, 2), nals[0].toList())
    }

    @Test fun parameterSetsAreLeftOutOfTheSamplesAndLengthsAreFourBytes() {
        val frame = byteArrayOf(0, 0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2, 0, 0, 0, 1, 0x65, 7, 7, 7)
        assertEquals(listOf<Byte>(0, 0, 0, 4, 0x65, 7, 7, 7), AnnexB.toAvcc(frame).toList())
    }
}
