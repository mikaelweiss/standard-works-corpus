package dev.openchatui.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.openchatui.models.ChatError
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.RuntimePermissionRequester
import dev.openchatui.ui.foundation.RuntimePermissions
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun ensureMicrophone(context: Context, permissions: RuntimePermissionRequester?) {
    if (RuntimePermissions.ensure(context, listOf(Manifest.permission.RECORD_AUDIO), permissions)) return
    throw ChatError(ChatError.Kind.PermissionDenied, "Microphone permission was not granted")
}

/** Maps the recognizer's RMS reading, from about -2 dB in silence to 10 dB for speech, to 0...1. */
internal fun rmsLevel(rmsdB: Float): Double = ((rmsdB + 2.0) / 12.0).coerceIn(0.0, 1.0)

/**
 * On-device dictation with `android.speech.SpeechRecognizer`. It listens to the microphone itself,
 * so [VoiceController] calls [startListening] and [stopListening] instead of recording a file.
 * Prefers offline recognition when the device has it.
 */
public class AndroidSpeechToTextProvider(
    context: Context,
    private val permissions: RuntimePermissionRequester? = null,
    private val locale: Locale = Locale.getDefault(),
) : SystemDictating {
    override val id: String = "android"
    override val displayName: String = "Android On-Device"

    private val context = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var session: Session? = null

    private class Session {
        val finished = CompletableDeferred<Result<String>>()
        var latest: String = ""

        @Volatile var level: Double = 0.0
    }

    override val inputLevel: Double
        get() = session?.level ?: 0.0

    /** This provider listens live; transcribing a recorded file isn't supported. */
    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription =
        throw ChatError(ChatError.Kind.UnsupportedEndpoint, "AndroidSpeechToTextProvider listens live; call startListening()")

    override suspend fun startListening(options: TranscriptionOptions) {
        ensureMicrophone(context, permissions)
        withContext(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                throw ChatError(ChatError.Kind.NotConfigured, "No speech recognition service is installed")
            }
            cancelListening()
            val current = Session()
            val created = SpeechRecognizer.createSpeechRecognizer(context)
            created.setRecognitionListener(Listener(current))
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, options.languageCode ?: locale.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4_000L)
            }
            recognizer = created
            session = current
            created.startListening(intent)
        }
    }

    override suspend fun stopListening(): Transcription {
        val current = session ?: return Transcription("")
        withContext(Dispatchers.Main) { recognizer?.stopListening() }
        val result = withTimeoutOrNull(6_000) { current.finished.await() } ?: Result.success(current.latest)
        withContext(Dispatchers.Main) { release() }
        val text = result.getOrThrow()
        return Transcription(text.trim(), locale.toLanguageTag())
    }

    override fun cancelListening() {
        session?.finished?.complete(Result.failure(ChatError(ChatError.Kind.Cancelled, "Dictation cancelled")))
        recognizer?.cancel()
        release()
    }

    private fun release() {
        recognizer?.destroy()
        recognizer = null
        session = null
    }

    private class Listener(private val session: Session) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            session.level = rmsLevel(rmsdB)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            session.level = 0.0
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            best(partialResults)?.let { session.latest = it }
        }

        override fun onResults(results: Bundle?) {
            session.finished.complete(Result.success(best(results) ?: session.latest))
        }

        override fun onError(error: Int) {
            val outcome: Result<String> = when (error) {
                // Silence is not a failure: it ends with whatever was heard, often nothing.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Result.success(session.latest)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    Result.failure(ChatError(ChatError.Kind.PermissionDenied, "Speech recognizer lacks microphone permission"))
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                    Result.failure(ChatError(ChatError.Kind.Network, "Speech recognizer error $error"))
                SpeechRecognizer.ERROR_CLIENT -> Result.success(session.latest)
                else -> Result.failure(ChatError(ChatError.Kind.Unknown, "Speech recognizer error $error"))
            }
            session.finished.complete(outcome)
        }

        private fun best(bundle: Bundle?): String? =
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
    }
}

/** On-device speech through `android.speech.tts.TextToSpeech`. Speaks directly instead of returning audio bytes. */
public class AndroidTextToSpeechProvider(
    context: Context,
    /** A specific installed voice name. Takes priority over [languageCode]. */
    private val voiceName: String? = null,
    private val languageCode: String? = null,
) : SystemSpeechPlaying {
    override val id: String = "android"
    override val displayName: String = "Android On-Device"

    private val context = context.applicationContext
    private var engine: TextToSpeech? = null
    private var pending: CompletableDeferred<Unit>? = null
    private val log = OpenChatLog("Voice.AndroidSpeech")

    /** Android speech plays through the system and isn't exported as a file here. */
    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech =
        throw ChatError(ChatError.Kind.UnsupportedEndpoint, "AndroidTextToSpeechProvider speaks directly; call speak()")

    private suspend fun ready(): TextToSpeech {
        engine?.let { return it }
        return withContext(Dispatchers.Main) {
            engine ?: suspendCancellableCoroutine { continuation ->
                var created: TextToSpeech? = null
                created = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        engine = created
                        continuation.resume(created!!)
                    } else {
                        created?.shutdown()
                        continuation.resumeWith(Result.failure(ChatError(ChatError.Kind.NotConfigured, "Text-to-speech engine failed to start: $status")))
                    }
                }
            }
        }
    }

    override suspend fun speak(text: String, options: SpeechOptions) {
        val input = VoiceHttp.requireText(text)
        val tts = ready()
        val done = CompletableDeferred<Unit>()
        val finalId = "openchat-${UUID.randomUUID()}"
        withContext(Dispatchers.Main) {
            stopSpeaking()
            pending = done
            val voice = (options.voiceId ?: voiceName)?.let { name -> tts.voices?.firstOrNull { it.name == name } }
            if (voice != null) {
                tts.voice = voice
            } else {
                (options.languageCode ?: languageCode)?.let { tts.language = Locale.forLanguageTag(it) }
            }
            tts.setSpeechRate((options.speed ?: 1.0).toFloat().coerceIn(0.25f, 4f))
            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == finalId) done.complete(Unit)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        done.complete(Unit)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        done.completeExceptionally(ChatError(ChatError.Kind.Unknown, "Text-to-speech failed"))
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        done.completeExceptionally(ChatError(ChatError.Kind.Unknown, "Text-to-speech failed with code $errorCode"))
                    }
                },
            )
            // Long replies are split so each chunk stays under the engine's input limit.
            val chunks = input.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)
            chunks.forEachIndexed { index, chunk ->
                val id = if (index == chunks.lastIndex) finalId else "$finalId-$index"
                val result = tts.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
                if (result != TextToSpeech.SUCCESS) {
                    log.error("Text-to-speech rejected an utterance: $result")
                    done.completeExceptionally(ChatError(ChatError.Kind.Unknown, "Text-to-speech rejected the text"))
                }
            }
        }
        done.await()
    }

    override fun stopSpeaking() {
        engine?.stop()
        pending?.complete(Unit)
        pending = null
    }

    /** Releases the engine. The provider starts a new one if used again. */
    public fun shutdown() {
        stopSpeaking()
        engine?.shutdown()
        engine = null
    }
}
