package dev.openchatui.mcp

import dev.openchatui.models.ChatError
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.arrayValue
import dev.openchatui.models.doubleValue
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.jsonString
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import dev.openchatui.transports.AuthProvider
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.HttpClient
import dev.openchatui.transports.HttpRequest
import dev.openchatui.transports.SseParser
import dev.openchatui.transports.UrlConnectionHttpClient
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A Model Context Protocol client over Streamable HTTP (JSON-RPC 2.0).
 *
 * Every request is a `POST` to [serverUrl] that accepts either a JSON body or an SSE stream. The
 * session ID from `initialize` is sent on later requests along with the protocol version.
 * Failures throw [ChatError]; JSON-RPC errors map to [ChatError.Kind.ToolFailed] with details for logs only.
 */
public class McpClient(
    public val serverUrl: String,
    private val auth: AuthProvider = ChatAuth.None,
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
    private val clientName: String = "OpenChatUI",
    private val clientVersion: String = "1.0",
) {
    private val nextRequestId = AtomicInteger(1)
    private val initialization = Mutex()

    @Volatile private var sessionId: String? = null

    @Volatile private var negotiatedVersion: String? = null

    @Volatile public var serverInfo: McpServerInfo? = null
        private set

    private val log = OpenChatLog("MCP.Client")

    // Lifecycle

    /** Performs the `initialize` handshake and sends `notifications/initialized`. */
    public suspend fun initialize(): McpServerInfo {
        sessionId = null
        negotiatedVersion = null
        val params = JsonObject(
            mapOf(
                "protocolVersion" to JsonPrimitive(PROTOCOL_VERSION),
                "capabilities" to JsonObject(emptyMap()),
                "clientInfo" to JsonObject(mapOf("name" to JsonPrimitive(clientName), "version" to JsonPrimitive(clientVersion))),
            ),
        )
        val result = request("initialize", params)
        val version = result["protocolVersion"]?.stringValue ?: PROTOCOL_VERSION
        negotiatedVersion = version
        val info = McpServerInfo(
            name = result["serverInfo"]?.get("name")?.stringValue ?: "",
            version = result["serverInfo"]?.get("version")?.stringValue,
            protocolVersion = version,
            instructions = result["instructions"]?.stringValue,
        )
        notify("notifications/initialized")
        serverInfo = info
        return info
    }

    // Requests

    /** Every tool the server offers, following `nextCursor` across pages. Malformed tools are skipped. */
    public suspend fun listTools(): List<McpTool> {
        ensureInitialized()
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        var pages = 0
        do {
            val params = JsonObject(cursor?.let { mapOf("cursor" to JsonPrimitive(it)) } ?: emptyMap())
            val result = request("tools/list", params)
            for (value in result["tools"]?.arrayValue.orEmpty()) {
                try {
                    tools.add(PayloadCoding.decode<McpTool>(value))
                } catch (error: SerializationException) {
                    log.error("Skipped a malformed MCP tool: $error")
                } catch (error: IllegalArgumentException) {
                    log.error("Skipped a malformed MCP tool: $error")
                }
            }
            cursor = result["nextCursor"]?.stringValue
            pages += 1
        } while (cursor != null && pages < MAXIMUM_TOOL_PAGES)
        return tools
    }

    public suspend fun callTool(name: String, arguments: JsonValue): McpToolResult {
        ensureInitialized()
        val result = request("tools/call", JsonObject(mapOf("name" to JsonPrimitive(name), "arguments" to arguments)))
        return decode("tools/call") { PayloadCoding.decode<McpToolResult>(result) }
    }

    public suspend fun readResource(uri: String): List<McpResourceContents> {
        ensureInitialized()
        val result = request("resources/read", JsonObject(mapOf("uri" to JsonPrimitive(uri))))
        return decode("resources/read") { PayloadCoding.decode<List<McpResourceContents>>(result["contents"] ?: JsonArray(emptyList())) }
    }

    private inline fun <T> decode(method: String, block: () -> T): T = try {
        block()
    } catch (error: SerializationException) {
        throw ChatError(ChatError.Kind.InvalidResponse, "MCP $method result failed to decode: $error", cause = error)
    } catch (error: IllegalArgumentException) {
        throw ChatError(ChatError.Kind.InvalidResponse, "MCP $method result failed to decode: $error", cause = error)
    }

    // Transport

    private suspend fun ensureInitialized() {
        if (serverInfo != null) return
        initialization.withLock {
            if (serverInfo == null) initialize()
        }
    }

    private suspend fun request(method: String, params: JsonValue?): JsonValue {
        val id = nextRequestId.getAndIncrement()
        val response = httpClient.data(makeRequest(makeRequestBody(id, method, params)))
        if (!response.head.isSuccess) {
            if (response.head.statusCode == 404 && sessionId != null) {
                // The server ended the session; the next call starts a new one.
                sessionId = null
                serverInfo = null
            }
            throw ChatError.http(response.head.statusCode, errorText(response.body), response.head.retryAfter)
        }
        response.head.headers["mcp-session-id"]?.takeIf { it.isNotEmpty() }?.let { sessionId = it }
        return parseResponse(response.body, response.head.headers["content-type"], id)
    }

    private suspend fun notify(method: String, params: JsonValue? = null) {
        val response = httpClient.data(makeRequest(makeNotificationBody(method, params)))
        if (!response.head.isSuccess) throw ChatError.http(response.head.statusCode, errorText(response.body), response.head.retryAfter)
    }

    private suspend fun makeRequest(body: ByteArray): HttpRequest {
        val headers = linkedMapOf<String, String>()
        sessionId?.let { headers["Mcp-Session-Id"] = it }
        negotiatedVersion?.let { headers["MCP-Protocol-Version"] = it }
        return auth.authorize(HttpRequest.jsonPost(serverUrl, body, accept = "application/json, text/event-stream", headers = headers))
    }

    private fun errorText(body: ByteArray): String = String(body, 0, minOf(body.size, 8_192), Charsets.UTF_8)

    public companion object {
        public const val PROTOCOL_VERSION: String = "2025-06-18"

        /** Upper bound on `tools/list` pages, so a misbehaving server can't loop forever. */
        internal const val MAXIMUM_TOOL_PAGES = 50

        public fun makeRequestBody(id: Int, method: String, params: JsonValue?): ByteArray {
            val fields = linkedMapOf<String, JsonElement>("jsonrpc" to JsonPrimitive("2.0"), "id" to JsonPrimitive(id), "method" to JsonPrimitive(method))
            params?.let { fields["params"] = it }
            return JsonObject(fields).jsonString().toByteArray(Charsets.UTF_8)
        }

        public fun makeNotificationBody(method: String, params: JsonValue?): ByteArray {
            val fields = linkedMapOf<String, JsonElement>("jsonrpc" to JsonPrimitive("2.0"), "method" to JsonPrimitive(method))
            params?.let { fields["params"] = it }
            return JsonObject(fields).jsonString().toByteArray(Charsets.UTF_8)
        }

        /**
         * Finds the response to request [expectedId] in a JSON body (single or batch) or an SSE
         * stream, and returns its `result`. Throws [ChatError.Kind.ToolFailed] for JSON-RPC errors
         * and [ChatError.Kind.InvalidResponse] otherwise.
         */
        public fun parseResponse(data: ByteArray, contentType: String?, expectedId: Int): JsonValue {
            val messages = mutableListOf<JsonValue>()
            if (contentType?.lowercase()?.contains("text/event-stream") == true) {
                val parser = SseParser()
                val events = parser.consume(data) + parser.finish()
                for (event in events) {
                    // Some servers put one JSON-RPC message per `data:` line without blank lines between them.
                    val whole = parseJsonValue(event.data)
                    if (whole != null) {
                        messages += flatten(whole)
                    } else {
                        event.data.split('\n').mapNotNull(::parseJsonValue).forEach { messages += flatten(it) }
                    }
                }
            } else {
                val value = parseJsonValue(data) ?: throw ChatError(ChatError.Kind.InvalidResponse, "MCP response body was not JSON")
                messages += flatten(value)
            }
            val message = messages.firstOrNull { matches(it["id"], expectedId) }
                ?: throw ChatError(ChatError.Kind.InvalidResponse, "No MCP response matched request $expectedId")
            message["error"]?.takeIf { it !is JsonNull }?.let { error ->
                val code = error["code"]?.intValue?.toString() ?: "unknown"
                val text = error["message"]?.stringValue ?: ""
                throw ChatError(ChatError.Kind.ToolFailed, "MCP error $code: $text")
            }
            return message["result"] ?: throw ChatError(ChatError.Kind.InvalidResponse, "MCP response $expectedId had no result")
        }

        private fun flatten(value: JsonValue): List<JsonValue> = (value as? JsonArray) ?: listOf(value)

        private fun matches(id: JsonValue?, expected: Int): Boolean {
            if (id == null) return false
            id.stringValue?.let { return it == expected.toString() }
            return id.doubleValue == expected.toDouble()
        }
    }
}
