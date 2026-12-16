package com.witnessrecord.app.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.witnessrecord.app.R
import com.witnessrecord.app.model.Transcript
import com.witnessrecord.app.model.TranscriptSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.coroutineContext

/**
 * Turns a recording's audio into a timed transcript, in a language the person
 * chooses. The iOS build's `Transcriber`.
 *
 * Only ever on the phone: the audio of a recording like this should not leave
 * it for the sake of a search index. Android's own recogniser is asked for its
 * on-device model and nothing else, so where a language's pack isn't installed
 * the person is told, and Witness asks for it to be downloaded, rather than
 * quietly falling back to a server.
 *
 * Android 13 is the first version that can recognise from a file, which is
 * what a finished recording is. The audio is fed in short pieces, each
 * recognised on its own and stamped with where it began, so a line of the
 * transcript is accurate to its piece, a few seconds.
 */
object Transcriber {
    class Failure(message: String) : Exception(message)

    /** A language the recogniser can use on the phone. [installed] is false while its pack still has to be downloaded. */
    data class Language(val tag: String, val installed: Boolean) {
        val name: String get() = displayName(tag)
    }

    /** Seconds of audio recognised at a time. */
    const val PIECE_SECONDS = 15.0

    private const val TIMEOUT_MS = 90_000L

