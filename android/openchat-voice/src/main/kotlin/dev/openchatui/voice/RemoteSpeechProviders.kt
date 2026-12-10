package dev.openchatui.voice

import dev.openchatui.models.ChatError
import dev.openchatui.models.doubleValue
import dev.openchatui.models.get
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.stringValue
import dev.openchatui.transports.AuthProvider
import dev.openchatui.transports.AuthScheme
import dev.openchatui.transports.HttpClient
import dev.openchatui.transports.HttpRequest
import dev.openchatui.transports.UrlConnectionHttpClient
import dev.openchatui.transports.appendingEndpointPath
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private fun newBoundary(): String = MultipartFormData().boundary

// Speech to text

/** ElevenLabs Scribe: `POST /v1/speech-to-text`. */
public class ElevenLabsSpeechToTextProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : SpeechToTextProvider {
    override val id: String = "elevenlabs"
    override val displayName: String = "ElevenLabs"

    /** The unauthorized request. Exposed for tests. */
    public fun makeRequest(audio: AudioInput, options: TranscriptionOptions, boundary: String = newBoundary()): HttpRequest {
        VoiceHttp.requireAudio(audio)
        val form = MultipartFormData(boundary)
        form.addField("model_id", model)
        options.languageCode?.takeIf { it.isNotEmpty() }?.let { form.addField("language_code", it) }
        form.addFile("file", audio.filename, audio.mimeType, audio.data)
        return HttpRequest(
            url = baseUrl.appendingEndpointPath("speech-to-text"),
            method = "POST",
            headers = mapOf("Content-Type" to form.contentType, "Accept" to "application/json"),
            body = form.finalizedData(),
        )
    }

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription {
        val request = makeRequest(audio, options)
        val (_, data) = VoiceHttp.send(request, auth, AuthScheme.ElevenLabs, httpClient, id)
        return parseResponse(data)
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.elevenlabs.io/v1"
        public const val DEFAULT_MODEL: String = "scribe_v2"

        public fun parseResponse(data: ByteArray): Transcription {
            val json = VoiceHttp.jsonObject(data)
            val text = json["text"]?.stringValue ?: throw ChatError(ChatError.Kind.InvalidResponse, "ElevenLabs response had no text field")
            return Transcription(text, json["language_code"]?.stringValue)
        }
    }
}

/** Shared request shape for OpenAI-compatible `audio/transcriptions` endpoints. */
internal object OpenAiCompatibleTranscription {
    fun makeRequest(url: String, model: String, audio: AudioInput, options: TranscriptionOptions, boundary: String): HttpRequest {
        VoiceHttp.requireAudio(audio)
        val form = MultipartFormData(boundary)
        form.addField("model", model)
        form.addField("response_format", "json")
        options.languageCode?.takeIf { it.isNotEmpty() }?.let { language ->
            // These endpoints take ISO 639-1 codes, so "en-US" becomes "en".
            form.addField("language", language.split('-', '_').first().lowercase())
        }
        options.prompt?.takeIf { it.isNotEmpty() }?.let { form.addField("prompt", it) }
        form.addFile("file", audio.filename, audio.mimeType, audio.data)
        return HttpRequest(url, "POST", mapOf("Content-Type" to form.contentType, "Accept" to "application/json"), form.finalizedData())
    }

    fun parseResponse(data: ByteArray): Transcription {
        val json = VoiceHttp.jsonObject(data)
        val text = json["text"]?.stringValue ?: throw ChatError(ChatError.Kind.InvalidResponse, "Transcription response had no text field")
        return Transcription(text, json["language"]?.stringValue, json["duration"]?.doubleValue)
    }
}

/** Groq Whisper: `POST /openai/v1/audio/transcriptions`. */
public class GroqSpeechToTextProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : SpeechToTextProvider {
    override val id: String = "groq"
    override val displayName: String = "Groq"

    public fun makeRequest(audio: AudioInput, options: TranscriptionOptions, boundary: String = newBoundary()): HttpRequest =
        OpenAiCompatibleTranscription.makeRequest(baseUrl.appendingEndpointPath("audio/transcriptions"), model, audio, options, boundary)

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription {
        val (_, data) = VoiceHttp.send(makeRequest(audio, options), auth, AuthScheme.Bearer, httpClient, id)
        return parseResponse(data)
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.groq.com/openai/v1"
        public const val DEFAULT_MODEL: String = "whisper-large-v3-turbo"

        public fun parseResponse(data: ByteArray): Transcription = OpenAiCompatibleTranscription.parseResponse(data)
    }
}

