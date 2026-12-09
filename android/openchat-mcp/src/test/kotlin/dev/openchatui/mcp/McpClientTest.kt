package dev.openchatui.mcp

import dev.openchatui.mcp.McpTestSupport.SERVER_URL
import dev.openchatui.mcp.McpTestSupport.assertFailsWithChatError
import dev.openchatui.mcp.McpTestSupport.SESSION_ID
import dev.openchatui.mcp.McpTestSupport.json
import dev.openchatui.mcp.McpTestSupport.method
import dev.openchatui.mcp.McpTestSupport.reply
import dev.openchatui.models.ChatError
import dev.openchatui.models.boolValue
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import dev.openchatui.transports.MockHttpClient
import dev.openchatui.transports.MockHttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("MCP client")
class McpClientTest {
    private fun parse(body: String, contentType: String?, expectedId: Int) =
        McpClient.parseResponse(body.toByteArray(Charsets.UTF_8), contentType, expectedId)

    @Test
    @DisplayName("Requests are JSON-RPC 2.0 with an id, method, and params; notifications have no id")
    fun requestBody() {
        val body = requireNotNull(parseJsonValue(McpClient.makeRequestBody(7, "tools/call", jsonObjectOf("name" to JsonPrimitive("search")))))
        assertEquals("2.0", body["jsonrpc"]?.stringValue)
        assertEquals(7, body["id"]?.intValue)
        assertEquals("tools/call", body["method"]?.stringValue)
        assertEquals("search", body["params"]?.get("name")?.stringValue)

        val withoutParams = requireNotNull(parseJsonValue(McpClient.makeRequestBody(1, "ping", null)))
        assertNull(withoutParams["params"])

        val notification = requireNotNull(parseJsonValue(McpClient.makeNotificationBody("notifications/initialized", null)))
        assertEquals("notifications/initialized", notification["method"]?.stringValue)
        assertNull(notification["id"])
        assertNull(notification["params"])
    }

    @Test
    @DisplayName("A plain JSON response returns the result for the matching id")
    fun parsesJson() {
        val result = parse("""{"jsonrpc":"2.0","id":3,"result":{"ok":true}}""", "application/json", 3)
        assertEquals(true, result["ok"]?.boolValue)
    }

    @Test
    @DisplayName("An SSE response skips notifications and other ids")
    fun parsesSse() {
        val stream = """
            event: message
            data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":1}}

            data: {"jsonrpc":"2.0","id":4,"result":{"value":"wrong"}}

            data: {"jsonrpc":"2.0","id":5,"result":{"value":"right"}}

        """.trimIndent() + "\n"
        val result = parse(stream, "text/event-stream; charset=utf-8", 5)
        assertEquals("right", result["value"]?.stringValue)
    }

    @Test
    @DisplayName("SSE with one message per data line and no blank line between them still matches")
    fun parsesSseWithoutSeparators() {
        val stream = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n" +
            "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"value\":\"right\"}}\n"
        val result = parse(stream, "Text/Event-Stream", 2)
        assertEquals("right", result["value"]?.stringValue)
    }

    @Test
    @DisplayName("An SSE stream without a trailing blank line is still read")
    fun parsesUnterminatedSse() {
        val result = parse("data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"n\":1}}", "text/event-stream", 1)
        assertEquals(1, result["n"]?.intValue)
    }

    @Test
    @DisplayName("String ids and batch responses match too")
    fun matchesStringIdsInBatches() {
        val result = parse("""[{"jsonrpc":"2.0","id":"1","result":{"n":1}},{"jsonrpc":"2.0","id":"2","result":{"n":2}}]""", "application/json", 2)
        assertEquals(2, result["n"]?.intValue)
    }

