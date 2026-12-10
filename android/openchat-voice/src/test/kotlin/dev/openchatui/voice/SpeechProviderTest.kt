package dev.openchatui.voice

import dev.openchatui.models.ChatError
import dev.openchatui.models.get
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.parseJsonValue
import dev.openchatui.transports.AuthScheme
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.MockHttpClient
import dev.openchatui.transports.MockHttpResponse
import java.net.URI
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@DisplayName("MultipartFormData")
class MultipartFormDataTest {
    @Test
    fun framesFieldsAndFileWithCrlfAndClosingBoundary() {
        val form = MultipartFormData("B")
        form.addField("model", "whisper")
        form.addFile("file", "a.wav", "audio/wav", "RIFF".toByteArray())
        val expected = "--B\r\n" +
            "Content-Disposition: form-data; name=\"model\"\r\n\r\n" +
            "whisper\r\n" +
            "--B\r\n" +
            "Content-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n" +
            "RIFF\r\n" +
            "--B--\r\n"
        assertEquals(expected, String(form.finalizedData(), Charsets.UTF_8))
        assertEquals("multipart/form-data; boundary=B", form.contentType)
    }

    @Test
    fun preservesBinaryFileBytesExactly() {
        val bytes = ByteArray(256) { it.toByte() }
        val form = MultipartFormData("X")
        form.addFile("file", "f.bin", "application/octet-stream", bytes)
        assertTrue(form.finalizedData().contains(bytes))
    }

    @Test
    fun hostileFilenameCannotInjectHeaders() {
        val form = MultipartFormData("B")
        form.addFile("file", "evil\"\r\nX-Injected: 1.wav", "audio/wav\r\nX: y", ByteArray(0))
        val body = String(form.finalizedData(), Charsets.UTF_8)
        assertFalse(body.contains("\r\nX-Injected"))
        assertFalse(body.contains("\r\nX: y"))
        assertTrue(body.contains("filename=\"evilX-Injected: 1.wav\""))
    }

    @Test
    fun defaultBoundariesAreUnique() {
        assertNotEquals(MultipartFormData().boundary, MultipartFormData().boundary)
    }
}

@DisplayName("Speech-to-text providers")
class SpeechToTextProviderTest {
    @Test
    fun elevenLabsRequestUsesScribeV2AndXiApiKey() = runTest {
        val request = ElevenLabsSpeechToTextProvider(ChatAuth.ApiKey("k")).makeRequest(sampleAudio, TranscriptionOptions(languageCode = "en"), "B")
        val signed = authorized(request, "k", AuthScheme.ElevenLabs)
        assertEquals("https://api.elevenlabs.io/v1/speech-to-text", request.url)
        assertEquals("POST", request.method)
        assertEquals("multipart/form-data; boundary=B", request.header("Content-Type"))
        assertEquals("k", signed.header("xi-api-key"))
        assertNull(signed.header("Authorization"))
        assertEquals("scribe_v2", multipartFieldValue(request.bodyText, "model_id"))
        assertEquals("en", multipartFieldValue(request.bodyText, "language_code"))
        assertTrue(request.bodyText.contains("name=\"file\"; filename=\"clip.m4a\""))
        assertTrue(request.body!!.contains(sampleAudio.data))
    }

    @Test
    fun elevenLabsOmitsLanguageWhenNotGiven() {
        val request = ElevenLabsSpeechToTextProvider(ChatAuth.None).makeRequest(sampleAudio, TranscriptionOptions(), "B")
        assertNull(multipartFieldValue(request.bodyText, "language_code"))
    }

    @Test
    fun elevenLabsParsesTextAndLanguage() {
        val data = """{"language_code":"en","language_probability":0.98,"text":"Hello there","words":[]}""".toByteArray()
        assertEquals(Transcription("Hello there", "en"), ElevenLabsSpeechToTextProvider.parseResponse(data))
    }

    @Test
    fun groqRequestDefaultsToWhisperLargeV3Turbo() = runTest {
        val request = GroqSpeechToTextProvider(ChatAuth.ApiKey("g")).makeRequest(sampleAudio, TranscriptionOptions("en-US", "OpenChat"), "B")
        val signed = authorized(request, "g", AuthScheme.Bearer)
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", request.url)
        assertEquals("Bearer g", signed.header("Authorization"))
        assertEquals("whisper-large-v3-turbo", multipartFieldValue(request.bodyText, "model"))
        assertEquals("json", multipartFieldValue(request.bodyText, "response_format"))
        assertEquals("en", multipartFieldValue(request.bodyText, "language"))
        assertEquals("OpenChat", multipartFieldValue(request.bodyText, "prompt"))
    }

