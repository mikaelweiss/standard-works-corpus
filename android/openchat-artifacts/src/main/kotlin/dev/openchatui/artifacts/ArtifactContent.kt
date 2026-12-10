package dev.openchatui.artifacts

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.FilePayload
import dev.openchatui.models.InteractiveWidgetPayload
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.decodePayload
import dev.openchatui.ui.sheets.ArtifactExport
import java.io.File
import java.io.IOException
import java.net.URLConnection
import java.util.Locale
import kotlinx.serialization.SerializationException

private fun <T> tryDecode(block: () -> T): T? = try {
    block()
} catch (_: SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/** The displayable content of an `artifact` item, from its payload or its storage. */
public data class ArtifactDocument(
    val title: String,
    val contentType: ArtifactPayload.ContentType,
    val content: String,
    val language: String? = null,
) {
    public val typeLabel: String
        get() = when (contentType) {
            ArtifactPayload.ContentType.Html -> "HTML page"
            ArtifactPayload.ContentType.Svg -> "SVG image"
            ArtifactPayload.ContentType.Markdown -> "Document"
            ArtifactPayload.ContentType.Code -> language?.takeIf { it.isNotEmpty() }?.let { it.replaceFirstChar(Char::uppercaseChar) + " code" } ?: "Code"
        }

    /** HTML for the sandboxed web view. SVG is wrapped in a minimal centered page. */
    public val webHtml: String?
        get() = when (contentType) {
            ArtifactPayload.ContentType.Html -> content
            ArtifactPayload.ContentType.Svg ->
                "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
                    "<style>html,body{margin:0;height:100%;background:transparent}body{display:flex;align-items:center;" +
                    "justify-content:center}svg{max-width:100%;max-height:100%}</style></head><body>$content</body></html>"
            ArtifactPayload.ContentType.Markdown, ArtifactPayload.ContentType.Code -> null
        }

    /** The first lines of text-based artifacts for the preview card. Web content is better seen in the viewer. */
    public val snippet: String?
        get() = when (contentType) {
            ArtifactPayload.ContentType.Markdown, ArtifactPayload.ContentType.Code ->
                content.split("\n").filter { it.isNotEmpty() }.take(3).joinToString("\n").trim().ifEmpty { null }
            ArtifactPayload.ContentType.Html, ArtifactPayload.ContentType.Svg -> null
        }

    public companion object {
        public fun from(artifact: ArtifactItem): ArtifactDocument? {
            tryDecode { artifact.decodePayload<ArtifactPayload>() }?.let {
                return ArtifactDocument(artifact.title, it.contentType, it.content, it.language)
            }
            val text = when (val storage = artifact.storage) {
                is ArtifactStorage.Inline -> storage.text
                is ArtifactStorage.Data -> String(storage.bytes, Charsets.UTF_8)
                is ArtifactStorage.Url -> null
            } ?: return null
            return ArtifactDocument(artifact.title, contentType(artifact.mimeType), text)
        }

        public fun contentType(mimeType: String): ArtifactPayload.ContentType =
            when (mimeType.lowercase().substringBefore(';').trim()) {
                "text/html" -> ArtifactPayload.ContentType.Html
                "image/svg+xml" -> ArtifactPayload.ContentType.Svg
                "text/markdown" -> ArtifactPayload.ContentType.Markdown
                else -> ArtifactPayload.ContentType.Code
            }

        public fun mimeType(contentType: ArtifactPayload.ContentType): String = when (contentType) {
            ArtifactPayload.ContentType.Html -> "text/html"
            ArtifactPayload.ContentType.Svg -> "image/svg+xml"
            ArtifactPayload.ContentType.Markdown -> "text/markdown"
            ArtifactPayload.ContentType.Code -> "text/plain"
        }

        public fun fileExtension(contentType: ArtifactPayload.ContentType, language: String? = null): String = when (contentType) {
            ArtifactPayload.ContentType.Html -> "html"
            ArtifactPayload.ContentType.Svg -> "svg"
            ArtifactPayload.ContentType.Markdown -> "md"
            ArtifactPayload.ContentType.Code -> language?.lowercase()?.let { codeExtensions[it] } ?: "txt"
        }

        /** File extensions for common code languages, by their usual Markdown label. */
        internal val codeExtensions: Map<String, String> = mapOf(
            "swift" to "swift", "python" to "py", "py" to "py", "javascript" to "js", "js" to "js", "typescript" to "ts",
            "ts" to "ts", "tsx" to "tsx", "jsx" to "jsx", "kotlin" to "kt", "java" to "java", "go" to "go", "rust" to "rs",
            "ruby" to "rb", "c" to "c", "cpp" to "cpp", "c++" to "cpp", "csharp" to "cs", "c#" to "cs", "php" to "php",
            "html" to "html", "css" to "css", "json" to "json", "yaml" to "yaml", "yml" to "yml", "sql" to "sql",
            "shell" to "sh", "bash" to "sh", "sh" to "sh", "zsh" to "sh", "markdown" to "md", "xml" to "xml",
        )
    }
}

/** A generated file's name, type, and bytes. */
public class FileDocument(artifact: ArtifactItem) {
    public val filename: String
    public val mimeType: String
    public val data: ByteArray?

    init {
        val payload = tryDecode { artifact.decodePayload<FilePayload>() }
        filename = payload?.filename ?: artifact.filename ?: artifact.title
        mimeType = payload?.mimeType ?: artifact.mimeType
        data = when (val storage = artifact.storage) {
            is ArtifactStorage.Data -> storage.bytes
            is ArtifactStorage.Inline -> payload?.data ?: storage.text.toByteArray(Charsets.UTF_8)
            // Remote and device files are never fetched from here; only inline bytes are shown.
            is ArtifactStorage.Url -> payload?.data
        }
    }

    public val fileExtension: String
        get() {
            val dot = filename.lastIndexOf('.')
            return if (dot <= 0) "" else filename.substring(dot + 1).lowercase()
        }

    /** "CSV · 214 bytes", or just the format when the size is unknown. */
    public val detailText: String
        get() {
            val format = if (fileExtension.isEmpty()) "File" else fileExtension.uppercase()
            val bytes = data ?: return format
            return "$format · ${ByteCountText.format(bytes.size.toLong())}"
        }

    public enum class Kind { Table, Pdf, Text, Code, Image, Archive, Audio, Other }

    public val kind: Kind
        get() = when (fileExtension) {
            "csv", "tsv", "xlsx", "xls", "numbers" -> Kind.Table
            "pdf" -> Kind.Pdf
            "txt", "md", "rtf" -> Kind.Text
            "json", "xml", "html", "js", "swift", "kt", "py", "css", "yml", "yaml" -> Kind.Code
            "png", "jpg", "jpeg", "gif", "heic", "webp", "svg" -> Kind.Image
            "zip", "gz", "tar" -> Kind.Archive
            "mp3", "m4a", "wav" -> Kind.Audio
            else -> Kind.Other
        }

    /** Text files the in-app preview can show directly. */
    public val isTextPreviewable: Boolean
        get() = kind == Kind.Table || kind == Kind.Text || kind == Kind.Code || mimeType.startsWith("text/")
}

/** File sizes the way the system Files app shows them: decimal units, one decimal place. */
public object ByteCountText {
    public fun format(bytes: Long, locale: Locale = Locale.US): String {
        if (bytes < 1_000) return if (bytes == 1L) "1 byte" else "$bytes bytes"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1_000 && unit < units.lastIndex) {
            value /= 1_000
            unit += 1
        }
        val text = String.format(locale, "%.1f", value).removeSuffix(".0").removeSuffix(",0")
        return "$text ${units[unit]}"
    }
}

