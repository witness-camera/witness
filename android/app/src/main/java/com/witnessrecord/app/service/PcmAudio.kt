package com.witnessrecord.app.service

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder

/**
 * A recording's audio as the plain 16 kHz, mono, 16-bit samples a speech
 * recogniser takes. Decoded to a file on disk, not memory, since an hour of it
 * is over a hundred megabytes.
 */
object PcmAudio {
    const val RATE = 16_000

    /**
     * Turns audio of any rate and channel count into 16 kHz mono, one buffer
     * at a time. Each output sample is the average of the input it covers,
     * which keeps the high frequencies of a 48 kHz recording from folding back
     * into the speech band the way picking every third sample would.
     */
    class Resampler(
        private val sourceRate: Int,
        private val channels: Int,
        private val sink: (Short) -> Unit,
    ) {
        private val step = sourceRate.toDouble() / RATE
        private var edge = step
        private var position = 0.0
        private var total = 0.0
        private var weight = 0.0

        /** [samples] is interleaved 16-bit audio; [count] is how many entries of it are used. */
        fun write(samples: ShortArray, count: Int) {
            var i = 0
            while (i + channels <= count) {
                var sum = 0
                for (c in 0 until channels) sum += samples[i + c]
                add(sum.toDouble() / channels)
                i += channels
            }
        }

        private fun add(value: Double) {
            var from = position
            val to = position + 1.0
            while (true) {
                val end = minOf(to, edge)
                val w = end - from
                total += value * w
                weight += w
                if (end >= edge - 1e-9) {
                    sink((total / weight).toInt().coerceIn(-32768, 32767).toShort())
                    total = 0.0
                    weight = 0.0
                    edge += step
                }
                from = end
                if (from >= to - 1e-9) break
            }
            position = to
        }
    }

    class DecodeFailed(message: String) : Exception(message)

    /**
     * Decodes [source] into [destination] as little-endian 16 kHz mono PCM and
     * returns its length in seconds.
     */
    fun decode(source: File, destination: File, isCancelled: () -> Boolean = { false }): Double {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var samples = 0L
        try {
            extractor.setDataSource(source.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw DecodeFailed("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            val out = BufferedOutputStream(FileOutputStream(destination), 1 shl 16)
            val bytes = ByteArray(2)
            val resampler = { Resampler(rate, channels) { s ->
                bytes[0] = s.toInt().toByte()
                bytes[1] = (s.toInt() shr 8).toByte()
                out.write(bytes)
                samples++
            } }
            var resample = resampler()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var scratch = ShortArray(0)
            out.use {
                while (!outputDone) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException()
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = codec.getInputBuffer(index)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val changed = codec.outputFormat
                            rate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            float = changed.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                changed.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4 // ENCODING_PCM_FLOAT
                            resample = resampler()
                        }
                        index >= 0 -> {
                            val buffer = codec.getOutputBuffer(index)!!
                            buffer.order(ByteOrder.nativeOrder())
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            if (float) {
                                val floats = buffer.asFloatBuffer()
                                val count = floats.remaining()
                                if (scratch.size < count) scratch = ShortArray(count)
                                for (n in 0 until count) {
                                    scratch[n] = (floats.get() * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                }
                                resample.write(scratch, count)
                            } else {
                                val shorts = buffer.asShortBuffer()
                                val count = shorts.remaining()
                                if (scratch.size < count) scratch = ShortArray(count)
                                shorts.get(scratch, 0, count)
                                resample.write(scratch, count)
                            }
                            codec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
        return samples.toDouble() / RATE
    }

    /** The bytes of [seconds] of PCM starting at [start], or fewer at the end of the file. */
    fun read(file: File, start: Double, seconds: Double): ByteArray {
        java.io.RandomAccessFile(file, "r").use { f ->
            val from = (start * RATE).toLong() * 2
            val length = ((seconds * RATE).toLong() * 2).coerceAtMost((f.length() - from).coerceAtLeast(0))
            val data = ByteArray(length.toInt())
            f.seek(from)
            f.readFully(data)
            return data
        }
    }
}
