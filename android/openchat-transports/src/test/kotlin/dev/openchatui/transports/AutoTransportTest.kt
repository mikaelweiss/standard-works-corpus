package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import java.net.URI
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AutoTransportTest {
    private fun client(responsesStatus: Int): MockHttpClient = MockHttpClient { request ->
        if (URI(request.url).path.endsWith("/responses")) {
            if (responsesStatus == 200) {
                MockHttpResponse(text = RESPONSES_BODY)
            } else {
                MockHttpResponse(status = responsesStatus, text = """{"error":"nope"}""")
            }
        } else {
            MockHttpResponse(text = COMPLETIONS_BODY)
        }
    }

    private fun paths(client: MockHttpClient): List<String> = client.requests.map { URI(it.url).path.substringAfterLast('/') }

    @ParameterizedTest
    @ValueSource(ints = [404, 405])
    fun fallsBackAndCachesOnUnsupportedEndpoint(status: Int) = runTest {
        val cache = WireFormatCache()
        val client = client(status)
        val transport = AutoTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = client, cache = cache)
        val request = ChatRequest(
            model = "m",
            items = listOf(MessageItem(role = MessageRole.User, text = "hi")),
            historyMode = HistoryMode.StatefulPreviousResponseId,
            previousResponseId = "resp_old",
            background = true,
        )

        val first = TransportTestSupport.collect(transport.stream(request))
        assertEquals("from completions", TransportTestSupport.text(first))
        assertEquals(listOf("responses", "completions"), paths(client))
        assertEquals(WireFormat.ChatCompletions, cache.resolvedFormat(TransportTestSupport.BASE_URL))

        val second = TransportTestSupport.collect(transport.stream(request))
        assertEquals("from completions", TransportTestSupport.text(second))
        assertEquals(listOf("responses", "completions", "completions"), paths(client))

        // A new transport for the same base URL reuses the cached decision.
        val other = AutoTransport("https://api.example.com/v1/", ChatAuth.ApiKey("k"), httpClient = client, cache = cache)
        TransportTestSupport.collect(other.stream(request))
        assertEquals("completions", paths(client).last())
        assertEquals(4, paths(client).size)
    }

    @ParameterizedTest
    @ValueSource(ints = [401, 403, 429, 500, 502])
    fun neverFallsBackOnOtherFailures(status: Int) = runTest {
        val cache = WireFormatCache()
        val client = client(status)
        val transport = AutoTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = client, cache = cache)
        val error = assertThrows<ChatError> { TransportTestSupport.collect(transport.stream(ChatRequest("m", emptyList()))) }
        assertEquals(status, error.httpStatus)
        assertEquals(listOf("responses"), paths(client))
        assertNull(cache.resolvedFormat(TransportTestSupport.BASE_URL))
    }

    @Test
    fun successfulResponsesNeverTouchesCompletions() = runTest {
        val cache = WireFormatCache()
        val client = client(200)
        val transport = AutoTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = client, cache = cache)
        val events = TransportTestSupport.collect(transport.stream(ChatRequest("m", emptyList())))
        assertEquals("from responses", TransportTestSupport.text(events))
        assertEquals(listOf("responses"), paths(client))
        assertNull(cache.resolvedFormat(TransportTestSupport.BASE_URL))
    }

    @Test
    fun cacheIsPerBaseUrlAndResettable() {
        val cache = WireFormatCache()
        cache.record(WireFormat.ChatCompletions, "https://a.example.com/v1")
        assertEquals(WireFormat.ChatCompletions, cache.resolvedFormat("https://a.example.com/v1/"))
        assertNull(cache.resolvedFormat("https://b.example.com/v1"))
        cache.reset()
        assertNull(cache.resolvedFormat("https://a.example.com/v1"))
    }

    @Test
    fun endpointWithAutoFormatBuildsAutoTransport() {
        val endpoint = ChatEndpoint.proxy(TransportTestSupport.BASE_URL, WireFormat.Auto, ChatAuth.None, "m")
        val transport = endpoint.makeTransport()
        assertTrue(transport is AutoTransport)
        assertTrue(transport is ResumableChatTransport)
    }

    private companion object {
        val COMPLETIONS_BODY = TransportTestSupport.sse(
            listOf("""{"id":"c","choices":[{"index":0,"delta":{"content":"from completions"},"finish_reason":"stop"}]}"""),
            done = true,
        )
        val RESPONSES_BODY = TransportTestSupport.sse(
            listOf(
                """{"type":"response.output_text.delta","item_id":"m","delta":"from responses"}""",
                """{"type":"response.completed","response":{"id":"r"}}""",
            ),
        )
    }
}