    fun displayName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(Locale.getDefault()).replaceFirstChar { it.uppercase() }
    }

    /** Null when this phone can transcribe; otherwise why it can't. */
    fun unavailableReason(context: Context): String? = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
            context.getString(R.string.transcribe_needs_android_13)
        !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ->
            context.getString(R.string.transcribe_no_on_device)
        else -> null
    }

    /** The supported language closest to [tag]: the same one, else the same language in another region, else the first. */
    fun bestMatch(tag: String, available: List<Language>): Language? {
        val wanted = Locale.forLanguageTag(tag)
        return available.firstOrNull { it.tag.equals(tag, ignoreCase = true) }
            ?: available.firstOrNull { Locale.forLanguageTag(it.tag).language == wanted.language }
            ?: available.firstOrNull { it.tag.startsWith("en") }
            ?: available.firstOrNull()
    }

    /** The on-device languages, installed ones first. Empty if the recogniser can't be asked. */
    suspend fun languages(context: Context): List<Language> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || unavailableReason(context) != null) return emptyList()
        return withContext(Dispatchers.Main) { queryLanguages(context) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun queryLanguages(context: Context): List<Language> {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            val support = withTimeoutOrNull(8_000) {
                suspendCancellableCoroutine<RecognitionSupport?> { continuation ->
                    recognizer.checkRecognitionSupport(
                        baseIntent(null), ContextCompat.getMainExecutor(context),
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                                if (continuation.isActive) continuation.resume(recognitionSupport)
                            }

                            override fun onError(error: Int) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        },
                    )
                }
            } ?: return emptyList()
            val installed = support.installedOnDeviceLanguages.toSet()
            val all = (support.installedOnDeviceLanguages + support.supportedOnDeviceLanguages).distinct()
            return all.map { Language(it, it in installed) }
                .sortedWith(compareByDescending<Language> { it.installed }.thenBy { it.name })
        } finally {
            runCatching { recognizer.destroy() }
        }
    }

    /** Asks Android to download a language's on-device pack. It arrives in the background. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    suspend fun requestDownload(context: Context, tag: String) {
        if (unavailableReason(context) != null) return
        withContext(Dispatchers.Main) {
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            try {
                recognizer.triggerModelDownload(baseIntent(tag))
            } finally {
                // The download carries on in the system's recogniser service.
                Handler(Looper.getMainLooper()).postDelayed({ runCatching { recognizer.destroy() } }, 2_000)
            }
        }
    }

    /**
     * Transcribes [audio]. [progress] gets 0..1 as pieces finish. Throws
     * [Failure] with a message fit to show, or a cancellation if the caller's
     * job is cancelled.
     */
    suspend fun transcribe(
        context: Context,
        audio: File,
        language: String,
        progress: (Double) -> Unit,
    ): Transcript {
        unavailableReason(context)?.let { throw Failure(it) }
        val pcm = File(context.cacheDir, "transcribe-${System.nanoTime()}.pcm")
        try {
            val duration = withContext(Dispatchers.IO) {
                val job = coroutineContext[Job]
                try {
                    PcmAudio.decode(audio, pcm) { job?.isActive == false }
                } catch (e: PcmAudio.DecodeFailed) {
                    throw Failure(context.getString(R.string.transcribe_no_audio))
                }
            }
            val segments = mutableListOf<TranscriptSegment>()
            var start = 0.0
            while (start < duration) {
                coroutineContext.ensureActive()
                val length = minOf(PIECE_SECONDS, duration - start)
                val data = withContext(Dispatchers.IO) { PcmAudio.read(pcm, start, length) }
                // A piece with nothing in it (a stretch of silence) costs a
                // recogniser start for nothing, so it is skipped.
                if (!isSilent(data)) {
                    val text = recognize(context, language, data, length)
                    if (text.isNotBlank()) segments += TranscriptSegment(start, text.trim())
                }
                start += PIECE_SECONDS
                progress((start / duration).coerceAtMost(1.0))
            }
            return Transcript(
                localeIdentifier = language,
                createdAt = System.currentTimeMillis(),
                onDevice = true,
                segments = segments,
            )
        } finally {
            pcm.delete()
        }
    }

    /** Whether 16-bit little-endian [pcm] is quiet enough throughout to hold no speech. */
    internal fun isSilent(pcm: ByteArray, threshold: Int = 60): Boolean {
        var i = 0
        while (i + 1 < pcm.size) {
            val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            if (kotlin.math.abs(sample.toShort().toInt()) > threshold) return false
            i += 2
        }
        return true
    }

    private fun baseIntent(language: String?): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (language != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        }

    /** One piece of audio through the recogniser, on the main thread it insists on. */
    private suspend fun recognize(context: Context, language: String, pcm: ByteArray, seconds: Double): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw Failure(context.getString(R.string.transcribe_needs_android_13))
        val result = withTimeoutOrNull(TIMEOUT_MS + (seconds * 1000).toLong()) {
            withContext(Dispatchers.Main) { recognizeOnMain(context, language, pcm) }
        }
        return result ?: throw Failure(context.getString(R.string.transcribe_timed_out))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun recognizeOnMain(context: Context, language: String, pcm: ByteArray): String {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val pipe = ParcelFileDescriptor.createPipe()
        val reading = pipe[0]
        val writing = pipe[1]
        try {
            return suspendCancellableCoroutine { continuation ->
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (continuation.isActive) continuation.resume(text)
                    }

                    override fun onError(error: Int) {
                        if (!continuation.isActive) return
                        when (error) {
                            // Nothing in the piece that sounded like speech: an empty piece, not a failure.
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                continuation.resume("")
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                continuation.resumeWithException(Failure(context.getString(R.string.transcribe_language_missing)))
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                continuation.resumeWithException(Failure(context.getString(R.string.transcribe_permission)))
                            else ->
                                continuation.resumeWithException(Failure(context.getString(R.string.transcribe_failed, error)))
                        }
                    }

                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = baseIntent(language).apply {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, reading)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, PcmAudio.RATE)
                    putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                }
                continuation.invokeOnCancellation {
                    Handler(Looper.getMainLooper()).post { runCatching { recognizer.cancel() } }
                }
                recognizer.startListening(intent)
                // Feeding the pipe blocks once it is full, so it has its own thread.
                thread(name = "transcribe-feed") {
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writing).use { it.write(pcm) }
                    } catch (_: IOException) {
                        // The recogniser stopped reading, which is its own result.
                    }
                }
            }
        } finally {
            runCatching { recognizer.destroy() }
            runCatching { reading.close() }
        }
    }
}