    @Test
    @DisplayName("JSON-RPC errors become tool failures with details kept for logs")
    fun mapsErrors() {
        val error = assertThrows(ChatError::class.java) {
            parse("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Unknown tool"}}""", "application/json", 1)
        }
        assertEquals(ChatError.Kind.ToolFailed, error.kind)
        assertTrue(error.diagnosticMessage.contains("-32602"))
        assertTrue(error.diagnosticMessage.contains("Unknown tool"))
        assertFalse(error.userMessage.contains("Unknown tool"))
        assertFalse(error.userMessage.contains("-32602"))
    }

    @Test
    @DisplayName("A null error alongside a result is not treated as a failure")
    fun nullErrorIsIgnored() {
        val result = parse("""{"jsonrpc":"2.0","id":1,"error":null,"result":{"ok":true}}""", "application/json", 1)
        assertEquals(true, result["ok"]?.boolValue)
    }

    @Test
    @DisplayName("Missing, null, or mismatched ids, missing results, and non-JSON bodies are invalid responses")
    fun invalidResponses() {
        val cases = listOf(
            """{"jsonrpc":"2.0","id":9,"result":{}}""" to "application/json",
            """{"jsonrpc":"2.0","result":{}}""" to "application/json",
            """{"jsonrpc":"2.0","id":null,"result":{}}""" to "application/json",
            """{"jsonrpc":"2.0","id":"one","result":{}}""" to "application/json",
            """{"jsonrpc":"2.0","id":1}""" to "application/json",
            "<html>" to "text/html",
            "" to "application/json",
            "data: not json\n\n" to "text/event-stream",
            "" to "text/event-stream",
        )
        for ((body, contentType) in cases) {
            val error = assertThrows(ChatError::class.java, { parse(body, contentType, 1) }, "Expected failure for $body")
            assertEquals(ChatError.Kind.InvalidResponse, error.kind, "Wrong kind for $body")
        }
    }

    @Test
    @DisplayName("The session id from initialize is sent on later requests with the protocol version")
    fun sessionHeaders() = runTest {
        val http = MockHttpClient(McpTestSupport.server(listOf(json("""{"name":"search","inputSchema":{"type":"object"}}"""))))
        val client = McpClient(SERVER_URL, httpClient = http)
        val tools = client.listTools()
        assertEquals(listOf("search"), tools.map { it.name })
        assertEquals("Example", client.serverInfo?.name)

        val requests = http.requests
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list"), requests.map(::method))
        assertTrue(requests.all { it.method == "POST" && it.url == SERVER_URL })
        assertNull(requests[0].header("Mcp-Session-Id"))
        assertNull(requests[0].header("MCP-Protocol-Version"))
        assertEquals("application/json, text/event-stream", requests[0].header("Accept"))
        assertEquals(SESSION_ID, requests[1].header("Mcp-Session-Id"))
        assertEquals(SESSION_ID, requests[2].header("Mcp-Session-Id"))
        assertEquals(McpClient.PROTOCOL_VERSION, requests[2].header("MCP-Protocol-Version"))
        assertEquals(McpClient.PROTOCOL_VERSION, requests[0].jsonBody?.get("params")?.get("protocolVersion")?.stringValue)
    }

    @Test
    @DisplayName("Each request gets a distinct id that the response must echo")
    fun distinctRequestIds() = runTest {
        val http = MockHttpClient(McpTestSupport.server(emptyList()))
        val client = McpClient(SERVER_URL, httpClient = http)
        client.listTools()
        client.listTools()
        val ids = http.requests.mapNotNull { it.jsonBody?.get("id")?.intValue }
        assertEquals(3, ids.size)
        assertEquals(ids.toSet().size, ids.size)
    }

    @Test
    @DisplayName("A 404 for a live session clears it so the next call initializes again")
    fun expiredSessionReinitializes() = runTest {
        var expireNextList = true
        val server = McpTestSupport.server(emptyList())
        val http = MockHttpClient { request ->
            if (method(request) == "tools/list" && expireNextList) {
                expireNextList = false
                MockHttpResponse(status = 404, text = "Session not found")
            } else {
                server(request)
            }
        }
        val client = McpClient(SERVER_URL, httpClient = http)
        client.initialize()
        val error = assertFailsWithChatError { client.listTools() }
        assertEquals(404, error.httpStatus)
        assertNull(client.serverInfo)

        client.listTools()
        val methods = http.requests.map(::method)
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "initialize", "notifications/initialized", "tools/list"), methods)
        assertNull(http.requests[3].header("Mcp-Session-Id"))
    }

    @Test
    @DisplayName("tools/list follows nextCursor across pages and skips malformed tools")
    fun pagination() = runTest {
        val http = MockHttpClient { request ->
            val body = request.jsonBody
            val id = body?.get("id") ?: JsonNull
            when (method(request)) {
                "initialize" -> reply(id, McpTestSupport.initializeResult())
                "tools/list" -> if (body?.get("params")?.get("cursor")?.stringValue == "page2") {
                    reply(id, json("""{"tools":[{"name":"second"}]}"""))
                } else {
                    reply(id, json("""{"tools":[{"name":"first"},{"title":"Missing a name"}],"nextCursor":"page2"}"""))
                }
                else -> MockHttpResponse(status = 202, body = ByteArray(0))
            }
        }
        val tools = McpClient(SERVER_URL, httpClient = http).listTools()
        assertEquals(listOf("first", "second"), tools.map { it.name })

        val listRequests = http.requests.filter { method(it) == "tools/list" }
        assertNull(listRequests[0].jsonBody?.get("params")?.get("cursor"))
        assertEquals("page2", listRequests[1].jsonBody?.get("params")?.get("cursor")?.stringValue)
    }

    @Test
    @DisplayName("A server that always returns nextCursor stops at the page limit")
    fun paginationLimit() = runTest {
        var page = 0
        val http = MockHttpClient { request ->
            val id = request.jsonBody?.get("id") ?: JsonNull
            when (method(request)) {
                "initialize" -> reply(id, McpTestSupport.initializeResult())
                "tools/list" -> {
                    page += 1
                    reply(id, jsonObjectOf("tools" to JsonArray(listOf(jsonObjectOf("name" to JsonPrimitive("tool$page")))), "nextCursor" to JsonPrimitive("again")))
                }
                else -> MockHttpResponse(status = 202, body = ByteArray(0))
            }
        }
        val tools = McpClient(SERVER_URL, httpClient = http).listTools()
        assertEquals(McpClient.MAXIMUM_TOOL_PAGES, tools.size)
        assertEquals(McpClient.MAXIMUM_TOOL_PAGES, http.requests.count { method(it) == "tools/list" })
    }

    @Test
    @DisplayName("A tools/call result that doesn't decode is an invalid response")
    fun undecodableCallResult() = runTest {
        val http = MockHttpClient(McpTestSupport.server(emptyList(), callResult = json("""{"content":"not an array"}""")))
        val client = McpClient(SERVER_URL, httpClient = http)
        val error = assertFailsWithChatError { client.callTool("search", jsonObjectOf()) }
        assertEquals(ChatError.Kind.InvalidResponse, error.kind)
    }
}
