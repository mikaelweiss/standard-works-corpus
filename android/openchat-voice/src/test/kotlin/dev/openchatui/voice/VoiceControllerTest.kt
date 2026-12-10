package dev.openchatui.voice

import dev.openchatui.models.ChatError
import dev.openchatui.transports.ChatAuth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Audio configuration")
class AudioConfigurationTest {
    @Test
    fun mixesElevenLabsDictationWithGroqReadAloud() {
        val configuration = AudioConfiguration(
            AudioConfiguration.elevenLabsTranscription(ChatAuth.ApiKey("eleven")),
            GroqTextToSpeechProvider(ChatAuth.ApiKey("groq")),
        )
        assertTrue(configuration.transcription is ElevenLabsSpeechToTextProvider)
        assertTrue(configuration.readAloud is GroqTextToSpeechProvider)
        assertEquals("elevenlabs", configuration.transcription.id)
        assertEquals("groq", configuration.readAloud.id)
    }

    @Test
    fun swappingOneSideLeavesTheOtherUntouched() {
        val configuration = AudioConfiguration(
            AudioConfiguration.deepgramTranscription(ChatAuth.ApiKey("d")),
            CartesiaTextToSpeechProvider(ChatAuth.ApiKey("c"), "v"),
        ).copy(readAloud = OpenAiTextToSpeechProvider(ChatAuth.ApiKey("o")))
        assertTrue(configuration.transcription is DeepgramSpeechToTextProvider)
        assertEquals("openai", configuration.readAloud.id)
    }

    @Test
    fun remoteProvidersAreNotSystemSpeech() {
        val provider: TextToSpeechProvider = OpenAiTextToSpeechProvider(ChatAuth.ApiKey("o"))
        assertFalse(provider is SystemSpeechPlaying)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@DisplayName("VoiceController")
class VoiceControllerTest {
    private fun makeController(
        transcript: Result<String> = Result.success("Hello"),
        speech: Result<ByteArray> = Result.success(byteArrayOf(1, 2, 3)),
    ): Triple<VoiceController, FakePlayer, FakeRecorder> {
        val player = FakePlayer()
        val recorder = FakeRecorder()
        val controller = VoiceController(AudioConfiguration(FakeSpeechToText(transcript), FakeTextToSpeech(speech)), player, recorder)
        player.controller = controller
        return Triple(controller, player, recorder)
    }

    @Test
    fun transcribeTrimsTextAndReturnsToIdle() = runTest {
        val (controller) = makeController(Result.success("  Book a table \n"))
        assertEquals("Book a table", controller.transcribe(sampleAudio))
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun silenceReturnsNullWithoutAnError() = runTest {
        val (controller) = makeController(Result.success("   "))
        assertNull(controller.transcribe(sampleAudio))
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun transcriptionFailureShowsOnlyPlainCopy() = runTest {
        val failure = ChatError.http(429, "rate limit at https://api.example.com")
        val (controller) = makeController(Result.failure(failure))
        assertNull(controller.transcribe(sampleAudio))
        assertEquals(VoiceController.State.Failed(failure.userMessage), controller.state)
        val message = (controller.state as VoiceController.State.Failed).message
        assertFalse(message.contains("429"))
        assertFalse(message.contains("https"))
        controller.clearError()
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun cancellationIsNotReportedAsFailure() = runTest {
        val (controller) = makeController(Result.failure(ChatError(ChatError.Kind.Cancelled)))
        assertNull(controller.transcribe(sampleAudio))
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun recordThenTranscribe() = runTest {
        val (controller, _, recorder) = makeController()
        controller.startRecording()
        assertEquals(VoiceController.State.Recording, controller.state)
        assertTrue(controller.isRecording && recorder.isRecording)
        assertEquals("Hello", controller.stopRecordingAndTranscribe())
        assertFalse(recorder.isRecording)
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun liveDictationSkipsTheRecorder() = runTest {
        val recorder = FakeRecorder()
        val dictation = FakeDictation(" Call Sam ")
        val controller = VoiceController(AudioConfiguration(dictation, FakeTextToSpeech()), FakePlayer(), recorder)
        controller.startRecording()
        assertTrue(dictation.isListening)
        assertFalse(recorder.isRecording, "The recognizer owns the microphone")
        assertEquals("Call Sam", controller.stopRecordingAndTranscribe())
        assertEquals(0, dictation.transcribeCalls)
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun microphoneDenialShowsPermissionCopy() = runTest {
        val (controller, _, recorder) = makeController()
        recorder.startError = ChatError(ChatError.Kind.PermissionDenied, "denied")
        controller.startRecording()
        assertEquals(VoiceController.State.Failed(ChatError(ChatError.Kind.PermissionDenied).userMessage), controller.state)
    }

    @Test
    fun stopWithoutRecordingDoesNothing() = runTest {
        val (controller) = makeController()
        assertNull(controller.stopRecordingAndTranscribe())
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun cancelRecordingDiscardsAudio() = runTest {
        val (controller, _, recorder) = makeController()
        controller.startRecording()
        controller.cancelRecording()
        assertTrue(recorder.cancelled)
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun readAloudPlaysSynthesizedAudioWhileSpeaking() = runTest {
        val (controller, player) = makeController()
        controller.readAloud("Hello", "m1")
        assertEquals(1, player.played.size)
        assertEquals(VoiceController.State.Speaking("m1"), player.stateDuringPlay)
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun readAloudFailureShowsPlainCopy() = runTest {
        val (controller, player) = makeController(speech = Result.failure(ChatError(ChatError.Kind.InvalidResponse, "empty body")))
        controller.readAloud("Hello", "m1")
        assertTrue(player.played.isEmpty())
        assertEquals(VoiceController.State.Failed(ChatError(ChatError.Kind.InvalidResponse).userMessage), controller.state)
    }

    @Test
    fun stopSpeakingInterruptsPlaybackAndStaysIdle() = runTest {
        val player = SuspendingPlayer()
        val controller = VoiceController(AudioConfiguration(FakeSpeechToText(Result.success("")), FakeTextToSpeech()), player, FakeRecorder())
        controller.stopSpeaking()
        assertEquals(0, player.stopCount, "Stopping while idle should not touch the player")

        val reading = launch { controller.readAloud("Hello", "m1") }
        runCurrent()
        assertTrue(player.isPlaying)
        assertEquals("m1", controller.speakingMessageId)

        controller.stopSpeaking()
        reading.join()
        assertEquals(1, player.stopCount)
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun newReadAloudReplacesTheCurrentOne() = runTest {
        val player = SuspendingPlayer()
        val controller = VoiceController(AudioConfiguration(FakeSpeechToText(Result.success("")), FakeTextToSpeech()), player, FakeRecorder())
        val first = launch { controller.readAloud("One", "m1") }
        runCurrent()
        val second = launch { controller.readAloud("Two", "m2") }
        runCurrent()
        first.join()
        assertEquals("m2", controller.speakingMessageId)
        assertTrue(player.isPlaying)
        player.finishCurrent()
        second.join()
        assertEquals(VoiceController.State.Idle, controller.state)
    }

    @Test
    fun providersCanBeSwappedAtRuntime() = runTest {
        val (controller) = makeController(Result.success("first"))
        assertEquals("first", controller.transcribe(sampleAudio))
        controller.configuration = controller.configuration.copy(transcription = FakeSpeechToText(Result.success("second")))
        assertEquals("second", controller.transcribe(sampleAudio))
    }
}
