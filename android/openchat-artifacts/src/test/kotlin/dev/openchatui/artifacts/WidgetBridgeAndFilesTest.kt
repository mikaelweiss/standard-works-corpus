package dev.openchatui.artifacts

import dev.openchatui.core.CapabilityContext
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.InteractiveWidgetPayload
import dev.openchatui.models.decodePayload
import dev.openchatui.models.jsonObjectOf
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Widget bridge messages")
class WidgetBridgeMessageTest {
    @Test
    @DisplayName("Valid messages parse")
    fun validMessages() {
        assertEquals(WidgetBridgeMessage.Resize(320.0), WidgetBridgeMessage.parse("""{"type":"resize","height":320}"""))
        assertEquals(WidgetBridgeMessage.SendFollowUp("Plan my week"), WidgetBridgeMessage.parse("""{"type":"sendFollowUp","text":"  Plan my week  "}"""))
        assertEquals(WidgetBridgeMessage.Copy("42 tasks"), WidgetBridgeMessage.parse("""{"type":"copy","text":"42 tasks"}"""))
        assertEquals(WidgetBridgeMessage.Resize(412.5), WidgetBridgeMessage.parse(jsonObjectOf("type" to JsonPrimitive("resize"), "height" to JsonPrimitive(412.5))))
    }

    @Test
    @DisplayName("Heights are clamped to the allowed range")
    fun heightClamp() {
        assertEquals(WidgetBridgeMessage.Resize(60.0), WidgetBridgeMessage.parse("""{"type":"resize","height":5}"""))
        assertEquals(WidgetBridgeMessage.Resize(2_000.0), WidgetBridgeMessage.parse("""{"type":"resize","height":100000}"""))
    }

    @Test
    @DisplayName("Unknown types, wrong value types, empty or oversized text, and malformed JSON are ignored")
    fun rejectsInvalid() {
        assertNull(WidgetBridgeMessage.parse("""{"type":"navigate","url":"https://example.com"}"""))
        assertNull(WidgetBridgeMessage.parse("""{"type":"resize","height":"300"}"""))
        assertNull(WidgetBridgeMessage.parse("""{"type":"sendFollowUp","text":12}"""))
        assertNull(WidgetBridgeMessage.parse("""{"type":"copy","text":"   "}"""))
        assertNull(WidgetBridgeMessage.parse("""{"height":300}"""))
        assertNull(WidgetBridgeMessage.parse("\"resize\""))
        assertNull(WidgetBridgeMessage.parse("{not json"))
        assertNull(WidgetBridgeMessage.parse(null as String?))
        val oversized = "a".repeat(WidgetBridgeMessage.MAXIMUM_TEXT_LENGTH + 1)
        assertNull(WidgetBridgeMessage.parse(jsonObjectOf("type" to JsonPrimitive("sendFollowUp"), "text" to JsonPrimitive(oversized))))
        val maximum = "a".repeat(WidgetBridgeMessage.MAXIMUM_TEXT_LENGTH)
        assertEquals(WidgetBridgeMessage.Copy(maximum), WidgetBridgeMessage.parse(jsonObjectOf("type" to JsonPrimitive("copy"), "text" to JsonPrimitive(maximum))))
    }

    @Test
    @DisplayName("Follow-ups closer together than the interval are dropped")
    fun followUpThrottle() {
        var now = 0L
        val throttle = FollowUpThrottle(1_500) { now }
        assertTrue(throttle.allow())
        now = 1_000
        assertFalse(throttle.allow())
        now = 1_600
        assertTrue(throttle.allow())
    }
}

@DisplayName("Artifacts and widgets")
class ArtifactsCapabilityTest {
    private val context = CapabilityContext(conversationId = UUID.randomUUID())

    @Test
    @DisplayName("create_artifact makes an artifact item with the payload and inline content")
    fun createsArtifact() = runTest {
        val result = ArtifactsCapability().execute(
            ArtifactsCapability.TOOL_NAME,
            """{"title":"  Budget  ","contentType":"code","content":"let x = 1","language":"swift"}""",
            context,
        )
        assertFalse(result.isError)
        val artifact = result.artifacts.single()
        assertEquals(ArtifactKind.Artifact, artifact.kind)
        assertEquals("Budget", artifact.title)
        assertEquals("text/plain", artifact.mimeType)
        assertEquals(ArtifactStorage.Inline("let x = 1"), artifact.storage)
        val document = ArtifactDocument.from(artifact)!!
        assertEquals("Swift code", document.typeLabel)
        assertEquals("let x = 1", document.snippet)
        assertTrue(result.output.contains("\"contentType\":\"code\""))
    }

    @Test
    @DisplayName("Empty, incomplete, or oversized artifacts are refused")
    fun refusesBadArtifacts() = runTest {
        val capability = ArtifactsCapability()
        assertTrue(capability.execute(ArtifactsCapability.TOOL_NAME, """{"title":" ","contentType":"html","content":"<p>"}""", context).isError)
        assertTrue(capability.execute(ArtifactsCapability.TOOL_NAME, """{"title":"T","contentType":"pdf","content":"x"}""", context).isError)
        val huge = "a".repeat(ArtifactsCapability.MAXIMUM_CONTENT_LENGTH + 1)
        assertTrue(capability.execute(ArtifactsCapability.TOOL_NAME, """{"title":"T","contentType":"markdown","content":"$huge"}""", context).isError)
    }