/** MIME types for common generated-file extensions, without platform lookups so it works in unit tests. */
public object FileTypes {
    private val known = mapOf(
        "csv" to "text/csv", "tsv" to "text/tab-separated-values", "txt" to "text/plain", "md" to "text/markdown",
        "json" to "application/json", "xml" to "application/xml", "html" to "text/html", "htm" to "text/html",
        "css" to "text/css", "js" to "text/javascript", "svg" to "image/svg+xml", "png" to "image/png",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "pdf" to "application/pdf", "zip" to "application/zip", "ics" to "text/calendar", "yaml" to "application/yaml",
        "yml" to "application/yaml", "mp3" to "audio/mpeg", "wav" to "audio/wav", "m4a" to "audio/mp4",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    )

    public fun mimeType(filename: String): String {
        val dot = filename.lastIndexOf('.')
        if (dot <= 0) return "application/octet-stream"
        val extension = filename.substring(dot + 1).lowercase()
        return known[extension] ?: URLConnection.guessContentTypeFromName(filename) ?: "application/octet-stream"
    }
}

/** Writes artifact bytes under the app's cache directory for previews and sharing. */
public object TemporaryArtifactFile {
    private val log = OpenChatLog("Artifacts.Files")

    /** The folder shared through [ArtifactFileProvider]. */
    public fun directory(cacheDir: File): File = File(cacheDir, "openchat-artifacts")

