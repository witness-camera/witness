package com.witnessrecord.app.service

import com.witnessrecord.app.model.CaseItem
import com.witnessrecord.app.model.Transcript
import com.witnessrecord.app.model.TranscriptSegment
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun resample(rate: Int, channels: Int, input: ShortArray, chunk: Int = input.size): List<Short> {
        val out = mutableListOf<Short>()
        val resampler = PcmAudio.Resampler(rate, channels) { out += it }
        var i = 0
        while (i < input.size) {
            val n = minOf(chunk, input.size - i)
            resampler.write(input.copyOfRange(i, i + n), n)
            i += n
        }
        return out
    }

    @Test fun resamplingKeepsALevelSignalLevelAndShortensIt() {
        val out = resample(48_000, 1, ShortArray(48_000) { 1000 })
        assertEquals(16_000, out.size)
        assertTrue(out.all { it.toInt() == 1000 })
    }

    @Test fun resamplingAveragesChannelsToMono() {
        val stereo = ShortArray(32_000) { if (it % 2 == 0) 1000 else 3000 }
        val out = resample(16_000, 2, stereo)
        assertEquals(16_000, out.size)
        assertTrue(out.all { it.toInt() == 2000 })
    }

    @Test fun anOddRateStillComesOutAtSixteenKilohertz() {
        val out = resample(44_100, 1, ShortArray(44_100) { 500 })
        assertTrue("got ${out.size}", out.size in 15_999..16_001)
    }

    @Test fun buffersCanBeSplitAnywhere() {
        val input = ShortArray(48_000) { (it % 200 - 100).toShort() }
        assertEquals(resample(48_000, 1, input), resample(48_000, 1, input, chunk = 977))
    }

    @Test fun slowerAudioIsStretchedUp() {
        val out = resample(8_000, 1, ShortArray(8_000) { 700 })
        assertEquals(16_000, out.size)
        assertTrue(out.all { it.toInt() == 700 })
    }

    @Test fun silenceIsRecognisedAndSpeechIsNot() {
        assertTrue(Transcriber.isSilent(ByteArray(3200)))
        val loud = ByteArray(3200).also { it[100] = 0x00; it[101] = 0x20 } // 8192
        assertFalse(Transcriber.isSilent(loud))
        val negative = ByteArray(3200).also { it[10] = 0x00; it[11] = 0xE0.toByte() } // -8192
        assertFalse(Transcriber.isSilent(negative))
    }

    @Test fun anItemWrittenBeforeTranscriptsStillReads() {
        val old = """{"id":"a","kind":"audio","createdAt":1}"""
        assertNull(json.decodeFromString(CaseItem.serializer(), old).transcript)
    }

    @Test fun aTranscriptSurvivesTheLibraryFile() {
        val item = CaseItem(
            id = "a", kind = "audio", createdAt = 1,
            transcript = Transcript("it-IT", 5, true, listOf(TranscriptSegment(0.0, "ciao"), TranscriptSegment(15.0, "come stai"))),
        )
        val back = json.decodeFromString(CaseItem.serializer(), json.encodeToString(CaseItem.serializer(), item))
        assertNotNull(back.transcript)
        assertEquals(item.transcript, back.transcript)
    }

    @Test fun bestMatchPrefersTheSameLanguageInAnotherRegion() {
        val available = listOf(
            Transcriber.Language("en-US", true), Transcriber.Language("it-IT", true), Transcriber.Language("fr-FR", false),
        )
        assertEquals("it-IT", Transcriber.bestMatch("it-CH", available)?.tag)
        assertEquals("fr-FR", Transcriber.bestMatch("fr", available)?.tag)
        assertEquals("en-US", Transcriber.bestMatch("ja-JP", available)?.tag)
        assertNull(Transcriber.bestMatch("en", emptyList()))
    }
}