    @Test
    fun openAiRequestDefaultsToGpt4oTranscribe() {
        val request = OpenAiSpeechToTextProvider(ChatAuth.ApiKey("o")).makeRequest(sampleAudio, TranscriptionOptions(), "B")
        assertEquals("https://api.openai.com/v1/audio/transcriptions", request.url)
        assertEquals("gpt-4o-transcribe", multipartFieldValue(request.bodyText, "model"))
        assertNull(multipartFieldValue(request.bodyText, "language"))
    }

    @Test
    fun customBaseUrlAndModelAreHonored() {
        val provider = OpenAiSpeechToTextProvider(ChatAuth.None, model = "whisper-1", baseUrl = "https://proxy.example.com/v1/")
        val request = provider.makeRequest(sampleAudio, TranscriptionOptions(), "B")
        assertEquals("https://proxy.example.com/v1/audio/transcriptions", request.url)
        assertEquals("whisper-1", multipartFieldValue(request.bodyText, "model"))
    }

    @Test
    fun openAiCompatibleParserReadsText() {
        assertEquals(" Hi. ", GroqSpeechToTextProvider.parseResponse("""{"text":" Hi. ","x_groq":{"id":"req_1"}}""".toByteArray()).text)
        assertTrue(OpenAiSpeechToTextProvider.parseResponse("""{"text":""}""".toByteArray()).text.isEmpty(), "Silence is a valid empty transcript")
    }

    @Test
    fun deepgramSendsRawAudioWithTokenAuth() = runTest {
        val request = DeepgramSpeechToTextProvider(ChatAuth.ApiKey("d")).makeRequest(sampleAudio, TranscriptionOptions(languageCode = "en"))
        val signed = authorized(request, "d", AuthScheme.Deepgram)
        val uri = URI(request.url)
        assertEquals("api.deepgram.com", uri.host)
        assertEquals("/v1/listen", uri.path)
        val query = uri.query.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        assertEquals(mapOf("model" to "nova-3", "smart_format" to "true", "language" to "en"), query)
        assertArrayEquals(sampleAudio.data, request.body)
        assertEquals("audio/mp4", request.header("Content-Type"))
        assertEquals("Token d", signed.header("Authorization"))
    }

    @Test
    fun deepgramParsesTranscriptAndDuration() {
        val json = """{"metadata":{"duration":3.5},"results":{"channels":[{"alternatives":[{"transcript":"Book a table","confidence":0.99}]}]}}"""
        val result = DeepgramSpeechToTextProvider.parseResponse(json.toByteArray())
        assertEquals("Book a table", result.text)
        assertEquals(3.5, result.durationSeconds)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "not json", "[]", """{"text": 42}""", """{"results":{"channels":[]}}""", "�\u0000{"])
    fun malformedResponsesAreInvalidResponse(body: String) {
        val data = body.toByteArray()
        val parsers: List<(ByteArray) -> Transcription> = listOf(
            ElevenLabsSpeechToTextProvider::parseResponse,
            GroqSpeechToTextProvider::parseResponse,
            OpenAiSpeechToTextProvider::parseResponse,
            DeepgramSpeechToTextProvider::parseResponse,
        )
        for (parse in parsers) {
            val error = assertThrows(ChatError::class.java) { parse(data) }
            assertEquals(ChatError.Kind.InvalidResponse, error.kind)
        }
    }

    @Test
    fun emptyAudioIsRejectedBeforeAnyNetworkCall() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = """{"text":"x"}"""))
        val provider = GroqSpeechToTextProvider(ChatAuth.ApiKey("g"), httpClient = client)
        try {
            provider.transcribe(AudioInput(ByteArray(0)))
            fail("Expected an error")
        } catch (_: ChatError) {
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun transcribeSendsAuthorizedRequestAndParsesResult() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = """{"text":"Remind me at five","language_code":"en"}"""))
        val provider = ElevenLabsSpeechToTextProvider(ChatAuth.ApiKey("secret"), httpClient = client)
        assertEquals("Remind me at five", provider.transcribe(sampleAudio).text)
        assertEquals(1, client.requests.size)
        assertEquals("secret", client.requests.first().header("xi-api-key"))
    }

    @ParameterizedTest
    @ValueSource(ints = [401, 429, 500])
    fun httpFailuresBecomePlainLanguageErrors(status: Int) = runTest {
        val client = MockHttpClient(MockHttpResponse(status = status, text = """{"error":"https://internal.example.com/trace"}"""))
        val provider = DeepgramSpeechToTextProvider(ChatAuth.ApiKey("d"), httpClient = client)
        try {
            provider.transcribe(sampleAudio)
            fail("Expected an error")
        } catch (error: ChatError) {
            assertEquals(status, error.httpStatus)
            assertFalse(error.userMessage.contains(status.toString()))
            assertFalse(error.userMessage.contains("http"))
            assertTrue(error.diagnosticMessage.contains(status.toString()))
        }
    }

    @Test
    fun missingCredentialFailsAsNotConfigured() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = """{"text":"x"}"""))
        val provider = OpenAiSpeechToTextProvider(ChatAuth.ApiKey("  "), httpClient = client)
        try {
            provider.transcribe(sampleAudio)
            fail("Expected an error")
        } catch (error: ChatError) {
            assertEquals(ChatError.Kind.NotConfigured, error.kind)
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun audioExtensionFallsBackToMimeType() {
        assertEquals("wav", AudioInput(ByteArray(1), "recording", "audio/x-wav").fileExtension)
        assertEquals("m4a", AudioInput(ByteArray(1), "a.m4a").fileExtension)
        assertEquals("mp3", AudioInput(ByteArray(1), "bad.e-t", "audio/mpeg").fileExtension)
    }
}

