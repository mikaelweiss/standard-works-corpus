package dev.openchatui.ui.sheets

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.OutlineEntry
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.SheetDivider
import dev.openchatui.ui.foundation.SheetPrimaryButton
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSearchField
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.secondaryTextColor
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Conversation outline": searchable list of turns and headings; tapping one jumps to it. */
@Composable
public fun ConversationOutlineSheet(session: ChatSession, onJump: (itemId: String) -> Unit, onClose: () -> Unit) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val conversation by session.conversation.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(conversation.items) { session.outline }
    val needle = query.trim()
    val entries = if (needle.isEmpty()) all else all.filter { it.title.contains(needle, ignoreCase = true) }
    SheetScaffold("Conversation outline", onClose) {
        SheetSearchField("Search this chat", query, { query = it })
        if (entries.isEmpty()) {
            SheetSection { SheetRow(title = if (all.isEmpty()) "Nothing to show yet." else "No turns match your search.") }
        } else {
            SheetSection {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) SheetDivider()
                    val isTurn = entry.kind == OutlineEntry.Kind.Turn
                    val indent = (entry.kind as? OutlineEntry.Kind.Heading)?.let { ((it.level - 1).coerceAtLeast(0) * 12).dp } ?: 0.dp
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                onJump(entry.itemId)
                                onClose()
                            }
                            .padding(start = 16.dp + indent, end = 16.dp, top = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            if (isTurn) "You" else brand.assistantName,
                            style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold, color = if (isTurn) theme.secondaryTextColor else theme.accentColor),
                        )
                        Text(entry.title, style = theme.bodyStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** "Activity": every artifact and file in the chat, with a Download action for files. */
@Composable
public fun ActivitySheet(artifacts: List<ArtifactItem>, onOpen: (ArtifactItem) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    val files = artifacts.filter { it.kind == ArtifactKind.File }
    val others = artifacts.filter { it.kind != ArtifactKind.File }
    val exportable = remember(files) { ArtifactExport.exportFiles(files) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = ArtifactExport.write(context, tree, exportable)
            status = when {
                saved == exportable.size -> if (saved == 1) "Saved 1 file." else "Saved $saved files."
                saved == 0 -> "Files couldn't be saved. Try another folder."
                else -> "Some files couldn't be saved."
            }
        }
    }
    SheetScaffold("Activity", onClose) {
        if (artifacts.isEmpty()) SheetSection { SheetRow(title = "No artifacts or files in this chat yet.") }
        if (others.isNotEmpty()) ArtifactSection("Artifacts", others, onOpen, onClose)
        if (files.isNotEmpty()) ArtifactSection("Files", files, onOpen, onClose)
        if (exportable.isNotEmpty()) {
            SheetPrimaryButton(if (exportable.size == 1) "Download 1 file" else "Download ${exportable.size} files", onClick = { folderPicker.launch(null) })
        }
        status?.let { Text(it, style = LocalChatTheme.current.captionStyle, modifier = Modifier.padding(horizontal = 4.dp)) }
    }
}

@Composable
private fun ArtifactSection(title: String, items: List<ArtifactItem>, onOpen: (ArtifactItem) -> Unit, onClose: () -> Unit) {
    SheetSection(title = title) {
        items.forEachIndexed { index, artifact ->
            if (index > 0) SheetDivider()
            SheetRow(
                title = artifact.title,
                icon = ArtifactExport.icon(artifact),
                subtitle = ArtifactExport.subtitle(artifact),
                onClick = {
                    onOpen(artifact)
                    onClose()
                },
            ) { DisclosureChevron() }
        }
    }
}

/** Turns file artifacts into named files that can be saved outside the app. */
public object ArtifactExport {
    public data class ExportFile(val name: String, val mimeType: String, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is ExportFile && name == other.name && mimeType == other.mimeType && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = 31 * name.hashCode() + bytes.contentHashCode()
    }

    private val log = OpenChatLog("UI.Activity")

    public fun icon(artifact: ArtifactItem): ImageVector = when (artifact.kind) {
        ArtifactKind.InlineWidget -> OpenChatIcons.Widget
        ArtifactKind.Artifact -> OpenChatIcons.Artifact
        ArtifactKind.File -> OpenChatIcons.Document
    }

    public fun subtitle(artifact: ArtifactItem): String = when (artifact.kind) {
        ArtifactKind.InlineWidget -> "Interactive card"
        ArtifactKind.Artifact -> "Artifact"
        ArtifactKind.File -> artifact.filename ?: "File"
    }

    /** Inline and data file artifacts with unique, safe names. Remote URLs are skipped; they aren't downloaded here. */
    public fun exportFiles(artifacts: List<ArtifactItem>): List<ExportFile> {
        val used = mutableSetOf<String>()
        val files = mutableListOf<ExportFile>()
        for (artifact in artifacts) {
            if (artifact.kind != ArtifactKind.File) continue
            val bytes = when (val storage = artifact.storage) {
                is ArtifactStorage.Url -> continue
                is ArtifactStorage.Data -> storage.bytes
                is ArtifactStorage.Inline -> storage.text.toByteArray(Charsets.UTF_8)
            }
            var name = sanitizedFilename(artifact.filename ?: artifact.title)
            if (name in used) name = "${UUID.randomUUID().toString().take(4)}-$name"
            used.add(name)
            files.add(ExportFile(name, artifact.mimeType, bytes))
        }
        return files
    }

    /** Path separators, reserved characters, and control characters become `-`; empty names become `File`. */
    public fun sanitizedFilename(name: String): String {
        val cleaned = buildString {
            for (character in name) {
                append(if (character in "/\\:?%*|\"<>" || character.isISOControl() || character == ' ' || character == ' ') '-' else character)
            }
        }.trim()
        val trimmed = cleaned.trim('.')
        return if (trimmed.isEmpty()) "File" else trimmed.take(120)
    }

    /** Writes [files] into the folder the person picked. Returns how many were saved. */
    internal suspend fun write(context: Context, tree: Uri, files: List<ExportFile>): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var saved = 0
        for (file in files) {
            try {
                val document = DocumentsContract.createDocument(resolver, parent, file.mimeType, file.name) ?: continue
                resolver.openOutputStream(document)?.use { it.write(file.bytes) } ?: continue
                saved += 1
            } catch (error: IOException) {
                log.error("Writing export failed: $error")
            } catch (error: IllegalArgumentException) {
                log.error("Writing export failed: $error")
            } catch (error: SecurityException) {
                log.error("Writing export failed: $error")
            }
        }
        saved
    }
}
