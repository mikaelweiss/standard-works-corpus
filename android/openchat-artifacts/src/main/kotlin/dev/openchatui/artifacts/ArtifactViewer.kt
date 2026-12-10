package dev.openchatui.artifacts

import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.conversation.CodeDocumentView
import dev.openchatui.ui.conversation.MarkdownMessageView
import dev.openchatui.ui.conversation.MarkdownPlainText
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatLinks
import dev.openchatui.ui.foundation.OpenChatSheet
import dev.openchatui.ui.foundation.SegmentedPicker
import dev.openchatui.ui.foundation.SheetHeader
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.secondaryTextColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val log = OpenChatLog("Artifacts.Viewer")

/** Full-screen artifact viewer: a top app bar with Close, Share, and a menu with Edit details and Copy. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun FullScreenArtifactView(artifact: ArtifactItem, context: CapabilityViewContext, dismiss: () -> Unit) {
    val theme = LocalChatTheme.current
    var title by remember(artifact.id) { mutableStateOf(artifact.title) }
    var isEditingDetails by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val document = remember(artifact) { if (artifact.kind == ArtifactKind.Artifact) ArtifactDocument.from(artifact) else null }
    val copyableText = document?.content

    Scaffold(
        containerColor = theme.canvasColor,
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = dismiss) { Icon(OpenChatIcons.Close, contentDescription = "Close") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = theme.canvasColor),
                actions = {
                    IconButton(onClick = { isSharing = true }) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(OpenChatIcons.MoreVert, contentDescription = "More options") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Edit details") },
                                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    isEditingDetails = true
                                },
                            )
                            if (copyableText != null) {
                                DropdownMenuItem(
                                    text = { Text("Copy") },
                                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        context.copyToClipboard(copyableText)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (artifact.kind) {
                ArtifactKind.File -> FileViewerContent(artifact)
                ArtifactKind.InlineWidget -> {
                    val widget = remember(artifact) { widgetPayload(artifact) }
                    if (widget != null) ViewerWebContent(widget.html, widget.allowsFollowUp, context, dismiss) else UnavailableText("This item can't be opened here.")
                }
                ArtifactKind.Artifact -> when {
                    document == null -> UnavailableText("This item can't be opened here.")
                    document.contentType == ArtifactPayload.ContentType.Markdown ->
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                            MarkdownMessageView(document.content)
                        }
                    document.contentType == ArtifactPayload.ContentType.Code -> CodeDocumentView(document.language, document.content)
                    else -> document.webHtml?.let { ViewerWebContent(it, true, context, dismiss) }
                }
            }
        }
    }

    if (isSharing) {
        OpenChatSheet(onDismiss = { isSharing = false }) {
            ArtifactShareSheet(artifact, title, context, onEditDetails = {
                isSharing = false
                isEditingDetails = true
            })
        }
    }
    if (isEditingDetails) {
        ArtifactDetailsDialog(title, onSave = { newTitle ->
            title = newTitle
            context.renameArtifact(artifact.id, newTitle)
        }, onDismiss = { isEditingDetails = false })
    }
}

/**
 * Share or export an artifact. Share sends a link that always shows the latest version when the
 * app has a sharing service, else a copy of the file. Export saves the file in each format it has.
 */