    public fun write(cacheDir: File, data: ByteArray, filename: String, artifactId: String): File? {
        val safeName = FilesCapability.sanitizedFilename(filename) ?: "File"
        val folderName = artifactId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "item" }
        val folder = File(directory(cacheDir), folderName)
        val file = File(folder, safeName)
        return try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn't create $folder")
            file.writeBytes(data)
            file
        } catch (error: IOException) {
            log.error("Writing a temporary file failed: $error")
            null
        } catch (error: SecurityException) {
            log.error("Writing a temporary file failed: $error")
            null
        }
    }
}

/** One way to save an artifact: a file in a given format. */
public data class ArtifactExportFormat(
    val title: String,
    val subtitle: String,
    val filename: String,
    val mimeType: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is ArtifactExportFormat && title == other.title && filename == other.filename && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * filename.hashCode() + bytes.contentHashCode()

    public companion object {
        /** The formats [artifact] can be saved as, its own format first. */
        public fun formats(artifact: ArtifactItem, title: String, plainText: (String) -> String): List<ArtifactExportFormat> {
            val base = ArtifactExport.sanitizedFilename(title.ifBlank { artifact.title })
            return when (artifact.kind) {
                ArtifactKind.Artifact -> {
                    val document = ArtifactDocument.from(artifact) ?: return emptyList()
                    val bytes = document.content.toByteArray(Charsets.UTF_8)
                    when (document.contentType) {
                        ArtifactPayload.ContentType.Html -> listOf(ArtifactExportFormat("HTML", "Standalone web page", "$base.html", "text/html", bytes))
                        ArtifactPayload.ContentType.Svg -> listOf(ArtifactExportFormat("SVG", "Scalable image", "$base.svg", "image/svg+xml", bytes))
                        ArtifactPayload.ContentType.Markdown -> listOf(
                            ArtifactExportFormat("Markdown", "Plain-text .md file", "$base.md", "text/markdown", bytes),
                            ArtifactExportFormat("Plain text", "Text without formatting", "$base.txt", "text/plain", plainText(document.content).toByteArray(Charsets.UTF_8)),
                        )
                        ArtifactPayload.ContentType.Code -> {
                            val extension = ArtifactDocument.fileExtension(ArtifactPayload.ContentType.Code, document.language)
                            listOf(
                                ArtifactExportFormat("Source file", ".$extension file", "$base.$extension", FileTypes.mimeType("$base.$extension"), bytes),
                                ArtifactExportFormat("Plain text", ".txt file", "$base.txt", "text/plain", bytes),
                            )
                        }
                    }
                }
                ArtifactKind.File -> {
                    val file = FileDocument(artifact)
                    val data = file.data ?: return emptyList()
                    listOf(ArtifactExportFormat(file.filename, "Original file", file.filename, file.mimeType, data))
                }
                ArtifactKind.InlineWidget -> {
                    val html = widgetPayload(artifact)?.html ?: return emptyList()
                    listOf(ArtifactExportFormat("HTML", "Standalone web page", "$base.html", "text/html", html.toByteArray(Charsets.UTF_8)))
                }
            }
        }
    }
}

/** An inline widget's HTML, from its payload or from inline HTML storage. */
internal fun widgetPayload(artifact: ArtifactItem): InteractiveWidgetPayload? {
    try {
        return artifact.decodePayload<InteractiveWidgetPayload>()
    } catch (_: SerializationException) {
    } catch (_: IllegalArgumentException) {
    }
    val storage = artifact.storage
    if (storage is ArtifactStorage.Inline && artifact.mimeType.lowercase().startsWith("text/html")) {
        return InteractiveWidgetPayload(title = artifact.title, html = storage.text)
    }
    return null
}
