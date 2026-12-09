package dev.openchatui.models

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ChatErrorTest {
    private val hostileBody =
        """{"error":{"message":"Invalid key sk-live-123 for https://api.example.com/v1/responses","code":"invalid_api_key"}}"""

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 402, 403, 404, 405, 408, 413, 422, 429, 500, 502, 503, 504, 418])
    fun userMessageNeverLeaksStatusUrlOrPayload(status: Int) {
        val error = ChatError.http(status, hostileBody)
        val message = error.userMessage
        assertFalse(message.contains(status.toString()))
        assertFalse(message.contains("http"))
        assertFalse(message.contains("{"))
        assertFalse(message.contains("sk-live"))
        assertFalse(message.contains("invalid_api_key"))
        assertTrue(message.isNotEmpty())
        // Technical detail is kept for logs.
        assertTrue(error.diagnosticMessage.contains(status.toString()))
        assertEquals(status, error.httpStatus)
    }

    @Test
    fun everyKindHasPlainSentenceCopy() {
        for (kind in ChatError.Kind.entries) {
            val message = ChatError(kind, "kotlinx.serialization.MissingFieldException at /v1/x").userMessage
            assertTrue(message.first().isUpperCase(), "$kind copy should start with a capital letter")
            assertTrue(message.endsWith("."), "$kind copy should be a full sentence")
            assertFalse(message.contains("Error"), "$kind copy should not read like a stack trace")
            assertFalse(message.contains("/"), "$kind copy should not contain paths or URLs")
            assertFalse(message.any { it.isDigit() }, "$kind copy should not contain codes")
        }
    }

    @Test
    fun httpStatusesMapToExpectedKinds() {
        assertEquals(ChatError.Kind.Unauthorized, ChatError.http(401).kind)
        assertEquals(ChatError.Kind.Forbidden, ChatError.http(403).kind)
        assertEquals(ChatError.Kind.NotFound, ChatError.http(404).kind)
        assertEquals(ChatError.Kind.UnsupportedEndpoint, ChatError.http(405).kind)
        assertEquals(5.0, ChatError.http(429, retryAfter = 5.0).retryAfter)
        assertEquals(ChatError.Kind.RateLimited, ChatError.http(429).kind)
        assertEquals(ChatError.Kind.ServerUnavailable, ChatError.http(503).kind)
        assertEquals(
            ChatError.Kind.ContextTooLong,
            ChatError.http(400, "This model's maximum context length is 8192 tokens").kind,
        )
        assertEquals(ChatError.Kind.InvalidRequest, ChatError.http(400, "bad field").kind)
    }

    @Test
    fun diagnosticBodyIsTruncated() {
        val error = ChatError.http(500, "x".repeat(50_000))
        assertTrue(error.diagnosticMessage.length < 2_100)
    }

    @Test
    fun wrapPreservesChatErrorAndClassifiesOthers() {
        val original = ChatError(ChatError.Kind.RateLimited, "slow down")
        assertSame(original, ChatError.wrap(original))
        assertEquals(ChatError.Kind.Cancelled, ChatError.wrap(CancellationException("stop")).kind)
        assertEquals(ChatError.Kind.Offline, ChatError.wrap(UnknownHostException("api.example.com")).kind)
        assertEquals(ChatError.Kind.Timeout, ChatError.wrap(SocketTimeoutException("read timed out")).kind)
        assertEquals(ChatError.Kind.Network, ChatError.wrap(IOException("connection reset")).kind)
        val wrapped = ChatError.wrap(IllegalStateException("custom"))
        assertEquals(ChatError.Kind.Unknown, wrapped.kind)
        assertEquals(ChatError(ChatError.Kind.Unknown).userMessage, wrapped.userMessage)
    }

    @Test
    fun exceptionMessageIsTheUserMessage() {
        val error: Throwable = ChatError.http(401, "secret")
        assertEquals(ChatError(ChatError.Kind.Unauthorized).userMessage, error.message)
        assertFalse(error.message!!.contains("secret"))
    }
}
