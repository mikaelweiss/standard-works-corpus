package dev.openchatui.transports

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.FinishReason
import dev.openchatui.models.JsonSchemaValue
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class OpenResponsesTransportTest {
    private val image = ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "photo.png", mimeType = "image/png", data = byteArrayOf(1, 2, 3))
    private val pdf = ChatAttachment(kind = ChatAttachment.Kind.File, filename = "notes.pdf", mimeType = "application/pdf", data = byteArrayOf(4, 5))

    private val history: List<ChatItem> = listOf(
        MessageItem(id = "u1", role = MessageRole.User, parts = listOf(MessagePart.Text("What's in these?"), MessagePart.Image(image), MessagePart.File(pdf))),
        ReasoningItem(id = "rs_1", summary = listOf("Looking at both files."), encryptedContent = "gAAAA-opaque=="),
        ReasoningItem(id = "rs_plain", summary = listOf("No blob, so not sent.")),
        MessageItem(id = "a1", role = MessageRole.Assistant, text = "Let me check the weather too."),
        ToolCallItem(id = "fc_1", callId = "call_1", name = "get_weather", argumentsJson = """{"city":"Lisbon"}"""),
        ToolCallItem(id = "ws_1", callId = "ws_1", name = "web_search", argumentsJson = "{}", origin = ToolOrigin.Server),
        ToolResultItem(callId = "call_1", name = "get_weather", output = """{"temp":18}"""),
        ArtifactItem(kind = ArtifactKind.File, title = "x", mimeType = "text/plain", storage = ArtifactStorage.Inline("x")),
    )

    private val weatherTool = ChatToolDefinition(
        name = "get_weather",
        description = "Get the weather for a city.",
        parameters = JsonSchemaValue.Object(mapOf("city" to JsonSchemaValue.String("City name")), required = listOf("city")),
    )

    private fun transport(response: MockHttpResponse, auth: ChatAuth = ChatAuth.ApiKey("k")): OpenResponsesTransport =
        OpenResponsesTransport(TransportTestSupport.BASE_URL, auth, httpClient = MockHttpClient(response))

    @Test
    fun reasoningItemsGoBackExactlyAsReceived() {
        val signed = """{"id":"rs_tmp_1","type":"reasoning","status":"completed","content":[{"type":"reasoning_text","text":"Shortest verse first."}],"summary":[],"signature":"CAQSvQ=="}"""
        val events = OpenResponsesEventParser().handle(SseEvent(data = """{"type":"response.output_item.done","item":$signed}"""))
        val reasoning = events.filterIsInstance<ChatStreamEvent.ReasoningCompleted>().single().item
        assertEquals("Shortest verse first.", reasoning.content)
        assertNull(reasoning.encryptedContent)

        val body = OpenResponsesTransport.requestBody(ChatRequest(model = "m", items = listOf(reasoning)))
        assertEquals(json(signed), body["input"]?.arrayValue?.first())
    }

    @Test
    fun reasoningWithoutAnythingToReplayIsLeftOut() {
        val body = OpenResponsesTransport.requestBody(ChatRequest(model = "m", items = listOf(ReasoningItem(id = "r", content = "Local only."))))
        assertEquals(0, body["input"]?.arrayValue?.size)
    }

    @Test
    fun statelessBodyPreservesEncryptedReasoningAndMapsItems() {
        val request = ChatRequest(
            model = "gpt-test",
            items = history,
            instructions = "Be brief.",
            tools = listOf(weatherTool),
            reasoningEffort = ReasoningEffort.High,
        )
        val body = OpenResponsesTransport.requestBody(request)

        assertEquals(json("\"gpt-test\""), body["model"])
        assertEquals(json("true"), body["stream"])
        assertEquals(json("false"), body["store"])
        assertEquals(json("\"Be brief.\""), body["instructions"])
        assertEquals(json("""["reasoning.encrypted_content"]"""), body["include"])
        assertNull(body["previous_response_id"])
        assertEquals(json("""{"effort":"high","summary":"auto"}"""), body["reasoning"])
        assertEquals(json("\"auto\""), body["tool_choice"])

        val tool = body["tools"]?.get(0)!!
        assertEquals("function", tool["type"]?.stringValue)
        assertEquals("get_weather", tool["name"]?.stringValue)
        assertEquals(json("""["city"]"""), tool["parameters"]?.get("required"))

        val input = body["input"]!!.arrayValue!!
        assertEquals(listOf("message", "reasoning", "message", "function_call", "function_call_output"), input.map { it["type"]?.stringValue })

        val content = input[0]["content"]!!.arrayValue!!
        assertEquals(json("""{"type":"input_text","text":"What's in these?"}"""), content[0])
        assertEquals(json("""{"type":"input_image","image_url":"data:image/png;base64,AQID"}"""), content[1])
        assertEquals(json("""{"type":"input_file","filename":"notes.pdf","file_data":"data:application/pdf;base64,BAU="}"""), content[2])

        assertEquals("gAAAA-opaque==", input[1]["encrypted_content"]?.stringValue)
        assertEquals("rs_1", input[1]["id"]?.stringValue)
        assertEquals("Looking at both files.", input[1]["summary"]?.get(0)?.get("text")?.stringValue)

        assertEquals("assistant", input[2]["role"]?.stringValue)
        assertEquals("output_text", input[2]["content"]?.get(0)?.get("type")?.stringValue)
        assertEquals(json("""{"type":"function_call","call_id":"call_1","name":"get_weather","arguments":"{\"city\":\"Lisbon\"}"}"""), input[3])
        assertEquals(json("""{"type":"function_call_output","call_id":"call_1","output":"{\"temp\":18}"}"""), input[4])
    }

    @Test
    fun statefulBodyUsesPreviousResponseIdWithoutInclude() {
        val request = ChatRequest(
            model = "m",
            items = listOf(MessageItem(role = MessageRole.User, text = "Next")),
            historyMode = HistoryMode.StatefulPreviousResponseId,
            previousResponseId = "resp_123",
            store = true,
        )
        val body = OpenResponsesTransport.requestBody(request)
        assertEquals("resp_123", body["previous_response_id"]?.stringValue)
        assertNull(body["include"])
        assertEquals(json("true"), body["store"])
        assertNull(body["tools"])
        assertNull(body["reasoning"])
    }

    @Test
    fun reasoningEffortNoneOmitsSummary() {
        val body = OpenResponsesTransport.requestBody(ChatRequest("m", emptyList(), reasoningEffort = ReasoningEffort.None))
        assertEquals(json("""{"effort":"none"}"""), body["reasoning"])
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 5, 64, 100_000])
    fun parsesRecordedStreamRegardlessOfChunking(chunkSize: Int) = runTest {
        val client = MockHttpClient(MockHttpResponse(chunks = TransportTestSupport.chunks(FIXTURE.toByteArray(), chunkSize)))
        val transport = OpenResponsesTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("sk-test"), mapOf("X-Title" to "Demo"), client)
        val events = TransportTestSupport.collect(transport.stream(ChatRequest("gpt-test", emptyList())))

        assertEquals(ChatStreamEvent.ResponseStarted("resp_1", "gpt-test"), events.first())
        assertEquals("Checking the forecast.", TransportTestSupport.reasoningText(events))
        assertEquals("Sunny in Lisbon 🌞.", TransportTestSupport.text(events))

        val reasoning = events.filterIsInstance<ChatStreamEvent.ReasoningCompleted>().map { it.item }
        assertEquals("enc==", reasoning.first().encryptedContent)
        assertEquals(listOf("Checking the forecast."), reasoning.first().summary)

        val citation = events.filterIsInstance<ChatStreamEvent.Citation>().first().citation
        assertEquals("https://example.com/w", citation.url)
        assertEquals("Forecast", citation.title)
        assertEquals(5, citation.endIndex)

        assertTrue(events.contains(ChatStreamEvent.ToolCallStarted("fc_1", "call_9", "get_weather")))
        val calls = TransportTestSupport.completedCalls(events)
        assertEquals(1, calls.size)
        assertEquals("""{"city":"Porto"}""", calls.single().argumentsJson)
        assertEquals("call_9", calls.single().callId)
        assertEquals(ToolOrigin.Client, calls.single().origin)

        assertTrue(events.contains(ChatStreamEvent.Usage(TokenUsage(inputTokens = 12, outputTokens = 30, reasoningTokens = 20, cachedInputTokens = 4))))
        assertEquals(ChatStreamEvent.Completed("resp_1", FinishReason.ToolCalls), events.last())

        val request = client.requests.single()
        assertEquals("https://api.example.com/v1/responses", request.url)
        assertEquals("POST", request.method)
        assertEquals("Bearer sk-test", request.header("Authorization"))
        assertEquals("text/event-stream", request.header("Accept"))
        assertEquals("application/json", request.header("Content-Type"))
        assertEquals("Demo", request.header("X-Title"))
        assertEquals("gpt-test", request.jsonBody?.get("model")?.stringValue)
    }

    @Test
    fun incompleteResponseReportsLength() {
        val parser = OpenResponsesEventParser()
        val events = parser.handle(SseEvent(data = """{"type":"response.incomplete","response":{"id":"r","incomplete_details":{"reason":"max_output_tokens"}}}"""))
        assertEquals(ChatStreamEvent.Completed("r", FinishReason.Length), events.last())
        assertTrue(parser.finish().isEmpty())
    }

    @Test
    fun contentFilteredIncompleteResponseReportsContentFilter() {
        val parser = OpenResponsesEventParser()
        val events = parser.handle(SseEvent(data = """{"type":"response.incomplete","response":{"id":"r","incomplete_details":{"reason":"content_filter"}}}"""))
        assertEquals(ChatStreamEvent.Completed("r", FinishReason.ContentFilter), events.last())
    }

    @Test
    fun streamWithoutTerminalEventStillCompletes() {
        val parser = OpenResponsesEventParser()
        parser.handle(SseEvent(data = """{"type":"response.output_text.delta","item_id":"m","delta":"hi"}"""))
        assertEquals(listOf(ChatStreamEvent.Completed(null, FinishReason.Stop)), parser.finish())
    }

    @Test
    fun failedEventThrowsPlainLanguageError() = runTest {
        val body = TransportTestSupport.sse(
            listOf(
                """{"type":"response.created","response":{"id":"r"}}""",
                """{"type":"response.failed","response":{"id":"r","error":{"code":"rate_limit_exceeded","message":"Rate limit reached for org-abc on https://api.example.com"}}}""",
            ),
        )
        val error = assertThrows<ChatError> {
            TransportTestSupport.collect(transport(MockHttpResponse(text = body), ChatAuth.None).stream(ChatRequest("m", emptyList())))
        }
        assertEquals(ChatError.Kind.RateLimited, error.kind)
        assertFalse(error.userMessage.contains("org-abc"))
        assertFalse(error.userMessage.contains("https://"))
        assertTrue(error.diagnosticMessage.contains("org-abc"))
    }

    @ParameterizedTest
    @MethodSource("httpFailures")
    fun httpErrorsMapToPlainLanguage(status: Int, kind: ChatError.Kind) = runTest {
        val response = MockHttpResponse(
            status = status,
            headers = mapOf("Retry-After" to "7"),
            text = """{"error":{"message":"Incorrect API key provided: sk-abc. See https://example.com"}}""",
        )
        val error = assertThrows<ChatError> {
            TransportTestSupport.collect(transport(response).stream(ChatRequest("m", emptyList())))
        }
        assertEquals(kind, error.kind)
        assertEquals(status, error.httpStatus)
        assertEquals(7.0, error.retryAfter)
        assertFalse(error.userMessage.contains(status.toString()))
        assertFalse(error.userMessage.contains("sk-abc"))
        assertFalse(error.userMessage.contains("http"))
    }

    @Test
    fun missingCredentialFailsBeforeNetwork() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = ""))
        val transport = OpenResponsesTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("  "), httpClient = client)
        val error = assertThrows<ChatError> {
            TransportTestSupport.collect(transport.stream(ChatRequest("m", emptyList())))
        }
        assertEquals(ChatError(ChatError.Kind.NotConfigured, "Empty credential"), error)
        assertTrue(client.requests.isEmpty())
    }

    companion object {
        @JvmStatic
        fun httpFailures(): List<Arguments> = listOf(
            Arguments.of(401, ChatError.Kind.Unauthorized),
            Arguments.of(403, ChatError.Kind.Forbidden),
            Arguments.of(429, ChatError.Kind.RateLimited),
            Arguments.of(500, ChatError.Kind.ServerUnavailable),
            Arguments.of(503, ChatError.Kind.ServerUnavailable),
        )

        private val FIXTURE: String = TransportTestSupport.sse(
            listOf(
                """{"type":"response.created","response":{"id":"resp_1","model":"gpt-test","status":"in_progress"}}""",
                """{"type":"response.in_progress","response":{"id":"resp_1"}}""",
                """{"type":"response.output_item.added","item":{"type":"reasoning","id":"rs_1"}}""",
                """{"type":"response.reasoning_summary_text.delta","item_id":"rs_1","delta":"Checking "}""",
                """{"type":"response.reasoning_summary_text.delta","item_id":"rs_1","delta":"the forecast."}""",
                """{"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"Checking the forecast."}],"encrypted_content":"enc=="}}""",
                "{not json",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":"Sunny in "}""",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":"Lisbon 🌞."}""",
                """{"type":"response.output_text.annotation.added","item_id":"msg_1","annotation":{"type":"url_citation","url":"https://example.com/w","title":"Forecast","start_index":0,"end_index":5}}""",
                """{"type":"response.output_item.added","item":{"type":"function_call","id":"fc_1","call_id":"call_9","name":"get_weather","arguments":""}}""",
                """{"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"{\"city\":"}""",
                """{"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"\"Porto\"}"}""",
                """{"type":"response.output_item.done","item":{"type":"function_call","id":"fc_1","call_id":"call_9","name":"get_weather","arguments":"{\"city\":\"Porto\"}"}}""",
                """{"type":"response.some_future_event","foo":1}""",
                """{"type":"response.completed","response":{"id":"resp_1","status":"completed","usage":{"input_tokens":12,"output_tokens":30,"input_tokens_details":{"cached_tokens":4},"output_tokens_details":{"reasoning_tokens":20}}}}""",
            ),
            eventNames = true,
        )
    }
}