/** OpenAI: `POST /v1/audio/transcriptions`. */
public class OpenAiSpeechToTextProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : SpeechToTextProvider {
    override val id: String = "openai"
    override val displayName: String = "OpenAI"

    public fun makeRequest(audio: AudioInput, options: TranscriptionOptions, boundary: String = newBoundary()): HttpRequest =
        OpenAiCompatibleTranscription.makeRequest(baseUrl.appendingEndpointPath("audio/transcriptions"), model, audio, options, boundary)

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription {
        val (_, data) = VoiceHttp.send(makeRequest(audio, options), auth, AuthScheme.Bearer, httpClient, id)
        return parseResponse(data)
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.openai.com/v1"
        public const val DEFAULT_MODEL: String = "gpt-4o-transcribe"

        public fun parseResponse(data: ByteArray): Transcription = OpenAiCompatibleTranscription.parseResponse(data)
    }
}

/** Deepgram: `POST /v1/listen` with the raw audio as the body. */
public class DeepgramSpeechToTextProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : SpeechToTextProvider {
    override val id: String = "deepgram"
    override val displayName: String = "Deepgram"

    public fun makeRequest(audio: AudioInput, options: TranscriptionOptions): HttpRequest {
        VoiceHttp.requireAudio(audio)
        val query = mutableListOf("model" to model, "smart_format" to "true")
        options.languageCode?.takeIf { it.isNotEmpty() }?.let { query.add("language" to it) }
        return HttpRequest(
            url = baseUrl.appendingEndpointPath("listen") + "?" + VoiceHttp.query(query),
            method = "POST",
            headers = mapOf("Content-Type" to audio.mimeType, "Accept" to "application/json"),
            body = audio.data,
        )
    }

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription {
        val (_, data) = VoiceHttp.send(makeRequest(audio, options), auth, AuthScheme.Deepgram, httpClient, id)
        return parseResponse(data)
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.deepgram.com/v1"
        public const val DEFAULT_MODEL: String = "nova-3"

        public fun parseResponse(data: ByteArray): Transcription {
            val json = VoiceHttp.jsonObject(data)
            val channel = json["results"]?.get("channels")?.get(0)
            val text = channel?.get("alternatives")?.get(0)?.get("transcript")?.stringValue
                ?: throw ChatError(ChatError.Kind.InvalidResponse, "Deepgram response had no transcript")
            return Transcription(text, channel["detected_language"]?.stringValue, json["metadata"]?.get("duration")?.doubleValue)
        }
    }
}

// Text to speech

