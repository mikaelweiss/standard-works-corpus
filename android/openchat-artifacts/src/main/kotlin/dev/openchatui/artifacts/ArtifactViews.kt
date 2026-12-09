package dev.openchatui.artifacts

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.InteractiveWidgetPayload
import dev.openchatui.models.decodePayload
import dev.openchatui.ui.foundation.AttachmentImage
import dev.openchatui.ui.foundation.CapabilityCard
import dev.openchatui.ui.foundation.CapabilityCardHeader
import dev.openchatui.ui.foundation.CapabilityPillButton
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.CapabilityUnavailableCard
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatLinks
import dev.openchatui.ui.foundation.SheetTextInput
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.cardInsetColor
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.codeStyle
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import java.io.File
import kotlinx.serialization.SerializationException

private fun widgetPayload(artifact: ArtifactItem): InteractiveWidgetPayload? {
    try {
        return artifact.decodePayload<InteractiveWidgetPayload>()
    } catch (_: SerializationException) {
    } catch (_: IllegalArgumentException) {
    }
    val storage = artifact.storage
    if (storage is dev.openchatui.models.ArtifactStorage.Inline && artifact.mimeType.lowercase().startsWith("text/html")) {
        return InteractiveWidgetPayload(title = artifact.title, html = storage.text)
    }
    return null
}

/** An interactive mini-app rendered inline in a sandboxed web view that sizes itself to its content. */
@Composable
public fun InlineWidgetCardView(artifact: ArtifactItem, context: CapabilityViewContext) {
    val payload = remember(artifact) { widgetPayload(artifact) }
    if (payload == null) {
        CapabilityUnavailableCard(title = artifact.title)
        return
    }
    val androidContext = LocalContext.current
    var height by remember(artifact.id) { mutableStateOf(payload.initialHeight.coerceIn(WidgetBridgeMessage.HEIGHT_RANGE)) }
    val animatedHeight by animateDpAsState(height.dp, tween(200), label = "widgetHeight")
    CapabilityCard(padding = 0.dp) {
        CapabilityCardHeader(
            title = payload.title,
            icon = Icons.Outlined.GridView,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        )
        SandboxedWebView(
            html = payload.html,
            modifier = Modifier.fillMaxWidth().height(animatedHeight).semantics { contentDescription = payload.title },
            isScrollEnabled = false,
            onMessage = { message ->
                when (message) {
                    is WidgetBridgeMessage.Resize -> if (kotlin.math.abs(message.height - height) > 1) height = message.height
                    is WidgetBridgeMessage.SendFollowUp -> if (payload.allowsFollowUp) context.sendFollowUp(message.text)
                    is WidgetBridgeMessage.Copy -> context.copyToClipboard(message.text)
                }
            },
            onOpenExternalUrl = { OpenChatLinks.open(androidContext, it) },
        )
    }
}

private fun documentIcon(document: ArtifactDocument): ImageVector = when (document.contentType) {
    dev.openchatui.models.ArtifactPayload.ContentType.Html -> Icons.Outlined.Language
    dev.openchatui.models.ArtifactPayload.ContentType.Svg -> Icons.Outlined.Image
    dev.openchatui.models.ArtifactPayload.ContentType.Markdown -> Icons.Outlined.Description
    dev.openchatui.models.ArtifactPayload.ContentType.Code -> Icons.Outlined.Code
}

/** Preview card for a generated artifact. Tapping it opens the full-screen viewer. */
@Composable
public fun ArtifactCardView(artifact: ArtifactItem, context: CapabilityViewContext) {
    val theme = LocalChatTheme.current
    val document = remember(artifact) { ArtifactDocument.from(artifact) }
    if (document == null) {
        CapabilityUnavailableCard(title = artifact.title)
        return
    }
    CapabilityCard(Modifier.clickable(role = Role.Button, onClickLabel = "Open") { context.openArtifact(artifact) }) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(documentIcon(document))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(document.title, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(document.typeLabel, style = theme.captionStyle.copy(color = theme.secondaryTextColor))
                }
            }
            document.snippet?.let {
                Text(
                    it,
                    style = theme.codeStyle.copy(color = theme.mutedTextColor),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(theme.chipRadius)).background(theme.cardInsetColor).padding(12.dp),
                )
            }
            CapabilityPillButton("Open", onClick = { context.openArtifact(artifact) }, icon = Icons.Outlined.OpenInFull)
        }
    }
}

