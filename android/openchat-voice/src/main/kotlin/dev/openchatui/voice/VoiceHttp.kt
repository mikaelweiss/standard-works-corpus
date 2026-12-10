package dev.openchatui.voice

import dev.openchatui.models.ChatError
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.jsonString
import dev.openchatui.models.parseJsonValue
import dev.openchatui.transports.AuthProvider
import dev.openchatui.transports.AuthScheme
import dev.openchatui.transports.HttpClient
import dev.openchatui.transports.HttpRequest
import dev.openchatui.transports.HttpResponseHead
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonObject

/** Builds a `multipart/form-data` body with deterministic framing. */
public class MultipartFormData(public val boundary: String = "OpenChatBoundary-${UUID.randomUUID().toString().uppercase()}") {
    private val body = ByteArrayOutputStream()

    /** Value for the `Content-Type` request header. */
    public val contentType: String
        get() = "multipart/form-data; boundary=$boundary"

    public fun addField(name: String, value: String) {
        appendBoundary()
        append("Content-Disposition: form-data; name=\"${sanitize(name)}\"\r\n\r\n")
        append(value)
        append("\r\n")
    }

    public fun addFile(name: String, filename: String, mimeType: String, data: ByteArray) {
        appendBoundary()
        append("Content-Disposition: form-data; name=\"${sanitize(name)}\"; filename=\"${sanitize(filename)}\"\r\n")
        append("Content-Type: ${sanitize(mimeType)}\r\n\r\n")
        body.write(data)
        append("\r\n")
    }

    /** The complete body, including the closing boundary. */
    public fun finalizedData(): ByteArray = body.toByteArray() + "--$boundary--\r\n".toByteArray(Charsets.UTF_8)

    private fun appendBoundary() = append("--$boundary\r\n")

    private fun append(text: String) = body.write(text.toByteArray(Charsets.UTF_8))

    public companion object {
        /** Strips characters that could break out of a header line or quoted parameter. */
        internal fun sanitize(value: String): String = value.filterNot { it == '\r' || it == '\n' || it == '"' || it == '\u0000' }
    }
}

internal object VoiceHttp {
    val log = OpenChatLog("Voice")

    /** Authorizes and sends a request, mapping every failure to a [ChatError]. */
    suspend fun send(request: HttpRequest, auth: AuthProvider, scheme: AuthScheme, client: HttpClient, providerId: String): Pair<HttpResponseHead, ByteArray> {
        try {
            val authorized = auth.authorize(request, scheme)
            val response = client.data(authorized)
            if (!response.head.isSuccess) {
                val text = String(response.body, 0, minOf(response.body.size, 8_192), Charsets.UTF_8)
                throw ChatError.http(response.head.statusCode, text, response.head.retryAfter)
            }
            return response.head to response.body
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val chatError = ChatError.wrap(error)
            log.error("$providerId request failed: ${chatError.diagnosticMessage}")
            throw chatError
        }
    }

    fun jsonObject(data: ByteArray): JsonValue {
        val json = if (data.isEmpty()) null else parseJsonValue(data)
        if (json !is JsonObject) {
            val preview = String(data, 0, minOf(data.size, 512), Charsets.UTF_8)
            throw ChatError(ChatError.Kind.InvalidResponse, "Expected a JSON object, got ${data.size} bytes: $preview")
        }
        return json
    }

    fun encode(json: JsonValue): ByteArray = json.jsonString().toByteArray(Charsets.UTF_8)

    /** Validates synthesized audio and labels it with the response MIME type when present. */
    fun speech(data: ByteArray, head: HttpResponseHead, fallbackMimeType: String): SynthesizedSpeech {
        if (data.isEmpty()) throw ChatError(ChatError.Kind.InvalidResponse, "Speech response was empty")
        val contentType = head.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
        if (contentType != null && (contentType.startsWith("application/json") || contentType.startsWith("text/"))) {
            val preview = String(data, 0, minOf(data.size, 512), Charsets.UTF_8)
            throw ChatError(ChatError.Kind.InvalidResponse, "Speech response was $contentType, not audio: $preview")
        }
        val mimeType = if (contentType?.startsWith("audio/") == true) contentType else fallbackMimeType
        return SynthesizedSpeech(data, mimeType)
    }

    fun requireText(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw ChatError(ChatError.Kind.InvalidRequest, "Text to speak was empty")
        return trimmed
    }

    fun requireAudio(audio: AudioInput) {
        if (audio.data.isEmpty()) throw ChatError(ChatError.Kind.InvalidRequest, "Audio to transcribe was empty")
    }

    /** Percent-encodes everything except RFC 3986 unreserved characters, so a value can't change a URL's path or query. */
    fun encodeComponent(value: String): String {
        val result = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val character = byte.toInt().toChar()
            if (byte >= 0 && (character.isLetterOrDigit() || character in "-._~")) {
                result.append(character)
            } else {
                result.append('%').append(String.format("%02X", byte.toInt() and 0xFF))
            }
        }
        return result.toString()
    }

    fun query(items: List<Pair<String, String>>): String = items.joinToString("&") { (name, value) -> "${encodeComponent(name)}=${encodeComponent(value)}" }
}