/** ElevenLabs: `POST /v1/text-to-speech/{voice_id}`. */
public class ElevenLabsTextToSpeechProvider(
    private val auth: AuthProvider,
    public val voiceId: String,
    public val model: String = DEFAULT_MODEL,
    public val outputFormat: String = DEFAULT_OUTPUT_FORMAT,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : TextToSpeechProvider {
    override val id: String = "elevenlabs"
    override val displayName: String = "ElevenLabs"

    public fun makeRequest(text: String, options: SpeechOptions): HttpRequest {
        val input = VoiceHttp.requireText(text)
        val voice = (options.voiceId ?: voiceId).trim()
        if (voice.isEmpty()) throw ChatError(ChatError.Kind.NotConfigured, "ElevenLabs voice ID is missing")
        val url = baseUrl.appendingEndpointPath("text-to-speech") + "/" + VoiceHttp.encodeComponent(voice) +
            "?" + VoiceHttp.query(listOf("output_format" to outputFormat))
        val body = linkedMapOf<String, JsonElement>("text" to JsonPrimitive(input), "model_id" to JsonPrimitive(model))
        options.languageCode?.takeIf { it.isNotEmpty() }?.let { body["language_code"] = JsonPrimitive(it) }
        options.speed?.let { body["voice_settings"] = jsonObjectOf("speed" to JsonPrimitive(it.coerceIn(0.7, 1.2))) }
        return HttpRequest.jsonPost(url, VoiceHttp.encode(JsonObject(body)), accept = "audio/mpeg")
    }

    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech {
        val (head, data) = VoiceHttp.send(makeRequest(text, options), auth, AuthScheme.ElevenLabs, httpClient, id)
        return VoiceHttp.speech(data, head, "audio/mpeg")
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.elevenlabs.io/v1"
        public const val DEFAULT_MODEL: String = "eleven_multilingual_v2"
        public const val DEFAULT_OUTPUT_FORMAT: String = "mp3_44100_128"
    }
}

/** Groq Orpheus: `POST /openai/v1/audio/speech`. */
public class GroqTextToSpeechProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val voice: String = DEFAULT_VOICE,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : TextToSpeechProvider {
    override val id: String = "groq"
    override val displayName: String = "Groq"

    public fun makeRequest(text: String, options: SpeechOptions): HttpRequest {
        val input = VoiceHttp.requireText(text)
        val body = linkedMapOf<String, JsonElement>(
            "model" to JsonPrimitive(model),
            "voice" to JsonPrimitive(options.voiceId ?: voice),
            "input" to JsonPrimitive(input),
            "response_format" to JsonPrimitive("wav"),
        )
        options.speed?.let { body["speed"] = JsonPrimitive(it) }
        return HttpRequest.jsonPost(baseUrl.appendingEndpointPath("audio/speech"), VoiceHttp.encode(JsonObject(body)), accept = "audio/wav")
    }

    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech {
        val (head, data) = VoiceHttp.send(makeRequest(text, options), auth, AuthScheme.Bearer, httpClient, id)
        return VoiceHttp.speech(data, head, "audio/wav")
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.groq.com/openai/v1"
        public const val DEFAULT_MODEL: String = "canopylabs/orpheus-v1-english"
        public const val DEFAULT_VOICE: String = "troy"
    }
}

/** OpenAI: `POST /v1/audio/speech`. */
public class OpenAiTextToSpeechProvider(
    private val auth: AuthProvider,
    public val model: String = DEFAULT_MODEL,
    public val voice: String = DEFAULT_VOICE,
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : TextToSpeechProvider {
    override val id: String = "openai"
    override val displayName: String = "OpenAI"

    public fun makeRequest(text: String, options: SpeechOptions): HttpRequest {
        val input = VoiceHttp.requireText(text)
        val body = linkedMapOf<String, JsonElement>(
            "model" to JsonPrimitive(model),
            "voice" to JsonPrimitive(options.voiceId ?: voice),
            "input" to JsonPrimitive(input),
            "response_format" to JsonPrimitive("mp3"),
        )
        options.instructions?.takeIf { it.isNotEmpty() }?.let { body["instructions"] = JsonPrimitive(it) }
        options.speed?.let { body["speed"] = JsonPrimitive(it.coerceIn(0.25, 4.0)) }
        return HttpRequest.jsonPost(baseUrl.appendingEndpointPath("audio/speech"), VoiceHttp.encode(JsonObject(body)), accept = "audio/mpeg")
    }

    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech {
        val (head, data) = VoiceHttp.send(makeRequest(text, options), auth, AuthScheme.Bearer, httpClient, id)
        return VoiceHttp.speech(data, head, "audio/mpeg")
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.openai.com/v1"
        public const val DEFAULT_MODEL: String = "gpt-4o-mini-tts"
        public const val DEFAULT_VOICE: String = "alloy"
    }
}

/** Cartesia Sonic: `POST /tts/bytes`. */
public class CartesiaTextToSpeechProvider(
    private val auth: AuthProvider,
    public val voiceId: String,
    public val model: String = DEFAULT_MODEL,
    public val languageCode: String = "en",
    public val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : TextToSpeechProvider {
    override val id: String = "cartesia"
    override val displayName: String = "Cartesia"

    public fun makeRequest(text: String, options: SpeechOptions): HttpRequest {
        val input = VoiceHttp.requireText(text)
        val voice = (options.voiceId ?: voiceId).trim()
        if (voice.isEmpty()) throw ChatError(ChatError.Kind.NotConfigured, "Cartesia voice ID is missing")
        val body = jsonObjectOf(
            "model_id" to JsonPrimitive(model),
            "transcript" to JsonPrimitive(input),
            "voice" to jsonObjectOf("mode" to JsonPrimitive("id"), "id" to JsonPrimitive(voice)),
            "output_format" to jsonObjectOf(
                "container" to JsonPrimitive("mp3"),
                "sample_rate" to JsonPrimitive(44_100),
                "bit_rate" to JsonPrimitive(128_000),
            ),
            "language" to JsonPrimitive(options.languageCode ?: languageCode),
        )
        return HttpRequest.jsonPost(
            baseUrl.appendingEndpointPath("tts/bytes"),
            VoiceHttp.encode(body),
            accept = "audio/mpeg",
            headers = mapOf("Cartesia-Version" to API_VERSION),
        )
    }

    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech {
        val (head, data) = VoiceHttp.send(makeRequest(text, options), auth, AuthScheme.Cartesia, httpClient, id)
        return VoiceHttp.speech(data, head, "audio/mpeg")
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://api.cartesia.ai"
        public const val DEFAULT_MODEL: String = "sonic-2"
        public const val API_VERSION: String = "2024-06-10"
    }
}