@Composable
internal fun ArtifactShareSheet(artifact: ArtifactItem, title: String, context: CapabilityViewContext, onEditDetails: () -> Unit) {
    val androidContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("Share") }
    var isCreatingLink by remember { mutableStateOf(false) }
    var linkError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var pendingExport by remember { mutableStateOf<ArtifactExportFormat?>(null) }
    val formats = remember(artifact, title) { ArtifactExportFormat.formats(artifact, title, MarkdownPlainText::from) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val format = pendingExport
        pendingExport = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || format == null || uri == null) return@rememberLauncherForActivityResult
        try {
            androidContext.contentResolver.openOutputStream(uri)?.use { it.write(format.bytes) } ?: error("No output stream")
            saveError = null
        } catch (error: Exception) {
            log.error("Saving ${format.filename} failed: $error")
            saveError = "The file couldn't be saved. Try again."
        }
    }

    fun makeLink(copy: Boolean) {
        isCreatingLink = true
        linkError = null
        scope.launch {
            try {
                val url = context.artifactShareLink(artifact) ?: return@launch
                if (copy) context.copyToClipboard(url) else context.share(CapabilityShareItem.Text(url))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.error("Creating an artifact link failed: $error")
                linkError = "The link couldn't be created. Try again."
            } finally {
                isCreatingLink = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        SheetHeader(title, onLeading = {}, trailing = {
            IconButton(onClick = onEditDetails) { Icon(Icons.Outlined.Edit, contentDescription = "Edit details") }
        })
        SegmentedPicker(listOf("Share", "Export"), tab, { it }, { tab = it }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        when (tab) {
            "Share" -> if (context.sharesLinks) {
                SheetSection(title = "Sending this to someone?", footer = linkError ?: "Unlike a file, a link shows the latest version.") {
                    SheetRow(title = if (isCreatingLink) "Creating link..." else "Copy link", icon = Icons.Outlined.Link, enabled = !isCreatingLink, onClick = { makeLink(copy = true) })
                    SheetRow(title = "Share link", icon = Icons.Outlined.Share, enabled = !isCreatingLink, onClick = { makeLink(copy = false) })
                }
            } else {
                val first = formats.firstOrNull()
                SheetSection(footer = if (first == null) null else "Sends a copy of the file. Later changes aren't included.") {
                    if (first == null) {
                        SheetRow(title = "This artifact can't be shared as a file.")
                    } else {
                        SheetRow(title = "Share file", icon = Icons.Outlined.Share, subtitle = first.filename, onClick = {
                            TemporaryArtifactFile.write(androidContext.cacheDir, first.bytes, first.filename, artifact.id)?.let { file ->
                                ArtifactFileProvider.share(androidContext, file, first.mimeType)
                            }
                        })
                    }
                }
            }
            else -> SheetSection(footer = saveError) {
                if (formats.isEmpty()) SheetRow(title = "This artifact can't be saved as a file.")
                for (format in formats) {
                    SheetRow(title = format.title, subtitle = format.subtitle, onClick = {
                        pendingExport = format
                        saveLauncher.launch(
                            Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(format.mimeType)
                                .putExtra(Intent.EXTRA_TITLE, format.filename),
                        )
                    }) {
                        Icon(Icons.Outlined.Download, contentDescription = "Save", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** "Edit details": the artifact's title. */
@Composable
internal fun ArtifactDetailsDialog(title: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var draft by remember(title) { mutableStateOf(TextFieldValue(title, TextRange(title.length))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit details") },
        text = { OutlinedTextField(draft, { draft = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = {
            TextButton(onClick = {
                onSave(draft.text.trim())
                onDismiss()
            }, enabled = draft.text.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ViewerWebContent(html: String, allowsFollowUp: Boolean, context: CapabilityViewContext, dismiss: () -> Unit) {
    val androidContext = LocalContext.current
    SandboxedWebView(
        html = html,
        modifier = Modifier.fillMaxSize(),
        isScrollEnabled = true,
        onMessage = { message ->
            when (message) {
                is WidgetBridgeMessage.Resize -> Unit
                is WidgetBridgeMessage.SendFollowUp -> if (allowsFollowUp) {
                    dismiss()
                    context.sendFollowUp(message.text)
                }
                is WidgetBridgeMessage.Copy -> context.copyToClipboard(message.text)
            }
        },
        onOpenExternalUrl = { OpenChatLinks.open(androidContext, it) },
    )
}

@Composable
internal fun UnavailableText(message: String) {
    val theme = LocalChatTheme.current
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(message, style = MaterialTheme.typography.bodyLarge, color = theme.secondaryTextColor, textAlign = TextAlign.Center)
    }
}