@DisplayName("Text-to-speech providers")
class TextToSpeechProviderTest {
    @Test
    fun elevenLabsRequestTargetsVoiceWithOutputFormat() = runTest {
        val request = ElevenLabsTextToSpeechProvider(ChatAuth.ApiKey("k"), "21m00Tcm4TlvDq8ikWAM").makeRequest("  Hello  ", SpeechOptions())
        val signed = authorized(request, "k", AuthScheme.ElevenLabs)
        assertEquals("https://api.elevenlabs.io/v1/text-to-speech/21m00Tcm4TlvDq8ikWAM?output_format=mp3_44100_128", request.url)
        assertEquals("POST", request.method)
        assertEquals("audio/mpeg", request.header("Accept"))
        assertEquals("application/json", request.header("Content-Type"))
        assertEquals("k", signed.header("xi-api-key"))
        assertEquals(jsonObjectOf("text" to JsonPrimitive("Hello"), "model_id" to JsonPrimitive("eleven_multilingual_v2")), request.jsonBody)
    }

    @Test
    fun elevenLabsEscapesVoiceIdSoItCannotChangeThePath() {
        val request = ElevenLabsTextToSpeechProvider(ChatAuth.None, "../admin?x=1").makeRequest("Hi", SpeechOptions())
        val uri = URI(request.url)
        assertTrue(uri.rawPath.startsWith("/v1/text-to-speech/"))
        assertEquals(3, uri.rawPath.trim('/').split('/').size, "The voice stays one path segment")
        assertEquals(listOf("output_format"), uri.rawQuery.split("&").map { it.substringBefore("=") })
        assertFalse(request.url.contains("?x=1"))
    }

    @Test
    fun elevenLabsRequiresAVoiceAndClampsSpeed() {
        assertThrows(ChatError::class.java) { ElevenLabsTextToSpeechProvider(ChatAuth.None, " ").makeRequest("Hi", SpeechOptions()) }
        val fast = ElevenLabsTextToSpeechProvider(ChatAuth.None, "v").makeRequest("Hi", SpeechOptions(speed = 3.0))
        assertEquals(JsonPrimitive(1.2), fast.jsonBody?.get("voice_settings")?.get("speed"))
    }

    @Test
    fun groqRequestUsesOrpheusAndTroy() = runTest {
        val request = GroqTextToSpeechProvider(ChatAuth.ApiKey("g")).makeRequest("Hello", SpeechOptions())
        val signed = authorized(request, "g", AuthScheme.Bearer)
        assertEquals("https://api.groq.com/openai/v1/audio/speech", request.url)
        assertEquals("Bearer g", signed.header("Authorization"))
        assertEquals(
            jsonObjectOf(
                "model" to JsonPrimitive("canopylabs/orpheus-v1-english"),
                "voice" to JsonPrimitive("troy"),
                "input" to JsonPrimitive("Hello"),
                "response_format" to JsonPrimitive("wav"),
            ),
            request.jsonBody,
        )
    }

