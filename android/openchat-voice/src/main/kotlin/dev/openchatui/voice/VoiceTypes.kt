package dev.openchatui.voice

import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.ToolCallItem
import kotlinx.coroutines.flow.Flow

/** Recorded audio handed to a speech-to-text provider. */
public class AudioInput(
    public val data: ByteArray,
    public val filename: String = "audio.m4a",
    public val mimeType: String = "audio/mp4",
) {
    /** File extension taken from the filename, falling back to the MIME type. */
    public val fileExtension: String
        get() {
            val dot = filename.lastIndexOf('.')
            if (dot > 0) {
                val extension = filename.substring(dot + 1)
                if (extension.isNotEmpty() && extension.all { it.isLetterOrDigit() }) return extension.lowercase()
            }
            return when (mimeType.lowercase()) {
                "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
                "audio/mpeg", "audio/mp3" -> "mp3"
                "audio/webm" -> "webm"
                "audio/ogg" -> "ogg"
                "audio/flac" -> "flac"
                "audio/aac" -> "aac"
                else -> "m4a"
            }
        }

    override fun equals(other: Any?): Boolean =
        other is AudioInput && data.contentEquals(other.data) && filename == other.filename && mimeType == other.mimeType

    override fun hashCode(): Int = 31 * (31 * data.contentHashCode() + filename.hashCode()) + mimeType.hashCode()

    override fun toString(): String = "AudioInput(${data.size} bytes, $filename, $mimeType)"
}

public data class TranscriptionOptions(
    /** BCP 47 or ISO 639-1 language code, for example "en" or "en-US". `null` lets the provider detect it. */
    val languageCode: String? = null,
    /** Vocabulary or context hint, for providers that accept one. */
    val prompt: String? = null,
)

public data class Transcription(
    val text: String,
    val languageCode: String? = null,
    val durationSeconds: Double? = null,
)

public data class SpeechOptions(
    /** Overrides the provider's default voice. */
    val voiceId: String? = null,
    /** Playback speed multiplier where 1 is normal speed. */
    val speed: Double? = null,
    /** Style guidance, for providers that accept it. */
    val instructions: String? = null,
    val languageCode: String? = null,
)

/** Encoded audio returned by a text-to-speech provider. */
public class SynthesizedSpeech(public val data: ByteArray, public val mimeType: String) {
    override fun equals(other: Any?): Boolean = other is SynthesizedSpeech && data.contentEquals(other.data) && mimeType == other.mimeType

    override fun hashCode(): Int = 31 * data.contentHashCode() + mimeType.hashCode()

    override fun toString(): String = "SynthesizedSpeech(${data.size} bytes, $mimeType)"
}

/** Turns recorded audio into text. Independent of [TextToSpeechProvider], so the two can be mixed freely. */
public interface SpeechToTextProvider {
    public val id: String
    public val displayName: String

    public suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions = TranscriptionOptions()): Transcription
}

/**
 * A speech-to-text provider that listens to the microphone itself instead of transcribing a file,
 * such as Android's `SpeechRecognizer`. [VoiceController] uses these calls instead of recording.
 */
public interface SystemDictating : SpeechToTextProvider {
    /** Asks for microphone access if needed, then starts listening. */
    public suspend fun startListening(options: TranscriptionOptions)

    /** Stops listening and returns what was heard. */
    public suspend fun stopListening(): Transcription

    public fun cancelListening()

    /** Current microphone loudness from 0 (silence) to 1 while listening. */
    public val inputLevel: Double get() = 0.0
}

/** Turns text into encoded audio. Independent of [SpeechToTextProvider]. */
public interface TextToSpeechProvider {
    public val id: String
    public val displayName: String

    public suspend fun synthesize(text: String, options: SpeechOptions = SpeechOptions()): SynthesizedSpeech
}

/**
 * A text-to-speech provider that speaks through the system instead of returning audio bytes.
 * [VoiceController] prefers [speak] over [synthesize] for these providers.
 */
public interface SystemSpeechPlaying : TextToSpeechProvider {
    /** Speaks the text and returns when speech finishes or is stopped. */
    public suspend fun speak(text: String, options: SpeechOptions)

    public fun stopSpeaking()
}

public sealed interface LiveVoiceEvent {
    public data object UserStartedSpeaking : LiveVoiceEvent

    public data class UserTranscriptDelta(val text: String) : LiveVoiceEvent

    public data class AssistantTranscriptDelta(val text: String) : LiveVoiceEvent

    public class AssistantAudio(public val data: ByteArray, public val mimeType: String) : LiveVoiceEvent

    public data class ToolCall(val item: ToolCallItem) : LiveVoiceEvent

    public data object Ended : LiveVoiceEvent
}

public data class LiveVoiceSessionConfiguration(
    val model: String,
    val instructions: String? = null,
    val voiceId: String? = null,
    val tools: List<ChatToolDefinition> = emptyList(),
)

/** Hook for realtime, full-duplex voice mode. No built-in implementation ships in this module. */
public interface LiveVoiceSessionProvider {
    public val id: String
    public val displayName: String

    /** Opens a session and returns its events. The flow completes after [LiveVoiceEvent.Ended] or on failure. */
    public suspend fun start(configuration: LiveVoiceSessionConfiguration): Flow<LiveVoiceEvent>

    /** Sends a chunk of microphone audio. */
    public suspend fun sendAudio(chunk: ByteArray)

    public suspend fun stop()
}