@Composable
private fun IconTile(icon: ImageVector) {
    val theme = LocalChatTheme.current
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(theme.cardInsetColor), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(20.dp))
    }
}

/** Full-screen artifact viewer with floating Close, Share, and a More menu with Edit details and Copy. */
@Composable
public fun FullScreenArtifactView(artifact: ArtifactItem, context: CapabilityViewContext, dismiss: () -> Unit) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    var title by remember(artifact.id) { mutableStateOf(artifact.title) }
    var isEditing by remember { mutableStateOf(false) }
    var draftTitle by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val document = remember(artifact) { if (artifact.kind == ArtifactKind.Artifact) ArtifactDocument.from(artifact) else null }
    val copyableText = document?.content
    val share: () -> Unit = {
        val file = shareFile(androidContext.cacheDir, artifact, title, document)
        if (file != null) {
            ArtifactFileProvider.share(androidContext, file.first, file.second)
        } else if (copyableText != null) {
            context.share(CapabilityShareItem.Text(copyableText))
        }
    }
    Column(Modifier.fillMaxSize().background(theme.canvasColor).safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            FloatingCircleButton(OpenChatIcons.Close, "Close", dismiss, Modifier.align(Alignment.CenterStart))
            Text(
                title,
                style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 112.dp),
            )
            Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (artifact.kind != ArtifactKind.InlineWidget) FloatingCircleButton(Icons.Outlined.Share, "Share", share)
                Box {
                    FloatingCircleButton(OpenChatIcons.More, "More", { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.background(theme.elevatedSurfaceColor)) {
                        DropdownMenuItem(
                            text = { Text("Edit details", style = theme.bodyStyle) },
                            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null, tint = theme.primaryTextColor) },
                            onClick = {
                                menu = false
                                draftTitle = title
                                isEditing = true
                            },
                        )
                        if (copyableText != null) {
                            DropdownMenuItem(
                                text = { Text("Copy", style = theme.bodyStyle) },
                                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = theme.primaryTextColor) },
                                onClick = {
                                    menu = false
                                    context.copyToClipboard(copyableText)
                                },
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (artifact.kind) {
                ArtifactKind.File -> FileViewerContent(artifact)
                ArtifactKind.InlineWidget -> {
                    val widget = remember(artifact) { widgetPayload(artifact) }
                    if (widget != null) ViewerWebContent(widget.html, widget.allowsFollowUp, context, dismiss) else UnavailableText("This item can't be opened here.")
                }
                ArtifactKind.Artifact -> {
                    val html = document?.webHtml
                    when {
                        document == null -> UnavailableText("This item can't be opened here.")
                        html != null -> ViewerWebContent(html, true, context, dismiss)
                        else -> SelectionContainer {
                            Text(
                                document.content,
                                style = theme.codeStyle,
                                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    if (isEditing) {
        AlertDialog(
            onDismissRequest = { isEditing = false },
            containerColor = theme.elevatedSurfaceColor,
            title = { Text("Edit details", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Change the title shown for this artifact.", style = theme.captionStyle)
                    SheetTextInput(label = "Title", prompt = "Title", text = draftTitle, onTextChange = { draftTitle = it })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    draftTitle.trim().takeIf { it.isNotEmpty() }?.let { title = it }
                    isEditing = false
                }) { Text("Save", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold)) }
            },
            dismissButton = { TextButton(onClick = { isEditing = false }) { Text("Cancel", style = theme.bodyStyle) } },
        )
    }
}

/** The file and MIME type to share for an artifact, written to the cache directory. */
private fun shareFile(cacheDir: File, artifact: ArtifactItem, title: String, document: ArtifactDocument?): Pair<File, String>? = when (artifact.kind) {
    ArtifactKind.Artifact -> document?.let {
        val filename = "$title.${ArtifactDocument.fileExtension(it.contentType)}"
        TemporaryArtifactFile.write(cacheDir, it.content.toByteArray(Charsets.UTF_8), filename, artifact.id)?.let { file ->
            file to ArtifactDocument.mimeType(it.contentType)
        }
    }
    ArtifactKind.File -> {
        val file = FileDocument(artifact)
        file.data?.let { data -> TemporaryArtifactFile.write(cacheDir, data, file.filename, artifact.id)?.let { it to file.mimeType } }
    }
    ArtifactKind.InlineWidget -> null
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
private fun UnavailableText(message: String) {
    val theme = LocalChatTheme.current
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(message, style = theme.bodyStyle.copy(color = theme.secondaryTextColor), textAlign = TextAlign.Center)
    }
}

private fun fileIcon(kind: FileDocument.Kind): ImageVector = when (kind) {
    FileDocument.Kind.Table -> Icons.Outlined.TableChart
    FileDocument.Kind.Pdf -> Icons.Outlined.PictureAsPdf
    FileDocument.Kind.Text -> Icons.Outlined.Description
    FileDocument.Kind.Code -> Icons.Outlined.Code
    FileDocument.Kind.Image -> Icons.Outlined.Image
    FileDocument.Kind.Archive -> Icons.Outlined.Archive
    FileDocument.Kind.Audio -> Icons.Outlined.AudioFile
    FileDocument.Kind.Other -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

/** A generated file: icon, name, format and size, an in-app preview, and Share. */
@Composable
public fun FileCardView(artifact: ArtifactItem, context: CapabilityViewContext) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    val file = remember(artifact) { FileDocument(artifact) }
    val data = file.data
    CapabilityCard(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier
                    .weight(1f)
                    .clickable(enabled = data != null, role = Role.Button, onClickLabel = "Open a preview") { context.openArtifact(artifact) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(fileIcon(file.kind))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(file.filename, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(
                        if (data == null) "${file.detailText} · Not available" else file.detailText,
                        style = theme.captionStyle.copy(color = theme.secondaryTextColor),
                    )
                }
            }
            if (data != null) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(theme.cardInsetColor)
                        .clickable(role = Role.Button) {
                            TemporaryArtifactFile.write(androidContext.cacheDir, data, file.filename, artifact.id)?.let {
                                ArtifactFileProvider.share(androidContext, it, file.mimeType)
                            }
                        }
                        .semantics { contentDescription = "Share ${file.filename}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, tint = theme.primaryTextColor, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Full-screen content for a file: text and tables inline, images decoded natively, anything else in another app. */
@Composable
internal fun FileViewerContent(artifact: ArtifactItem) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    val file = remember(artifact) { FileDocument(artifact) }
    val data = file.data
    when {
        data == null -> UnavailableText("This file isn't available.")
        file.kind == FileDocument.Kind.Image && file.fileExtension != "svg" ->
            AttachmentImage(data, Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit, maxEdgePx = 2_048)
        file.isTextPreviewable -> SelectionContainer {
            Text(
                remember(data) { String(data, Charsets.UTF_8).take(200_000) },
                style = theme.codeStyle,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
            )
        }
        else -> Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Icon(fileIcon(file.kind), contentDescription = null, tint = theme.mutedTextColor, modifier = Modifier.size(48.dp))
            Text(file.filename, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center)
            Text(file.detailText, style = theme.captionStyle)
            var noViewer by remember { mutableStateOf(false) }
            CapabilityPillButton(
                "Open with another app",
                onClick = {
                    val written = TemporaryArtifactFile.write(androidContext.cacheDir, data, file.filename, artifact.id)
                    noViewer = written == null || !ArtifactFileProvider.openWith(androidContext, written, file.mimeType)
                },
                icon = Icons.AutoMirrored.Outlined.OpenInNew,
            )
            if (noViewer) Text("No app on this device can open this file.", style = theme.captionStyle.copy(color = theme.secondaryTextColor))
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * Registers the inline widget, artifact preview, full-screen viewer, and file card renderers.
 *
 * Returns the capabilities to pass to `OpenChatConfiguration.capabilities`:
 * [ArtifactsCapability], [WidgetsCapability], and [FilesCapability].
 */
public fun CapabilityViewRegistry.registerArtifacts(): List<dev.openchatui.core.ChatCapability> {
    registerArtifactRenderer(
        inlineWidget = { artifact, context -> InlineWidgetCardView(artifact, context) },
        artifactPreview = { artifact, context -> ArtifactCardView(artifact, context) },
        fullScreen = { artifact, context, dismiss -> FullScreenArtifactView(artifact, context, dismiss) },
        fileCard = { artifact, context -> FileCardView(artifact, context) },
    )
    return listOf(ArtifactsCapability(), WidgetsCapability(), FilesCapability())
}