    @Test
    fun openAiRequestUsesMiniTtsAndForwardsInstructions() {
        val request = OpenAiTextToSpeechProvider(ChatAuth.ApiKey("o")).makeRequest("Hello", SpeechOptions(voiceId = "verse", instructions = "Speak calmly."))
        assertEquals("https://api.openai.com/v1/audio/speech", request.url)
        assertEquals(
            jsonObjectOf(
                "model" to JsonPrimitive("gpt-4o-mini-tts"),
                "voice" to JsonPrimitive("verse"),
                "input" to JsonPrimitive("Hello"),
                "response_format" to JsonPrimitive("mp3"),
                "instructions" to JsonPrimitive("Speak calmly."),
            ),
            request.jsonBody,
        )
        val plain = OpenAiTextToSpeechProvider(ChatAuth.ApiKey("o")).makeRequest("Hi", SpeechOptions()).jsonBody!!
        assertEquals(JsonPrimitive("alloy"), plain["voice"])
        assertNull(plain["instructions"])
    }

    @Test
    fun cartesiaRequestUsesSonic2VersionHeaderAndApiKey() = runTest {
        val request = CartesiaTextToSpeechProvider(ChatAuth.ApiKey("c"), "voice-1").makeRequest("Hello", SpeechOptions())
        val signed = authorized(request, "c", AuthScheme.Cartesia)
        assertEquals("https://api.cartesia.ai/tts/bytes", request.url)
        assertEquals("2024-06-10", request.header("Cartesia-Version"))
        assertEquals("c", signed.header("X-API-Key"))
        assertEquals(
            parseJsonValue(
                """{"model_id":"sonic-2","transcript":"Hello","voice":{"mode":"id","id":"voice-1"},""" +
                    """"output_format":{"container":"mp3","sample_rate":44100,"bit_rate":128000},"language":"en"}""",
            ),
            request.jsonBody,
        )
    }

    @Test
    fun blankTextIsRejectedBeforeAnyNetworkCall() = runTest {
        val client = MockHttpClient(MockHttpResponse(body = byteArrayOf(1)))
        val provider = OpenAiTextToSpeechProvider(ChatAuth.ApiKey("o"), httpClient = client)
        try {
            provider.synthesize(" \n ")
            fail("Expected an error")
        } catch (_: ChatError) {
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun synthesizeReturnsAudioBytesAndResponseMimeType() = runTest {
        val audio = byteArrayOf(0x52, 0x49, 0x46, 0x46)
        val client = MockHttpClient(MockHttpResponse(headers = mapOf("Content-Type" to "audio/wav"), body = audio))
        val speech = GroqTextToSpeechProvider(ChatAuth.ApiKey("g"), httpClient = client).synthesize("Hello")
        assertEquals(SynthesizedSpeech(audio, "audio/wav"), speech)
        assertEquals("Bearer g", client.requests.first().header("Authorization"))
    }

    @Test
    fun emptyAudioIsAnInvalidResponse() = runTest {
        val client = MockHttpClient(MockHttpResponse(headers = mapOf("Content-Type" to "audio/mpeg"), body = ByteArray(0)))
        try {
            CartesiaTextToSpeechProvider(ChatAuth.ApiKey("c"), "v", httpClient = client).synthesize("Hello")
            fail("Expected an error")
        } catch (error: ChatError) {
            assertEquals(ChatError.Kind.InvalidResponse, error.kind)
        }
    }

    @Test
    fun jsonBodyOnSuccessIsNotTreatedAsAudio() = runTest {
        val client = MockHttpClient(MockHttpResponse(headers = mapOf("Content-Type" to "application/json"), text = """{"detail":"queued"}"""))
        try {
            ElevenLabsTextToSpeechProvider(ChatAuth.ApiKey("k"), "v", httpClient = client).synthesize("Hello")
            fail("Expected an error")
        } catch (error: ChatError) {
            assertEquals(ChatError.Kind.InvalidResponse, error.kind)
        }
    }

    @Test
    fun unauthorizedResponseUsesPlainCopy() = runTest {
        val client = MockHttpClient(MockHttpResponse(status = 401, text = """{"detail":{"status":"invalid_api_key"}}"""))
        try {
            ElevenLabsTextToSpeechProvider(ChatAuth.ApiKey("bad"), "v", httpClient = client).synthesize("Hello")
            fail("Expected an error")
        } catch (error: ChatError) {
            assertEquals(ChatError.Kind.Unauthorized, error.kind)
            assertFalse(error.userMessage.contains("401"))
            assertFalse(error.userMessage.contains("invalid_api_key"))
        }
    }
}
