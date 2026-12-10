package dev.openchatui.mcp

import dev.openchatui.core.CapabilityContext
import dev.openchatui.mcp.McpTestSupport.SERVER_URL
import dev.openchatui.mcp.McpTestSupport.json
import dev.openchatui.mcp.McpTestSupport.method
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.decodePayload
import dev.openchatui.models.get
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.stringValue
import dev.openchatui.transports.MockHttpClient
import dev.openchatui.transports.MockHttpResponse
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@DisplayName("MCP connector capability")
class McpConnectorCapabilityTest {
    private val context = CapabilityContext(conversationId = UUID.randomUUID())

    private fun client(http: MockHttpClient) = McpClient(SERVER_URL, httpClient = http)

    @Test
    @DisplayName("Tool names are namespaced, sanitized, and at most 64 characters")
    fun namespacing() {
        assertEquals("notes__search", McpConnectorCapability.namespacedName("notes", "search"))
        assertEquals("my_server__files_read_all", McpConnectorCapability.namespacedName("my server", "files.read/all"))
        assertEquals("caf___x", McpConnectorCapability.namespacedName("café", "x"))
        assertEquals("a___b", McpConnectorCapability.namespacedName("a", "😀b"))
        assertEquals(64, McpConnectorCapability.namespacedName("s", "t".repeat(100)).length)
    }

    @Test
    @DisplayName("UI resource URIs are read from both _meta shapes")
    fun uiResourceUri() {
        assertEquals("ui://app/flat", McpTool("a", meta = json("""{"ui/resourceUri":"ui://app/flat"}""")).uiResourceUri)
        assertEquals("ui://app/nested", McpTool("b", meta = json("""{"ui":{"resourceUri":"ui://app/nested"}}""")).uiResourceUri)
        assertNull(McpTool("c", meta = json("""{"other":"value"}""")).uiResourceUri)
        assertNull(McpTool("d", meta = json("""{"ui/resourceUri":""}""")).uiResourceUri)
    }

    @Test
    @DisplayName("Tools decode from the server's JSON, including _meta and a missing schema")
    fun decodesTool() {
        val tool = PayloadCoding.decode<McpTool>(json("""{"name":"show_board","title":"Show board","_meta":{"ui":{"resourceUri":"ui://board"}}}"""))
        assertEquals("Show board", tool.displayTitle)
        assertEquals("ui://board", tool.uiResourceUri)
        assertEquals(McpTool.EMPTY_SCHEMA, tool.inputSchema)
        assertEquals("Annotated", McpTool("x", annotations = json("""{"title":"Annotated"}""")).displayTitle)
        assertEquals("x", McpTool("x", title = "").displayTitle)
    }

    @Test
    @DisplayName("Tool result text joins blocks, and falls back to structured content")
    fun toolResultText() {
        val mixed = PayloadCoding.decode<McpToolResult>(
            json("""{"content":[{"type":"text","text":"One"},{"type":"resource_link","uri":"file:///a"},{"type":"image","data":"AA=="},{"type":"unknown"}]}"""),
        )
        assertEquals("One\n\nResource: file:///a\n\n[Image]", mixed.textOutput)
        val structured = PayloadCoding.decode<McpToolResult>(json("""{"structuredContent":{"temp":21}}"""))
        assertEquals("""{"temp":21}""", structured.textOutput)
    }

    @Test
    @DisplayName("Resource blobs decode as UTF-8, and invalid base64 yields no text")
    fun resourceBlob() {
        val encoded = Base64.getEncoder().encodeToString("<p>Hi</p>".toByteArray(Charsets.UTF_8))
        assertEquals("<p>Hi</p>", McpResourceContents("ui://a", blob = encoded).textValue)
        assertNull(McpResourceContents("ui://a", blob = "%%%").textValue)
        assertTrue(McpResourceContents("ui://a", mimeType = "TEXT/HTML;profile=mcp-app").isHtml)
        assertFalse(McpResourceContents("ui://a", mimeType = "application/json").isHtml)
    }

    @Test
    @DisplayName("A tool set to Never is refused without contacting the server")
    fun neverPolicyRefuses() = runTest {
        val http = MockHttpClient(McpTestSupport.server(emptyList()))
        val name = McpConnectorCapability.namespacedName("notes", "delete_note")
        val capability = McpConnectorCapability(
            serverId = "notes",
            serverName = "Notes",
            client = client(http),
            remoteTools = listOf(McpTool("delete_note", title = "Delete note")),
            policies = mapOf(name to ApprovalPolicy.Never),
        )
        val result = capability.execute(name, "{}", context)
        assertTrue(result.isError)
        assertTrue(http.requests.isEmpty())
        assertEquals(ApprovalPolicy.Never, capability.connectorDescriptor.policy(name))
        assertEquals(ConnectorDescriptor.Kind.RemoteMcp, capability.connectorDescriptor.kind)
        assertEquals(SERVER_URL, capability.connectorDescriptor.serverUrl)
    }

