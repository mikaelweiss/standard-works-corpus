package dev.openchatui.mcp

import dev.openchatui.models.ChatError
import dev.openchatui.models.JsonValue
import dev.openchatui.models.get
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.jsonString
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import dev.openchatui.transports.HttpRequest
import dev.openchatui.transports.MockHttpResponse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

internal object McpTestSupport {
    const val SERVER_URL = "https://mcp.example.com/mcp"
    const val SESSION_ID = "session-123"

    /** Runs [block] and returns the [ChatError] it throws, failing the test otherwise. */
    suspend fun assertFailsWithChatError(block: suspend () -> Unit): ChatError {
        try {
            block()
        } catch (error: ChatError) {
            return error
        }
        throw AssertionError("Expected a ChatError")
    }

    fun json(text: String): JsonValue = requireNotNull(parseJsonValue(text)) { "Invalid JSON literal: $text" }

    fun method(request: HttpRequest): String? = request.jsonBody?.get("method")?.stringValue

    fun reply(id: JsonValue, result: JsonValue, sessionId: String? = SESSION_ID): MockHttpResponse {
        val headers = linkedMapOf("Content-Type" to "application/json")
        sessionId?.let { headers["Mcp-Session-Id"] = it }
        return MockHttpResponse(
            headers = headers,
            text = jsonObjectOf("jsonrpc" to JsonPrimitive("2.0"), "id" to id, "result" to result).jsonString(),
        )
    }

    fun initializeResult(): JsonValue = json("""{"protocolVersion":"${McpClient.PROTOCOL_VERSION}","serverInfo":{"name":"Example","version":"1.0"}}""")

    /** A well-behaved server that answers every MCP method the client sends. */
    fun server(
        tools: List<JsonValue>,
        callResult: JsonValue = json("""{"content":[{"type":"text","text":"Done"}]}"""),
        resource: JsonValue? = null,
    ): (HttpRequest) -> MockHttpResponse = { request ->
        val id = request.jsonBody?.get("id") ?: JsonNull
        when (method(request)) {
            "initialize" -> reply(id, initializeResult())
            "tools/list" -> reply(id, jsonObjectOf("tools" to JsonArray(tools)))
            "tools/call" -> reply(id, callResult)
            "resources/read" -> reply(id, jsonObjectOf("contents" to JsonArray(listOfNotNull(resource))))
            else -> MockHttpResponse(status = 202, body = ByteArray(0))
        }
    }
}
