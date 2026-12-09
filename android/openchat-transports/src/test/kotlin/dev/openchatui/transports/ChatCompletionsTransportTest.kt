package dev.openchatui.transports

import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.FinishReason
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.TokenUsage
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.arrayValue
import dev.openchatui.models.get
import dev.openchatui.models.stringValue
import dev.openchatui.transports.TransportTestSupport.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ChatCompletionsTransportTest {
    private suspend fun stream(payloads: List<String>, chunkSize: Int = 0): List<ChatStreamEvent> {
        val data = TransportTestSupport.sse(payloads, done = true).toByteArray()
        val chunks = if (chunkSize > 0) TransportTestSupport.chunks(data, chunkSize) else listOf(data)
        val transport = ChatCompletionsTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = MockHttpClient(MockHttpResponse(chunks = chunks)))
        return TransportTestSupport.collect(transport.stream(ChatRequest("m", emptyList())))
    }

    private fun content(text: String): String =
        """{"id":"c1","model":"m","choices":[{"index":0,"delta":{"content":${JsonPrimitive(text)}}}]}"""

    @Test
    fun reasoningContentFieldBecomesReasoning() = runTest {
        val events = stream(
            listOf(
                """{"id":"c1","model":"m","choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"Think "}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"reasoning_content":"hard."}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"content":"Answer."}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                """{"id":"c1","choices":[],"usage":{"prompt_tokens":5,"completion_tokens":9,"completion_tokens_details":{"reasoning_tokens":4}}}""",
            ),
        )
        assertEquals(ChatStreamEvent.ResponseStarted("c1", "m"), events.first())
        assertEquals("Think hard.", TransportTestSupport.reasoningText(events))
        assertEquals("Answer.", TransportTestSupport.text(events))
        val completed = events.filterIsInstance<ChatStreamEvent.ReasoningCompleted>()
        assertEquals(1, completed.size)
        assertEquals("Think hard.", completed.single().item.content)
        assertTrue(events.contains(ChatStreamEvent.Usage(TokenUsage(inputTokens = 5, outputTokens = 9, reasoningTokens = 4))))
        assertEquals(ChatStreamEvent.Completed("c1", FinishReason.Stop), events.last())
    }

    @Test
    fun reasoningFieldIsAlsoAccepted() = runTest {
        val events = stream(
            listOf(
                """{"id":"c1","choices":[{"index":0,"delta":{"reasoning":"Step one."}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"content":"Done"},"finish_reason":"stop"}]}""",
            ),
        )
        assertEquals("Step one.", TransportTestSupport.reasoningText(events))
        assertEquals("Done", TransportTestSupport.text(events))
    }

    @Test
    fun noReasoningMeansNoReasoningItem() = runTest {
        val events = stream(listOf(content("Plain answer")))
        assertFalse(events.any { it is ChatStreamEvent.ReasoningCompleted })
        assertEquals("Plain answer", TransportTestSupport.text(events))
    }

    @Test
    fun thinkTagsSplitAcrossChunksAreSeparated() = runTest {
        val events = stream(
            listOf(content("<thi"), content("nk>Let me"), content(" think</th"), content("ink>\n\nThe answer"), content(" is 4 < 5.")),
            chunkSize = 3,
        )
        assertEquals("Let me think", TransportTestSupport.reasoningText(events))
        assertEquals("The answer is 4 < 5.", TransportTestSupport.text(events))
    }

    @Test
    fun thinkSplitterIsIndependentOfSplitPosition() {
        val input = "Intro <think>step 1\nstep 2</think>\n\nFinal <b>answer</b> with <thinking> text"
        fun run(pieces: List<String>): Pair<String, String> {
            val splitter = ThinkTagSplitter()
            val text = StringBuilder()
            val reasoning = StringBuilder()
            for (segment in pieces.flatMap { splitter.feed(it) } + splitter.finish()) {
                when (segment) {
                    is ThinkTagSplitter.Segment.Text -> text.append(segment.text)
                    is ThinkTagSplitter.Segment.Reasoning -> reasoning.append(segment.text)
                }
            }
            return text.toString() to reasoning.toString()
        }
        val expected = run(listOf(input))
        assertEquals("Intro Final <b>answer</b> with <thinking> text", expected.first)
        assertEquals("step 1\nstep 2", expected.second)
        for (split in 0..input.length) {
            assertEquals(expected, run(listOf(input.substring(0, split), input.substring(split))), "split at $split")
        }
        assertEquals(expected, run(input.map { it.toString() }))
    }

    @Test
    fun heldPartialTagIsFlushedAtEnd() {
        val splitter = ThinkTagSplitter()
        assertEquals(listOf(ThinkTagSplitter.Segment.Text("a ")), splitter.feed("a <"))
        assertEquals(listOf(ThinkTagSplitter.Segment.Text("<")), splitter.finish())
    }

    @Test
    fun toolCallsAccumulateByIndex() = runTest {
        val events = stream(
            listOf(
                """{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"get_weather","arguments":""}}]}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"get_time","arguments":"{\"tz\":"}}]}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"city\":"}}]}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"function":{"arguments":"\"UTC\"}"}}]}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"Paris\"}"}}]}}]}""",
                """{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            ),
            chunkSize = 11,
        )
        val calls = TransportTestSupport.completedCalls(events)
        assertEquals(listOf("call_a", "call_b"), calls.map { it.callId })
        assertEquals(listOf("get_weather", "get_time"), calls.map { it.name })
        assertEquals(listOf("""{"city":"Paris"}""", """{"tz":"UTC"}"""), calls.map { it.argumentsJson })
        assertTrue(calls.all { it.origin == ToolOrigin.Client })
        assertTrue(events.contains(ChatStreamEvent.ToolCallStarted("fc_call_a", "call_a", "get_weather")))
        assertEquals(FinishReason.ToolCalls, TransportTestSupport.finishReason(events))
    }

    @Test
    fun toolCallWithoutFinishReasonCompletesAtEndOfStream() = runTest {
        val events = stream(listOf("""{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"ping"}}]}}]}"""))
        val call = TransportTestSupport.completedCalls(events).single()
        assertEquals("{}", call.argumentsJson)
        assertTrue(call.callId.isNotEmpty())
        assertEquals(FinishReason.ToolCalls, TransportTestSupport.finishReason(events))
    }

    @Test
    fun midStreamErrorThrowsPlainError() = runTest {
        val error = assertThrows<ChatError> {
            stream(listOf(content("Hi"), """{"error":{"message":"Upstream overloaded at 10.0.0.1","code":"server_error"}}"""))
        }
        assertEquals(ChatError.Kind.ServerUnavailable, error.kind)
        assertFalse(error.userMessage.contains("10.0.0.1"))
    }

    @Test
    fun requestBodyMapsHistory() {
        val image = ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "a.jpg", mimeType = "image/jpeg", url = "https://example.com/a.jpg")
        val items: List<ChatItem> = listOf(
            MessageItem(role = MessageRole.User, text = "Weather?"),
            ReasoningItem(summary = listOf("hidden"), encryptedContent = "x"),
            MessageItem(role = MessageRole.Assistant, text = "Checking."),
            ToolCallItem(callId = "c1", name = "get_weather", argumentsJson = "{}"),
            ToolCallItem(callId = "c2", name = "get_time", argumentsJson = "{}"),
            ToolResultItem(callId = "c1", name = "get_weather", output = "sunny"),
            ToolResultItem(callId = "c2", name = "get_time", output = "noon"),
            MessageItem(role = MessageRole.Assistant, text = ""),
            MessageItem(role = MessageRole.User, parts = listOf(MessagePart.Text("And this?"), MessagePart.Image(image))),
            ToolCallItem(callId = "c3", name = "lookup", argumentsJson = "{}"),
        )
        val request = ChatRequest(
            model = "m",
            items = items,
            instructions = "System prompt",
            tools = listOf(ChatToolDefinition(name = "get_weather", description = "Weather")),
            toolChoice = ToolChoice.Function("get_weather"),
            reasoningEffort = ReasoningEffort.Low,
            maxOutputTokens = 256,
        )
        val body = ChatCompletionsTransport.requestBody(request)
        assertEquals("low", body["reasoning_effort"]?.stringValue)
        assertEquals(json("""{"include_usage":true}"""), body["stream_options"])
        assertEquals(json("256"), body["max_tokens"])
        assertEquals(json("""{"type":"function","function":{"name":"get_weather"}}"""), body["tool_choice"])
        assertEquals("get_weather", body["tools"]?.get(0)?.get("function")?.get("name")?.stringValue)

        val messages = body["messages"]!!.arrayValue!!
        assertEquals(listOf("system", "user", "assistant", "tool", "tool", "user", "assistant"), messages.map { it["role"]?.stringValue })
        assertEquals("Weather?", messages[1]["content"]?.stringValue)
        assertEquals("Checking.", messages[2]["content"]?.stringValue)
        assertEquals(listOf("c1", "c2"), messages[2]["tool_calls"]?.arrayValue?.mapNotNull { it["id"]?.stringValue })
        assertEquals(json("""{"role":"tool","tool_call_id":"c1","content":"sunny"}"""), messages[3])
        assertEquals(json("""{"type":"image_url","image_url":{"url":"https://example.com/a.jpg"}}"""), messages[5]["content"]?.get(1))
        assertEquals(JsonNull, messages[6]["content"])
        assertEquals("lookup", messages[6]["tool_calls"]?.get(0)?.get("function")?.get("name")?.stringValue)
    }

    @Test
    fun serverSideToolCallsAreOmittedFromHistory() {
        val items: List<ChatItem> = listOf(
            MessageItem(role = MessageRole.User, text = "Look it up"),
            ToolCallItem(id = "ws_1", callId = "ws_1", name = "web_search", argumentsJson = "{}", origin = ToolOrigin.Server),
            ToolResultItem(callId = "ws_1", name = "web_search", output = "results"),
            MessageItem(role = MessageRole.Assistant, text = "Found it."),
        )
        val messages = ChatCompletionsTransport.messages(ChatRequest("m", items))
        assertEquals(listOf("user", "assistant"), messages.map { it["role"]?.stringValue })
        assertTrue(messages.none { it["tool_calls"] != null })
    }

    @Test
    fun postsToChatCompletionsPath() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = TransportTestSupport.sse(listOf(content("x")), done = true)))
        val transport = ChatCompletionsTransport("https://api.example.com/v1/", ChatAuth.ApiKey("k"), httpClient = client)
        TransportTestSupport.collect(transport.stream(ChatRequest("m", emptyList())))
        val request = client.requests.single()
        assertEquals("https://api.example.com/v1/chat/completions", request.url)
        assertEquals("POST", request.method)
        assertEquals("text/event-stream", request.header("Accept"))
    }
}
