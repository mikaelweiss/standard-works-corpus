package dev.openchatui.voice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.openchatui.models.ChatError
import dev.openchatui.models.OpenChatLog
import dev.openchatui.transports.AuthProvider
import dev.openchatui.transports.HttpClient
import dev.openchatui.transports.UrlConnectionHttpClient
import dev.openchatui.ui.foundation.RuntimePermissionRequester
import dev.openchatui.ui.foundation.VoiceInteractionProvider
import kotlin.coroutines.cancellation.CancellationException

/**
 * Pairs any speech-to-text provider with any text-to-speech provider.
 *
 * ```kotlin
 * AudioConfiguration(
 *     transcription = AudioConfiguration.elevenLabsTranscription(ChatAuth.ApiKey(elevenLabsKey)),
 *     readAloud = GroqTextToSpeechProvider(ChatAuth.ApiKey(groqKey)),
 * )
 * ```
 */
public data class AudioConfiguration(
    val transcription: SpeechToTextProvider,
    val readAloud: TextToSpeechProvider,
    val transcriptionOptions: TranscriptionOptions = TranscriptionOptions(),
    val speechOptions: SpeechOptions = SpeechOptions(),
) {
    public companion object {
        /** Android on-device recognition and speech. Needs no API keys. */
        public fun onDevice(context: Context, permissions: RuntimePermissionRequester? = null): AudioConfiguration =
            AudioConfiguration(AndroidSpeechToTextProvider(context, permissions), AndroidTextToSpeechProvider(context))

        public fun elevenLabsTranscription(auth: AuthProvider, httpClient: HttpClient = UrlConnectionHttpClient()): SpeechToTextProvider =
            ElevenLabsSpeechToTextProvider(auth, httpClient = httpClient)

        public fun groqTranscription(auth: AuthProvider, httpClient: HttpClient = UrlConnectionHttpClient()): SpeechToTextProvider =
            GroqSpeechToTextProvider(auth, httpClient = httpClient)

        public fun openAiTranscription(auth: AuthProvider, httpClient: HttpClient = UrlConnectionHttpClient()): SpeechToTextProvider =
            OpenAiSpeechToTextProvider(auth, httpClient = httpClient)

        public fun deepgramTranscription(auth: AuthProvider, httpClient: HttpClient = UrlConnectionHttpClient()): SpeechToTextProvider =
            DeepgramSpeechToTextProvider(auth, httpClient = httpClient)
    }
}

/**
 * Drives dictation and Read Aloud for the UI. State is Compose snapshot state, so the mic and
 * Read Aloud buttons update as it changes. Call from the main thread.
 */
public class VoiceController(
    configuration: AudioConfiguration,
    private val player: AudioPlaying,
    private val recorder: AudioRecording,
) : VoiceInteractionProvider {
    public sealed interface State {
        public data object Idle : State

        public data object Recording : State

        public data object Transcribing : State

        public data class Speaking(val messageId: String?) : State

        /** Plain-language message safe to show in the UI. */
        public data class Failed(val message: String) : State
    }

    public var state: State by mutableStateOf(State.Idle)
        private set

    public var configuration: AudioConfiguration by mutableStateOf(configuration)

    private var speechGeneration = 0
    private var activeSystemSpeech: SystemSpeechPlaying? = null
    private var activeDictation: SystemDictating? = null
    private val log = OpenChatLog("Voice.Controller")

    override val isRecording: Boolean
        get() = state == State.Recording

    override val isSpeaking: Boolean
        get() = state is State.Speaking

    override val speakingMessageId: String?
        get() = (state as? State.Speaking)?.messageId

    override val inputLevel: Double
        get() = if (state != State.Recording) 0.0 else activeDictation?.inputLevel ?: recorder.inputLevel

    public fun clearError() {
        if (state is State.Failed) state = State.Idle
    }

    // Dictation

    override suspend fun startRecording() {
        stopSpeaking()
        try {
            val transcription = configuration.transcription
            if (transcription is SystemDictating) {
                transcription.startListening(configuration.transcriptionOptions)
                activeDictation = transcription
            } else {
                recorder.start()
            }
            state = State.Recording
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(error)
        }
    }

    /** Stops recording and returns the transcript, or `null` if nothing was heard or transcription failed. */
    override suspend fun stopRecordingAndTranscribe(): String? {
        if (state != State.Recording) return null
        val dictation = activeDictation
        if (dictation != null) {
            activeDictation = null
            state = State.Transcribing
            return finish { dictation.stopListening() }
        }
        val audio = try {
            recorder.stop()
        } catch (error: Exception) {
            fail(error)
            return null
        }
        return transcribe(audio)
    }

    override fun cancelRecording() {
        activeDictation?.cancelListening()
        activeDictation = null
        recorder.cancel()
        if (state == State.Recording) state = State.Idle
    }

    /** Transcribes audio with the configured provider. Returns `null` for silence or failure. */
    public suspend fun transcribe(audio: AudioInput): String? {
        state = State.Transcribing
        val provider = configuration.transcription
        val options = configuration.transcriptionOptions
        return finish { provider.transcribe(audio, options) }
    }

    private suspend fun finish(block: suspend () -> Transcription): String? = try {
        val text = block().text.trim()
        if (state == State.Transcribing) state = State.Idle
        text.ifEmpty { null }
    } catch (error: CancellationException) {
        state = State.Idle
        throw error
    } catch (error: Exception) {
        fail(error)
        null
    }

    // Read Aloud

    /** Reads text aloud with the configured provider, replacing anything already playing. Returns when speech ends. */
    override suspend fun readAloud(text: String, messageId: String?) {
        stopSpeaking()
        speechGeneration += 1
        val generation = speechGeneration
        state = State.Speaking(messageId)
        val provider = configuration.readAloud
        val options = configuration.speechOptions
        try {
            if (provider is SystemSpeechPlaying) {
                activeSystemSpeech = provider
                provider.speak(text, options)
            } else {
                val speech = provider.synthesize(text, options)
                if (generation != speechGeneration) return
                player.play(speech)
            }
            if (generation == speechGeneration) {
                activeSystemSpeech = null
                state = State.Idle
            }
        } catch (error: CancellationException) {
            if (generation == speechGeneration) stopSpeaking()
            throw error
        } catch (error: Exception) {
            if (generation != speechGeneration) return
            activeSystemSpeech = null
            fail(error)
        }
    }

    override fun stopSpeaking() {
        if (!isSpeaking) return
        speechGeneration += 1
        player.stop()
        activeSystemSpeech?.stopSpeaking()
        activeSystemSpeech = null
        state = State.Idle
    }

    private fun fail(error: Throwable) {
        val chatError = ChatError.wrap(error)
        if (chatError.kind == ChatError.Kind.Cancelled) {
            state = State.Idle
            return
        }
        log.error("Voice failed: ${chatError.diagnosticMessage}")
        state = State.Failed(chatError.userMessage)
    }

    public companion object {
        /** A controller that plays and records with the platform's media APIs. */
        public fun create(context: Context, configuration: AudioConfiguration, permissions: RuntimePermissionRequester? = null): VoiceController =
            VoiceController(configuration, SystemAudioPlayer(context), SystemAudioRecorder(context, permissions))
    }
}

/** Plugs [controller] into the composer's mic and the Read Aloud buttons. */
public fun dev.openchatui.ui.foundation.CapabilityViewRegistry.registerVoice(controller: VoiceController) {
    registerVoiceHandlers(controller)
}
