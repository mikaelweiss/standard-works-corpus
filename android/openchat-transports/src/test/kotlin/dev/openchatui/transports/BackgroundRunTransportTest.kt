package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.arrayValue
import dev.openchatui.models.get
import dev.openchatui.models.stringValue
import dev.openchatui.transports.TransportTestSupport.json
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class BackgroundRunTransportTest {
    private fun transport(client: MockHttpClient): OpenResponsesTransport =
        OpenResponsesTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("sk-test"), mapOf("X-Title" to "Demo"), client)

    private fun parse(payloads: List<String>, skippingThrough: Int? = null): List<ChatStreamEvent> {
        val parser = OpenResponsesEventParser(skippingThrough)
        val events = mutableListOf<ChatStreamEvent>()
        for (payload in payloads) events += parser.handle(SseEvent(data = payload))
        return events + parser.finish()
    }

    private fun sequences(events: List<ChatStreamEvent>): List<Int> =
        events.filterIsInstance<ChatStreamEvent.Sequence>().map { it.value }

    // Request body

    @Test
    fun backgroundForcesStoreAndDropsEncryptedReasoningInclude() {
        val request = ChatRequest(
            model = "m",
            items = listOf(MessageItem(role = MessageRole.User, text = "Hi")),
            store = false,
            background = true,
        )
        val body = OpenResponsesTransport.requestBody(request)
        assertEquals(json("true"), body["background"])
        assertEquals(json("true"), body["store"])
        assertNull(body["include"])
        assertEquals(json("true"), body["stream"])
    }

    @Test
    fun foregroundRequestsOmitBackground() {
        val body = OpenResponsesTransport.requestBody(ChatRequest("m", emptyList()))
        assertNull(body["background"])
        assertEquals(json("false"), body["store"])
        assertEquals(json("""["reasoning.encrypted_content"]"""), body["include"])
    }

    @Test
    fun serverToolOutputsAreNotSentBackAsFunctionOutputs() {
        val items: List<ChatItem> = listOf(
            MessageItem(role = MessageRole.User, text = "Search it"),
            ToolCallItem(id = "mcp_1", callId = "mcp_1", name = "lookup", argumentsJson = "{}", origin = ToolOrigin.Mcp("docs")),
            ToolResultItem(callId = "mcp_1", name = "lookup", output = "server output"),
            ToolCallItem(id = "fc_1", callId = "call_1", name = "get_weather", argumentsJson = "{}"),
            ToolResultItem(callId = "call_1", name = "get_weather", output = "client output"),
        )
        val input = OpenResponsesTransport.inputItems(items)
        val outputs = input.filter { it["type"]?.stringValue == "function_call_output" }
        assertEquals(listOf("call_1"), outputs.map { it["call_id"]?.stringValue })
        assertFalse(input.any { it["call_id"]?.stringValue == "mcp_1" })

        // Chat Completions history stays valid too: no tool message without its call.
        val messages = ChatCompletionsTransport.messages(ChatRequest("m", items))
        assertEquals(listOf("call_1"), messages.filter { it["role"]?.stringValue == "tool" }.map { it["tool_call_id"]?.stringValue })
        val assistantCalls = messages.mapNotNull { it["tool_calls"]?.arrayValue }.flatten()
        assertEquals(1, assistantCalls.size)
    }

    // Resume and cancel

    @Test
    fun resumeRequestsTheRunStreamAfterTheLastSequence() = runTest {
        val body = TransportTestSupport.sse(
            listOf(
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":" world","sequence_number":8}""",
                """{"type":"response.completed","response":{"id":"resp_1","status":"completed"},"sequence_number":9}""",
            ),
        )
        val client = MockHttpClient(MockHttpResponse(text = body))
        val events = TransportTestSupport.collect(transport(client).resume("resp_1", afterSequence = 7))

        val request = client.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://api.example.com/v1/responses/resp_1?stream=true&starting_after=7", request.url)
        assertEquals("text/event-stream", request.header("Accept"))
        assertEquals("Bearer sk-test", request.header("Authorization"))
        assertEquals("Demo", request.header("X-Title"))
        assertNull(request.body)
        assertEquals(" world", TransportTestSupport.text(events))
        assertEquals(listOf(8, 9), sequences(events))
        assertEquals(FinishReason.Stop, TransportTestSupport.finishReason(events))
    }

    @Test
    fun resumeWithoutSequenceStartsFromTheBeginning() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = ""))
        TransportTestSupport.collect(transport(client).resume("resp_1", afterSequence = null))
        assertEquals("https://api.example.com/v1/responses/resp_1?stream=true", client.requests.single().url)
    }

    @ParameterizedTest
    @ValueSource(strings = ["../../admin", "resp_1/cancel", "resp?x=1&stream=false", "resp#frag", "a b/%2e%2e", "..", "résp"])
    fun runIdsCannotEscapeTheirPathSegment(runId: String) = runTest {
        val client = MockHttpClient(MockHttpResponse(text = ""))
        val resumable = transport(client)
        TransportTestSupport.collect(resumable.resume(runId, afterSequence = 3))
        resumable.cancel(runId)

        val resume = URI(client.requests.first().url)
        assertEquals("api.example.com", resume.host)
        assertNull(resume.rawFragment)
        assertEquals("stream=true&starting_after=3", resume.rawQuery)
        // One encoded segment after /v1/responses/, which decodes back to the exact ID.
        val path = resume.rawPath
        assertTrue(path.startsWith("/v1/responses/"), path)
        val segment = path.removePrefix("/v1/responses/")
        assertFalse(segment.contains('/'), segment)
        assertEquals(runId, URLDecoder.decode(segment, Charsets.UTF_8))

        assertEquals("https://api.example.com/v1/responses/$segment/cancel", client.requests.last().url)
    }

    @Test
    fun emptyRunIdFailsWithoutANetworkRequest() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = ""))
        assertThrows<ChatError> { transport(client).cancel("") }
        assertThrows<ChatError> { TransportTestSupport.collect(transport(client).resume("", afterSequence = null)) }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun cancelPostsToTheCancelEndpoint() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = """{"id":"resp_1","status":"cancelled"}"""))
        transport(client).cancel("resp_1")
        val request = client.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.example.com/v1/responses/resp_1/cancel", request.url)
        assertEquals("Bearer sk-test", request.header("Authorization"))
    }

    @Test
    fun cancelFailureSurfacesAsChatError() = runTest {
        val client = MockHttpClient(MockHttpResponse(status = 500, text = "boom"))
        val error = assertThrows<ChatError> { transport(client).cancel("resp_1") }
        assertEquals(ChatError.Kind.ServerUnavailable, error.kind)
    }

    @Test
    fun expiredRunReportsNotFound() = runTest {
        val client = MockHttpClient(MockHttpResponse(status = 404, text = """{"error":{"message":"No response found"}}"""))
        val error = assertThrows<ChatError> {
            TransportTestSupport.collect(transport(client).resume("resp_gone", afterSequence = 4))
        }
        assertEquals(ChatError.Kind.NotFound, error.kind)
    }

    @Test
    fun autoTransportRefusesBackgroundRunsAfterFallingBack() = runTest {
        val cache = WireFormatCache()
        cache.record(WireFormat.ChatCompletions, TransportTestSupport.BASE_URL)
        val client = MockHttpClient(MockHttpResponse(text = ""))
        val auto = AutoTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = client, cache = cache)
        val resume = assertThrows<ChatError> { TransportTestSupport.collect(auto.resume("resp_1", afterSequence = null)) }
        assertEquals(ChatError.Kind.UnsupportedEndpoint, resume.kind)
        val cancel = assertThrows<ChatError> { auto.cancel("resp_1") }
        assertEquals(ChatError.Kind.UnsupportedEndpoint, cancel.kind)
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun autoTransportDelegatesBackgroundRunsToOpenResponses() = runTest {
        val client = MockHttpClient(MockHttpResponse(text = ""))
        val auto: ResumableChatTransport =
            AutoTransport(TransportTestSupport.BASE_URL, ChatAuth.ApiKey("k"), httpClient = client, cache = WireFormatCache())
        TransportTestSupport.collect(auto.resume("resp_1", afterSequence = 2))
        auto.cancel("resp_1")
        assertEquals(
            listOf(
                "GET https://api.example.com/v1/responses/resp_1?stream=true&starting_after=2",
                "POST https://api.example.com/v1/responses/resp_1/cancel",
            ),
            client.requests.map { "${it.method} ${it.url}" },
        )
    }

    // Parser

    @Test
    fun sequenceNumbersFollowTheEventsTheyNumber() {
        val events = parse(
            listOf(
                """{"type":"response.created","response":{"id":"resp_1","model":"m"},"sequence_number":0}""",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":"Hi","sequence_number":1}""",
            ),
        )
        assertEquals(
            listOf(
                ChatStreamEvent.ResponseStarted("resp_1", "m"),
                ChatStreamEvent.Sequence(0),
                ChatStreamEvent.TextDelta("msg_1", "Hi"),
                ChatStreamEvent.Sequence(1),
            ),
            events.take(4),
        )
    }

    @Test
    fun replayedEventsAtOrBeforeTheResumePointAreSkipped() {
        val events = parse(
            listOf(
                """{"type":"response.created","response":{"id":"resp_1"},"sequence_number":0}""",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":"Hello","sequence_number":1}""",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":" again","sequence_number":2}""",
                """{"type":"response.output_text.delta","item_id":"msg_1","delta":" there","sequence_number":3}""",
            ),
            skippingThrough = 2,
        )
        assertEquals(" there", TransportTestSupport.text(events))
        assertEquals(listOf(3), sequences(events))
    }

    @Test
    fun queuedStartsTheResponse() {
        val events = parse(listOf("""{"type":"response.queued","response":{"id":"resp_q","status":"queued"},"sequence_number":0}"""))
        assertEquals(ChatStreamEvent.ResponseStarted("resp_q", null), events.first())
    }

    @Test
    fun cancelledFinishesWithCancelled() {
        val events = parse(
            listOf(
                """{"type":"response.in_progress","response":{"id":"resp_1"}}""",
                """{"type":"response.cancelled","response":{"id":"resp_1","status":"cancelled"}}""",
            ),
        )
        assertEquals(FinishReason.Cancelled, TransportTestSupport.finishReason(events))
        assertEquals(1, events.filterIsInstance<ChatStreamEvent.Completed>().size)
    }

    @Test
    fun serverSideToolCallsBecomeServerCallsWithResults() {
        val events = parse(
            listOf(
                """{"type":"response.output_item.done","item":{"type":"mcp_call","id":"mcp_1","server_label":"docs","name":"lookup","arguments":"{\"q\":\"swift\"}","output":"Found 3 pages","error":null,"status":"completed"}}""",
                """{"type":"response.output_item.done","item":{"type":"mcp_call","id":"mcp_2","server_label":"docs","name":"lookup","arguments":"{}","output":null,"error":"Timed out"}}""",
                """{"type":"response.output_item.done","item":{"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","query":"lisbon weather"}}}""",
                """{"type":"response.output_item.done","item":{"type":"code_interpreter_call","id":"ci_1","status":"completed","code":"print(2)","outputs":[{"type":"logs","logs":"2"}]}}""",
                """{"type":"response.output_item.done","item":{"type":"file_search_call","id":"fs_1","status":"completed","queries":["plan"],"results":[{"filename":"plan.md"}]}}""",
                """{"type":"response.output_item.done","item":{"type":"function_call_output","id":"fco_1","call_id":"call_9","output":"{\"ok\":true}"}}""",
            ),
        )
        val calls = TransportTestSupport.completedCalls(events)
        assertEquals(listOf("lookup", "lookup", "web_search", "code_interpreter", "file_search"), calls.map { it.name })
        assertEquals(ToolOrigin.Mcp("docs"), calls[0].origin)
        assertEquals("""{"q":"swift"}""", calls[0].argumentsJson)
        assertEquals(ToolOrigin.Server, calls[2].origin)
        assertEquals("lisbon weather", calls[2].arguments?.get("query")?.stringValue)
        assertTrue(calls.all { it.origin.isServerSide && it.approval == ToolApprovalState.NotRequired })

        val results = TransportTestSupport.toolResults(events)
        assertEquals(listOf("mcp_1", "mcp_2", "ci_1", "fs_1", "call_9"), results.map { it.callId })
        assertEquals("Found 3 pages", results[0].output)
        assertFalse(results[0].isError)
        assertEquals("Timed out", results[1].output)
        assertTrue(results[1].isError)
        assertEquals("""{"ok":true}""", results[4].output)
        // Server tools never make the client think it has calls to run.
        assertEquals(FinishReason.Stop, TransportTestSupport.finishReason(events))
    }

    @Test
    fun mcpApprovalRequestsArrivePending() {
        val events = parse(
            listOf(
                """{"type":"response.output_item.done","item":{"type":"mcp_approval_request","id":"apr_1","server_label":"crm","name":"delete_contact","arguments":"{\"id\":7}"}}""",
            ),
        )
        val call = TransportTestSupport.completedCalls(events).single()
        assertEquals("apr_1", call.callId)
        assertEquals(ToolOrigin.Mcp("crm"), call.origin)
        assertEquals(ToolApprovalState.Pending, call.approval)
    }

    @Test
    fun malformedServerItemsAndSequencesNeverThrow() {
        val events = parse(
            listOf(
                """{"type":"response.output_item.done","item":{"type":"mcp_call"}}""",
                """{"type":"response.output_item.done","item":{"type":"function_call_output","output":5}}""",
                """{"type":"response.output_item.done","item":{"type":"code_interpreter_call","outputs":"not a list","status":42}}""",
                """{"type":"response.output_item.done","item":{"type":"web_search_call","action":null},"sequence_number":"seven"}""",
                """{"type":"response.output_text.delta","item_id":"m","delta":"ok","sequence_number":-1}""",
                """{"type":"response.cancelled"}""",
            ),
        )
        assertEquals("ok", TransportTestSupport.text(events))
        assertEquals(FinishReason.Cancelled, TransportTestSupport.finishReason(events))
    }
}