    @Test
    @DisplayName("Documents fall back to storage and MIME type when there is no payload")
    fun documentFallback() {
        val artifact = ArtifactItem(kind = ArtifactKind.Artifact, title = "Logo", mimeType = "image/svg+xml; charset=utf-8", storage = ArtifactStorage.Inline("<svg/>"))
        val document = ArtifactDocument.from(artifact)!!
        assertEquals(ArtifactPayload.ContentType.Svg, document.contentType)
        assertTrue(document.webHtml!!.contains("<body><svg/></body>"))
        assertNull(ArtifactDocument.from(artifact.copy(storage = ArtifactStorage.Url("https://example.com/a.svg"))))
    }

    @Test
    @DisplayName("Widgets clamp their starting height and default to allowing follow-ups")
    fun widgets() = runTest {
        val result = WidgetsCapability().execute(WidgetsCapability.TOOL_NAME, """{"title":"Tip","html":"<p>Hi</p>","height":9999}""", context)
        val payload = result.artifacts.single().decodePayload<InteractiveWidgetPayload>()
        assertEquals(CapabilityId.INTERACTIVE_WIDGET, result.artifacts.single().capabilityId)
        assertEquals(2_000.0, payload.initialHeight)
        assertTrue(payload.allowsFollowUp)
        assertTrue(WidgetsCapability().execute(WidgetsCapability.TOOL_NAME, """{"title":"Tip"}""", context).isError)
    }
}

@DisplayName("Files capability")
class FilesCapabilityTest {
    @Test
    @DisplayName("File names lose path components, reserved characters, and leading dots")
    fun sanitizesFilenames() {
        assertEquals("passwd", FilesCapability.sanitizedFilename("../../etc/passwd"))
        assertEquals("report.csv", FilesCapability.sanitizedFilename("C:\\Users\\me\\report.csv"))
        assertEquals("env", FilesCapability.sanitizedFilename(".env"))
        assertEquals("report1.csv", FilesCapability.sanitizedFilename("re:port?<1>.csv"))
        assertEquals("linebreak.txt", FilesCapability.sanitizedFilename("line\nbreak.txt"))
        assertNull(FilesCapability.sanitizedFilename("..."))
        assertNull(FilesCapability.sanitizedFilename("  "))
    }

    @Test
    @DisplayName("Long names are capped and keep their extension")
    fun capsLength() {
        val name = FilesCapability.sanitizedFilename("a".repeat(300) + ".csv")!!
        assertEquals(120, name.length)
        assertTrue(name.endsWith(".csv"))
    }

    @Test
    @DisplayName("Text files become file artifacts with an inferred MIME type")
    fun makesTextFile() {
        val artifact = FilesCapability.makeFileArtifact("tasks.csv", null, "date,count\n", null)
        assertEquals(ArtifactKind.File, artifact.kind)
        assertEquals(CapabilityId.FILE, artifact.capabilityId)
        assertEquals("tasks.csv", artifact.filename)
        assertEquals("text/csv", artifact.mimeType)
        assertEquals(ArtifactStorage.Data("date,count\n".toByteArray()), artifact.storage)
        val document = FileDocument(artifact)
        assertEquals("CSV · 11 bytes", document.detailText)
        assertEquals(FileDocument.Kind.Table, document.kind)
        assertTrue(document.isTextPreviewable)
    }

    @Test
    @DisplayName("Base64 files decode, ignoring line breaks")
    fun base64Files() {
        val artifact = FilesCapability.makeFileArtifact("a.bin", null, null, "aGVs\nbG8=")
        assertArrayEquals("hello".toByteArray(), (artifact.storage as ArtifactStorage.Data).bytes)
    }

    @Test
    @DisplayName("Missing content, bad base64, and oversized files are refused")
    fun refusesInvalidFiles() {
        fun failure(block: () -> Unit) = assertThrows(FileCreationException::class.java, block).failure
        assertEquals(FileCreationFailure.MissingContent, failure { FilesCapability.makeFileArtifact("a.txt", null, null, null) })
        assertEquals(FileCreationFailure.MissingName, failure { FilesCapability.makeFileArtifact("../", null, "x", null) })
        assertEquals(FileCreationFailure.InvalidEncoding, failure { FilesCapability.makeFileArtifact("a.bin", null, null, "abc") })
        assertEquals(FileCreationFailure.InvalidEncoding, failure { FilesCapability.makeFileArtifact("a.bin", null, null, "!!!!") })
        val tooLarge = "a".repeat(FilesCapability.MAXIMUM_BYTES + 1)
        assertEquals(FileCreationFailure.TooLarge, failure { FilesCapability.makeFileArtifact("a.txt", null, tooLarge, null) })
    }

    @Test
    @DisplayName("A malformed MIME type falls back to one inferred from the extension")
    fun rejectsMalformedMimeType() {
        val artifact = FilesCapability.makeFileArtifact("data.json", "text/html; charset=\"x\"", "{}", null)
        assertEquals("application/json", artifact.mimeType)
    }

    @Test
    @DisplayName("Sizes read like the system file browser")
    fun byteCounts() {
        assertEquals("1 byte", ByteCountText.format(1))
        assertEquals("999 bytes", ByteCountText.format(999))
        assertEquals("1.5 KB", ByteCountText.format(1_500))
        assertEquals("2 MB", ByteCountText.format(2_000_000))
    }

    @Test
    @DisplayName("Temporary files stay inside the artifacts folder whatever the name or ID")
    fun temporaryFilesStayContained(@org.junit.jupiter.api.io.TempDir cache: java.io.File) {
        val file = TemporaryArtifactFile.write(cache, "x".toByteArray(), "../../escape.txt", "../../id")!!
        val root = TemporaryArtifactFile.directory(cache).canonicalFile
        assertEquals(root, file.canonicalFile.parentFile?.parentFile)
        assertEquals("escape.txt", file.name)
    }
}
