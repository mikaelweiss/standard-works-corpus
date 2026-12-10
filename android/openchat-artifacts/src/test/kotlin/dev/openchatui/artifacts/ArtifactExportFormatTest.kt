package dev.openchatui.artifacts

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.PayloadCoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArtifactExportFormatTest {
    private fun artifact(contentType: ArtifactPayload.ContentType, content: String, language: String? = null) = ArtifactItem(
        kind = ArtifactKind.Artifact,
        title = "Trip plan",
        mimeType = "text/plain",
        storage = ArtifactStorage.Inline(content),
        payload = PayloadCoding.encode(ArtifactPayload("Trip plan", contentType, content, language)),
    )

    @Test
    fun markdownSavesAsMarkdownThenPlainText() {
        val formats = ArtifactExportFormat.formats(artifact(ArtifactPayload.ContentType.Markdown, "# Day one"), "Trip plan") { "Day one" }
        assertEquals(listOf("Trip plan.md", "Trip plan.txt"), formats.map { it.filename })
        assertEquals("Day one", formats[1].bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun codeUsesTheLanguageExtension() {
        val formats = ArtifactExportFormat.formats(artifact(ArtifactPayload.ContentType.Code, "print(1)", "Python"), "sort") { it }
        assertEquals(listOf("sort.py", "sort.txt"), formats.map { it.filename })
        assertEquals("txt", ArtifactDocument.fileExtension(ArtifactPayload.ContentType.Code, "brainfuck"))
    }

    @Test
    fun aBlankTitleFallsBackToTheArtifactTitle() {
        val formats = ArtifactExportFormat.formats(artifact(ArtifactPayload.ContentType.Html, "<p>Hi</p>"), "  ") { it }
        assertEquals("Trip plan.html", formats.single().filename)
        assertTrue(formats.single().mimeType.startsWith("text/html"))
    }
}