    @Test
    @DisplayName("Unknown tools fail without contacting the server")
    fun unknownTool() = runTest {
        val http = MockHttpClient(McpTestSupport.server(emptyList()))
        val capability = McpConnectorCapability("notes", "Notes", client(http), listOf(McpTool("search")))
        val result = capability.execute("notes__missing", "{}", context)
        assertTrue(result.isError)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    @DisplayName("Tools carry their display title and read-only hint")
    fun toolTitlesAndReadOnlyHints() {
        val capability = McpConnectorCapability(
            "notes",
            "Notes",
            client(MockHttpClient(McpTestSupport.server(emptyList()))),
            listOf(McpTool("search", title = "Search notes", annotations = json("""{"readOnlyHint":true}""")), McpTool("delete")),
        )
        assertEquals("Search notes", capability.toolTitle("notes__search"))
        assertNull(capability.toolTitle("notes__other"))
        assertEquals(listOf(true, false), capability.tools.map { it.isReadOnly })
    }

    @Test
    @DisplayName("Approval summaries name the tool and the server; policies default to Ask")
    fun approvalSummary() {
        val capability = McpConnectorCapability("notes", "Notes", client(MockHttpClient(McpTestSupport.server(emptyList()))), listOf(McpTool("search", title = "Search notes")))
        assertEquals("Use \"Search notes\" on Notes", capability.approvalSummary("notes__search", "{}"))
        assertNull(capability.approvalSummary("notes__other", "{}"))
        assertEquals(ApprovalPolicy.Ask, capability.policy("notes__search"))
        assertEquals(listOf("notes__search"), capability.tools.map { it.name })
        assertEquals("mcp.notes", capability.id)

        capability.setPolicy(ApprovalPolicy.AlwaysAllow, "notes__search")
        assertEquals(ApprovalPolicy.AlwaysAllow, capability.connectorDescriptor.policy("notes__search"))
    }

    @Test
    @DisplayName("Calls send the remote tool name and parsed arguments; blank arguments become an empty object")
    fun callArguments() = runTest {
        val http = MockHttpClient(McpTestSupport.server(emptyList()))
        val capability = McpConnectorCapability("notes", "Notes", client(http), listOf(McpTool("search")))
        capability.execute("notes__search", """{"query":"milk"}""", context)
        capability.execute("notes__search", "   ", context)
        val calls = http.requests.filter { method(it) == "tools/call" }
        assertEquals("search", calls[0].jsonBody?.get("params")?.get("name")?.stringValue)
        assertEquals("milk", calls[0].jsonBody?.get("params")?.get("arguments")?.get("query")?.stringValue)
        assertEquals(json("{}"), calls[1].jsonBody?.get("params")?.get("arguments"))
    }

    @Test
    @DisplayName("Tools with a UI resource return an MCP App card")
    fun attachesAppArtifact() = runTest {
        val tool = json("""{"name":"board","title":"Task board","_meta":{"ui/resourceUri":"ui://board"}}""")
        val resource = json("""{"uri":"ui://board","mimeType":"text/html;profile=mcp-app","text":"<p>Board</p>"}""")
        val http = MockHttpClient(McpTestSupport.server(listOf(tool), resource = resource))
        val capability = McpConnectorCapability.connect("tasks", "Tasks", client(http))
        val result = capability.execute("tasks__board", "", context)

        assertFalse(result.isError)
        assertEquals("Done", result.output)
        val artifact = result.artifacts.single()
        assertEquals(McpConnectorCapability.APP_CAPABILITY_ID, artifact.capabilityId)
        assertEquals(ArtifactKind.InlineWidget, artifact.kind)
        assertEquals(ArtifactStorage.Inline("<p>Board</p>"), artifact.storage)
        assertEquals("Task board", artifact.title)
        val payload = artifact.decodePayload<McpAppPayload>()
        assertEquals("tasks", payload.serverId)
        assertEquals("Tasks", payload.serverName)
        assertEquals("<p>Board</p>", payload.html)
        assertEquals("ui://board", http.requests.last().jsonBody?.get("params")?.get("uri")?.stringValue)
    }

    @Test
    @DisplayName("Error results and non-HTML resources produce no app card")
    fun noAppCard() = runTest {
        val tool = json("""{"name":"board","_meta":{"ui/resourceUri":"ui://board"}}""")
        val errorHttp = MockHttpClient(
            McpTestSupport.server(listOf(tool), callResult = json("""{"content":[],"isError":true}"""), resource = json("""{"uri":"ui://board","text":"<p>x</p>"}""")),
        )
        val errored = McpConnectorCapability.connect("t", "T", client(errorHttp)).execute("t__board", "{}", context)
        assertTrue(errored.isError)
        assertTrue(errored.artifacts.isEmpty())
        assertEquals("The tool reported an error.", errored.output)
        assertTrue(errorHttp.requests.none { method(it) == "resources/read" })

        val jsonHttp = MockHttpClient(McpTestSupport.server(listOf(tool), resource = json("""{"uri":"ui://board","mimeType":"application/json","text":"{}"}""")))
        val plain = McpConnectorCapability.connect("t", "T", client(jsonHttp)).execute("t__board", "{}", context)
        assertFalse(plain.isError)
        assertTrue(plain.artifacts.isEmpty())
    }

    @Test
    @DisplayName("A failing UI resource still returns the tool's text")
    fun resourceFailureKeepsResult() = runTest {
        val tool = json("""{"name":"board","_meta":{"ui/resourceUri":"ui://board"}}""")
        val server = McpTestSupport.server(listOf(tool))
        val http = MockHttpClient { request ->
            if (method(request) == "resources/read") MockHttpResponse(status = 500, text = "boom") else server(request)
        }
        val result = McpConnectorCapability.connect("t", "T", client(http)).execute("t__board", "{}", context)
        assertFalse(result.isError)
        assertEquals("Done", result.output)
        assertTrue(result.artifacts.isEmpty())
    }

    @ParameterizedTest
    @DisplayName("MCP App HTML gets the CSP before any script, even with tricky head tags")
    @ValueSource(
        strings = [
            "<html><head title=\">\"><script>evil()</script></head>",
            "<html> <head><script>evil()</script>",
            "<ht<!doctype x>ml><head><script>evil()</script>",
        ],
    )
    fun appCspInjection(html: String) {
        val result = McpAppSandbox.inject(html, includeBridge = false)
        assertTrue(result.startsWith("<head><meta http-equiv=\"Content-Security-Policy\""), result)
        assertTrue(result.indexOf("Content-Security-Policy") < result.indexOf("<script>evil()"))
    }

    @Test
    @DisplayName("A well-formed head receives the CSP as its first child")
    fun appCspInWellFormedHead() {
        val result = McpAppSandbox.inject("<!doctype html><html lang=\"en\"><head><title>A</title></head><body></body></html>", includeBridge = false)
        assertTrue(result.startsWith("<!doctype html><html lang=\"en\"><head><meta http-equiv=\"Content-Security-Policy\""), result)
    }

    @Test
    @DisplayName("The app bridge accepts only resize and bounded follow-ups")
    fun appBridgeMessages() {
        assertEquals(McpAppSandbox.Message.Resize(60.0), McpAppSandbox.parse("""{"type":"resize","height":1}"""))
        assertEquals(McpAppSandbox.Message.SendFollowUp("Next"), McpAppSandbox.parse("""{"type":"sendFollowUp","text":" Next "}"""))
        assertNull(McpAppSandbox.parse("""{"type":"navigate","url":"https://example.com"}"""))
        assertNull(McpAppSandbox.parse("""{"type":"sendFollowUp","text":"   "}"""))
        assertNull(McpAppSandbox.parse("{not json"))
        val oversized = "a".repeat(McpAppSandbox.MAXIMUM_TEXT_LENGTH + 1)
        assertNull(McpAppSandbox.parse(jsonObjectOf("type" to JsonPrimitive("sendFollowUp"), "text" to JsonPrimitive(oversized))))
    }

    @Test
    @DisplayName("Server failures return plain language without technical details")
    fun serverFailure() = runTest {
        val http = MockHttpClient(MockHttpResponse(status = 500, text = "Internal stack trace"))
        val capability = McpConnectorCapability("notes", "Notes", client(http), listOf(McpTool("search")))
        val result = capability.execute("notes__search", "{}", context)
        assertTrue(result.isError)
        assertFalse(result.output.contains("500"))
        assertFalse(result.output.contains("stack trace"))
    }
}
