package dev.openchatui.transports

import dev.openchatui.models.ChatError
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class AuthProviderTest {
    private val base = HttpRequest("https://api.example.com/v1/responses")

    @Test
    fun apiKeyDefaultsToBearer() = runTest {
        val request = ChatAuth.ApiKey(" sk-123 \n").authorize(base)
        assertEquals("Bearer sk-123", request.header("Authorization"))
    }

    @ParameterizedTest
    @MethodSource("schemes")
    fun apiKeyUsesProviderScheme(scheme: AuthScheme, header: String, expected: String) = runTest {
        val request = ChatAuth.ApiKey("key").authorize(base, scheme)
        assertEquals(expected, request.header(header))
        if (header != "Authorization") assertNull(request.header("Authorization"))
    }

    @Test
    fun bearerTokenIsFetchedPerRequestAndAlwaysBearer() = runTest {
        val counter = AtomicInteger()
        val auth = ChatAuth.BearerToken { "token-${counter.incrementAndGet()}" }
        val first = auth.authorize(base, AuthScheme.ElevenLabs)
        val second = auth.authorize(base)
        assertEquals("Bearer token-1", first.header("Authorization"))
        assertNull(first.header("xi-api-key"))
        assertEquals("Bearer token-2", second.header("Authorization"))
    }

    @Test
    fun customSignerControlsTheRequest() = runTest {
        val auth = ChatAuth.CustomRequestSigner { it.withHeader("X-Signature", "signed") }
        val request = auth.authorize(base, AuthScheme.Anthropic)
        assertEquals("signed", request.header("X-Signature"))
        assertNull(request.header("x-api-key"))
    }

    @Test
    fun noneLeavesRequestUntouched() = runTest {
        assertTrue(ChatAuth.None.authorize(base).headers.isEmpty())
    }

    @Test
    fun emptyKeyThrowsNotConfigured() = runTest {
        val empty = assertThrows<ChatError> { ChatAuth.ApiKey("   ").authorize(base) }
        assertEquals(ChatError.Kind.NotConfigured, empty.kind)
        val emptyToken = assertThrows<ChatError> { ChatAuth.BearerToken { "" }.authorize(base) }
        assertEquals(ChatError.Kind.NotConfigured, emptyToken.kind)
    }

    @Test
    fun storedKeyIsReadPerRequestAndMissingKeyIsNotConfigured() = runTest {
        val values = mutableMapOf("openai" to "sk-stored")
        val store = object : SecureValueStore {
            override suspend fun read(key: String): String? = values[key]
        }
        assertEquals("Bearer sk-stored", ChatAuth.Stored(store, "openai").authorize(base).header("Authorization"))
        values["openai"] = "sk-rotated"
        assertEquals("Bearer sk-rotated", ChatAuth.Stored(store, "openai").authorize(base).header("Authorization"))
        val missing = assertThrows<ChatError> { ChatAuth.Stored(store, "absent").authorize(base) }
        assertEquals(ChatError.Kind.NotConfigured, missing.kind)
    }

    @Test
    fun apiKeyNeverAppearsInDescription() {
        assertTrue("sk-secret" !in ChatAuth.ApiKey("sk-secret").toString())
    }

    @Test
    fun bearerTokenFetchFailurePropagates() = runTest {
        assertThrows<IOException> { ChatAuth.BearerToken { throw IOException("offline") }.authorize(base) }
    }

    @Test
    fun transportsApplyAuthToRequests() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = "data: [DONE]\n\n"))
        val endpoint = ChatEndpoint.deepInfra(ChatAuth.ApiKey("di-key"), "m")
        TransportTestSupport.collect(endpoint.makeTransport(client).stream(ChatRequest("m", emptyList())))
        assertEquals("Bearer di-key", client.requests.first().header("Authorization"))
    }

    companion object {
        @JvmStatic
        fun schemes(): List<Arguments> = listOf(
            Arguments.of(AuthScheme.Anthropic, "x-api-key", "key"),
            Arguments.of(AuthScheme.ElevenLabs, "xi-api-key", "key"),
            Arguments.of(AuthScheme.Deepgram, "Authorization", "Token key"),
            Arguments.of(AuthScheme.Cartesia, "X-API-Key", "key"),
            Arguments.of(AuthScheme.Gemini, "x-goog-api-key", "key"),
        )
    }
}
