package dev.openchatui.voice

import dev.openchatui.models.ChatError
import dev.openchatui.transports.AuthScheme
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.HttpRequest
import kotlinx.coroutines.CompletableDeferred

internal val sampleAudio = AudioInput(byteArrayOf(0x00, 0x01, 0x02, 0xFF.toByte()), "clip.m4a", "audio/mp4")

internal val HttpRequest.bodyText: String
    get() = String(body ?: ByteArray(0), Charsets.UTF_8)

/** Authorizes the request the same way providers do before sending. */
internal suspend fun authorized(request: HttpRequest, key: String = "test-key", scheme: AuthScheme): HttpRequest =
    ChatAuth.ApiKey(key).authorize(request, scheme)

internal fun multipartFieldValue(body: String, name: String): String? {
    val marker = "Content-Disposition: form-data; name=\"$name\"\r\n\r\n"
    val start = body.indexOf(marker)
    if (start < 0) return null
    val rest = body.substring(start + marker.length)
    val end = rest.indexOf("\r\n")
    return if (end < 0) null else rest.substring(0, end)
}

internal fun ByteArray.contains(other: ByteArray): Boolean {
    if (other.isEmpty()) return true
    outer@ for (start in 0..size - other.size) {
        for (index in other.indices) if (this[start + index] != other[index]) continue@outer
        return true
    }
    return false
}

internal class FakeSpeechToText(var result: Result<String>) : SpeechToTextProvider {
    override val id: String = "fake-stt"
    override val displayName: String = "Fake"

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription = Transcription(result.getOrThrow())
}

internal class FakeTextToSpeech(private val result: Result<ByteArray> = Result.success(byteArrayOf(1, 2, 3))) : TextToSpeechProvider {
    override val id: String = "fake-tts"
    override val displayName: String = "Fake"

    override suspend fun synthesize(text: String, options: SpeechOptions): SynthesizedSpeech = SynthesizedSpeech(result.getOrThrow(), "audio/mpeg")
}

internal class FakePlayer : AudioPlaying {
    val played = mutableListOf<SynthesizedSpeech>()
    var stopCount = 0
    var stateDuringPlay: VoiceController.State? = null
    var controller: VoiceController? = null

    override suspend fun play(speech: SynthesizedSpeech) {
        played.add(speech)
        stateDuringPlay = controller?.state
    }

    override fun stop() {
        stopCount += 1
    }
}

/** Holds playback open until stopped or finished, like a real player. */
internal class SuspendingPlayer : AudioPlaying {
    private var current: CompletableDeferred<Unit>? = null
    var stopCount = 0
    val isPlaying: Boolean
        get() = current != null

    override suspend fun play(speech: SynthesizedSpeech) {
        val deferred = CompletableDeferred<Unit>()
        current = deferred
        deferred.await()
    }

    override fun stop() {
        stopCount += 1
        finishCurrent()
    }

    fun finishCurrent() {
        val pending = current
        current = null
        pending?.complete(Unit)
    }
}

internal class FakeRecorder : AudioRecording {
    var startError: ChatError? = null
    var isRecording = false
    var cancelled = false

    override suspend fun start() {
        startError?.let { throw it }
        isRecording = true
    }

    override fun stop(): AudioInput {
        isRecording = false
        return sampleAudio
    }

    override fun cancel() {
        isRecording = false
        cancelled = true
    }
}

/** A recognizer that listens live, like Android's `SpeechRecognizer`. */
internal class FakeDictation(private val heard: String) : SystemDictating {
    override val id: String = "fake-dictation"
    override val displayName: String = "Fake"
    var isListening = false
    var transcribeCalls = 0

    override suspend fun transcribe(audio: AudioInput, options: TranscriptionOptions): Transcription {
        transcribeCalls += 1
        throw ChatError(ChatError.Kind.UnsupportedEndpoint, "listens live")
    }

    override suspend fun startListening(options: TranscriptionOptions) {
        isListening = true
    }

    override suspend fun stopListening(): Transcription {
        isListening = false
        return Transcription(heard)
    }

    override fun cancelListening() {
        isListening = false
    }
}
