package dev.openchatui.ui.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.openchatui.core.MarkdownInlineParser
import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatError
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageFeedback
import dev.openchatui.models.MessageItem
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolCallItem
import dev.openchatui.ui.foundation.AttachmentImage
import dev.openchatui.ui.foundation.ChatCard
import dev.openchatui.ui.foundation.LocalCapabilityViewRegistry
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatBrandMark
import dev.openchatui.ui.foundation.OpenChatBrandMarkSource
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.VoiceInteractionProvider
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.bubbleRadius
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.destructiveColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.highlightColor
import dev.openchatui.ui.foundation.mark
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryActionFill
import dev.openchatui.ui.foundation.primaryActionForeground
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.separatorColor
import dev.openchatui.ui.foundation.surfaceColor
import dev.openchatui.ui.foundation.userBubbleColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Right-aligned user message: image thumbnails and file chips above a bubble with a 22dp radius. */
@Composable
internal fun UserMessageBubble(message: MessageItem, highlight: String?) {
    val theme = LocalChatTheme.current
    val images = message.attachments.filter { it.kind == ChatAttachment.Kind.Image }
    val files = message.attachments.filter { it.kind != ChatAttachment.Kind.Image }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.CenterEnd) {
        val maxBubbleWidth = maxWidth * 0.8f
        Column(Modifier.widthIn(max = maxBubbleWidth), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (images.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (image in images) {
                        AttachmentImage(
                            image.data,
                            Modifier.size(92.dp).clip(RoundedCornerShape(theme.chipRadius)).semantics { contentDescription = image.filename },
                        )
                    }
                }
            }
            for (file in files) AttachmentFileChip(file)
            if (message.text.isNotEmpty()) {
                val text = remember(message.text, highlight, theme) { highlighted(message.text, highlight, theme.highlightColor) }
                SelectionContainer {
                    Text(
                        text,
                        style = theme.bodyStyle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(theme.bubbleRadius))
                            .background(theme.userBubbleColor)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

private fun highlighted(text: String, query: String?, color: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    append(text)
    if (query != null) for (range in HighlightRanges.find(text, query)) addStyle(SpanStyle(background = color), range.first, range.last + 1)
}

@Composable
internal fun AttachmentFileChip(attachment: ChatAttachment) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.chipRadius)
    Row(
        Modifier.clip(shape).background(theme.surfaceColor).border(1.dp, theme.hairlineColor, shape).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(if (attachment.kind == ChatAttachment.Kind.Audio) OpenChatIcons.Voice else OpenChatIcons.Document, null, tint = theme.secondaryTextColor, modifier = Modifier.size(16.dp))
        Text(attachment.filename, style = theme.captionStyle.copy(color = theme.primaryTextColor), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A row of muted caption text with a trailing chevron, used for collapsed disclosures. */
@Composable
private fun DisclosureLabel(text: String, expanded: Boolean, label: String, onClick: () -> Unit, leading: @Composable () -> Unit = {}) {
    val theme = LocalChatTheme.current
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        leading()
        Text(text, style = theme.captionStyle.copy(color = theme.mutedTextColor), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Icon(if (expanded) OpenChatIcons.ChevronDown else OpenChatIcons.ChevronRight, null, tint = theme.mutedTextColor, modifier = Modifier.size(16.dp))
    }
}

/** Collapsible reasoning summary. Streaming shows "Thinking..."; completed collapses to one muted line. */
@Composable
public fun ReasoningRow(reasoning: ReasoningItem, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    var isExpanded by rememberSaveable(reasoning.id) { mutableStateOf(false) }
    val isStreaming = reasoning.status == ItemStatus.InProgress
    val steps = remember(reasoning.summary, reasoning.content) { reasoningSteps(reasoning) }
    if (!isStreaming && !isExpanded) {
        Box(modifier) {
            DisclosureLabel(collapsedTitle(steps), expanded = false, label = "Show reasoning summary", onClick = { isExpanded = true })
        }
        return
    }
    ChatCard(modifier, padding = 14.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !isStreaming, role = Role.Button) { isExpanded = false }
                .semantics { contentDescription = if (isStreaming) "Reasoning in progress" else "Hide reasoning summary" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Summary", style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
            if (!isStreaming) Icon(OpenChatIcons.ChevronDown, null, tint = theme.mutedTextColor, modifier = Modifier.size(16.dp))
        }
        val stepRenderer = MarkdownInlineRenderer(theme, LocalCapabilityViewRegistry.current?.mathRenderers, null, theme.typography.captionSize + 1, color = theme.secondaryTextColor)
        for (step in steps) {
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", style = theme.captionStyle)
                Text(stepRenderer.text(step), style = stepRenderer.baseStyle)
            }
        }
        if (isStreaming) {
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CircularProgressIndicator(Modifier.size(12.dp), color = theme.mutedTextColor, strokeWidth = 1.5.dp)
                Text("Thinking...", style = theme.captionStyle.copy(color = theme.mutedTextColor))
            }
        }
    }
}

/** Summary paragraphs split into bullet steps, without their list markers. Inline Markdown such as `**bold**` is kept. */
internal fun reasoningSteps(reasoning: ReasoningItem): List<String> {
    val paragraphs = reasoning.summary.ifEmpty { listOf(reasoning.content) }
    return paragraphs
        .flatMap { it.split('\n') }
        .map { line -> BULLET_MARKER.replace(line.trim(), "").trim() }
        .filter { it.isNotEmpty() }
}

/** A leading `-`, `*`, or `•` list marker and the space after it. */
private val BULLET_MARKER = Regex("^[-*•](\\s+|$)")

/** First sentence of the summary, used as the collapsed disclosure label. */
internal fun collapsedTitle(steps: List<String>): String {
    val first = steps.firstOrNull() ?: return "Summary"
    val headline = MarkdownInlineParser.plainText(MarkdownInlineParser().parse(first))
    val end = headline.indexOfFirst { it == '.' || it == '\n' }
    return if (end >= 0) headline.substring(0, end + 1) else headline
}

/** Grouped disclosure for tool calls that ran: "Create reminder >" or "4 steps >". */
@Composable
public fun ToolStepGroup(steps: List<ToolStep>, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    var isExpanded by rememberSaveable(steps.firstOrNull()?.id) { mutableStateOf(false) }
    val isRunning = steps.any { it.isRunning }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DisclosureLabel(
            ToolStepFormatter.groupTitle(steps),
            expanded = isExpanded,
            label = if (isExpanded) "Hide steps" else "Show steps",
            onClick = { isExpanded = !isExpanded },
            leading = { if (isRunning) CircularProgressIndicator(Modifier.size(12.dp), color = theme.mutedTextColor, strokeWidth = 1.5.dp) },
        )
        AnimatedVisibility(isExpanded) {
            Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (step in steps) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val icon = when {
                            step.isRunning -> OpenChatIcons.StepRunning
                            step.failed -> OpenChatIcons.StepFailed
                            else -> OpenChatIcons.StepDone
                        }
                        Icon(icon, null, tint = if (step.failed) theme.destructiveColor else theme.secondaryTextColor, modifier = Modifier.padding(top = 1.dp).size(16.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(ToolStepFormatter.humanize(step.call.name), style = theme.captionStyle.copy(color = theme.primaryTextColor))
                            val summary = step.call.approvalSummary
                            if (!summary.isNullOrEmpty()) Text(summary, style = theme.captionStyle.copy(color = theme.mutedTextColor))
                            if (step.failed) Text("This step didn't finish.", style = theme.captionStyle.copy(color = theme.mutedTextColor))
                        }
                    }
                }
            }
        }
    }
}

/** Inline approval card: "<Assistant> wants to <action>", target pill, details, and three decisions. */
@Composable
public fun ToolApprovalCard(
    call: ToolCallItem,
    onDecision: (ApprovalDecision) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = OpenChatIcons.Tool,
) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    var showsDetails by rememberSaveable(call.id) { mutableStateOf(false) }
    val title = ToolStepFormatter.title(call)
    val actionPhrase = title.take(1).lowercase() + title.drop(1)
    val argumentRows = remember(call.argumentsJson) { ToolStepFormatter.argumentRows(call) }
    ChatCard(modifier, padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(theme.elevatedSurfaceColor).clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = theme.primaryTextColor, modifier = Modifier.size(18.dp))
            }
            Text("${brand.assistantName} wants to $actionPhrase", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold))
            Text(
                ToolStepFormatter.targetSummary(call),
                style = theme.bodyStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(theme.canvasColor).padding(horizontal = 14.dp, vertical = 12.dp),
            )
            if (argumentRows.isNotEmpty()) {
                Row(
                    Modifier.clip(RoundedCornerShape(6.dp)).button(null) { showsDetails = !showsDetails },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(if (showsDetails) "Hide details" else "Show details", style = theme.captionStyle)
                    Icon(if (showsDetails) OpenChatIcons.ChevronUp else OpenChatIcons.ChevronDown, null, tint = theme.secondaryTextColor, modifier = Modifier.size(16.dp))
                }
                AnimatedVisibility(showsDetails) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((key, value) in argumentRows) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(key, style = theme.captionStyle.copy(color = theme.mutedTextColor))
                                Spacer(Modifier.weight(1f).widthIn(min = 12.dp))
                                Text(value, style = theme.captionStyle.copy(color = theme.primaryTextColor, textAlign = TextAlign.End))
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DecisionButton("Decline", primary = false, Modifier.weight(1f)) { onDecision(ApprovalDecision.Decline) }
                DecisionButton("Always allow", primary = false, Modifier.weight(1f)) { onDecision(ApprovalDecision.AllowAlways) }
                DecisionButton("Allow once", primary = true, Modifier.weight(1f)) { onDecision(ApprovalDecision.AllowOnce) }
            }
        }
    }
}

@Composable
private fun DecisionButton(title: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val theme = LocalChatTheme.current
    Box(
        modifier
            .clip(CircleShape)
            .then(if (primary) Modifier.background(theme.primaryActionFill) else Modifier.border(1.dp, theme.separatorColor, CircleShape))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title,
            style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold, color = if (primary) theme.primaryActionForeground else theme.primaryTextColor),
            maxLines = 1,
        )
    }
}

/** "Didn't run: <title>" disclosure for declined or blocked tool calls. */
@Composable
internal fun DeclinedToolRow(call: ToolCallItem) {
    val theme = LocalChatTheme.current
    var isExpanded by rememberSaveable(call.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DisclosureLabel(ToolStepFormatter.declinedTitle(call), isExpanded, ToolStepFormatter.declinedTitle(call), onClick = { isExpanded = !isExpanded })
        AnimatedVisibility(isExpanded) {
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(OpenChatIcons.Declined, null, tint = theme.secondaryTextColor, modifier = Modifier.size(14.dp))
                Text(ToolStepFormatter.declinedDetail(call), style = theme.captionStyle)
            }
        }
    }
}

/** Copy, Read Aloud (when voice is registered), Regenerate, and feedback buttons under a completed reply. */
@Composable
internal fun MessageActionBar(
    message: MessageItem,
    options: dev.openchatui.ui.foundation.MessageActionOptions = dev.openchatui.ui.foundation.MessageActionOptions.Full,
    canRegenerate: Boolean,
    voice: VoiceInteractionProvider?,
    onCopy: () -> Unit,
    onReadAloud: () -> Unit,
    onRegenerate: () -> Unit,
    onFeedback: (MessageFeedback?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var didCopy by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        if (options.copy) {
            ActionIcon(if (didCopy) OpenChatIcons.Check else OpenChatIcons.Copy, if (didCopy) "Copied" else "Copy") {
                onCopy()
                didCopy = true
                scope.launch {
                    delay(1_600)
                    didCopy = false
                }
            }
        }
        if (options.readAloud && voice != null) {
            val isSpeakingThis = voice.speakingMessageId == message.id
            ActionIcon(if (isSpeakingThis) OpenChatIcons.Stop else OpenChatIcons.Play, if (isSpeakingThis) "Stop reading" else "Read aloud", onClick = onReadAloud)
        }
        if (options.regenerate && canRegenerate) ActionIcon(OpenChatIcons.Regenerate, "Regenerate", onClick = onRegenerate)
        if (options.feedback) {
            val positive = message.feedback == MessageFeedback.Positive
            val negative = message.feedback == MessageFeedback.Negative
            ActionIcon(if (positive) OpenChatIcons.ThumbUpFilled else OpenChatIcons.ThumbUp, "Good response") {
                onFeedback(if (positive) null else MessageFeedback.Positive)
            }
            ActionIcon(if (negative) OpenChatIcons.ThumbDownFilled else OpenChatIcons.ThumbDown, "Bad response") {
                onFeedback(if (negative) null else MessageFeedback.Negative)
            }
        }
    }
}

@Composable
private fun ActionIcon(icon: ImageVector, label: String, size: Dp = 18.dp, onClick: () -> Unit) {
    val theme = LocalChatTheme.current
    Box(Modifier.size(28.dp).clip(CircleShape).button(label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = theme.secondaryTextColor, modifier = Modifier.size(size))
    }
}

/** Shown for artifacts no registered module can render. Says so plainly instead of showing raw data. */
@Composable
public fun ArtifactFallbackCard(artifact: ArtifactItem, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    val kindLabel = when (artifact.kind) {
        ArtifactKind.InlineWidget -> "Interactive card"
        ArtifactKind.Artifact -> "Artifact"
        ArtifactKind.File -> artifact.filename ?: "File"
    }
    val icon = when (artifact.kind) {
        ArtifactKind.InlineWidget -> OpenChatIcons.Widget
        ArtifactKind.Artifact -> OpenChatIcons.Artifact
        ArtifactKind.File -> OpenChatIcons.Document
    }
    ChatCard(modifier.semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(theme.elevatedSurfaceColor), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = theme.secondaryTextColor, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(artifact.title, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$kindLabel · This app can't show a preview.", style = theme.captionStyle.copy(color = theme.mutedTextColor), maxLines = 2)
            }
        }
    }
}

/** The registered renderer for [artifact], or the plain fallback card when no module renders it. */
@Composable
internal fun ArtifactView(artifact: ArtifactItem, registry: dev.openchatui.ui.foundation.CapabilityViewRegistry, context: dev.openchatui.ui.foundation.CapabilityViewContext) {
    val renderer = registry.artifactRenderer(artifact)
    if (renderer != null) renderer(artifact, context) else ArtifactFallbackCard(artifact)
}

/** Subtle pulsing indicator while a reply starts, or the brand mark pulsing when one is set. */
@Composable
internal fun PendingReplyIndicator() {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = "Waiting for a reply" }) {
        if (brand.mark == OpenChatBrandMarkSource.None) {
            val transition = rememberInfiniteTransition(label = "pendingReply")
            val phase by transition.animateFloat(0.35f, 0.9f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
            Box(Modifier.size(10.dp).clip(CircleShape).background(theme.secondaryTextColor.copy(alpha = phase)))
        } else {
            OpenChatBrandMark(size = 18.dp, isAnimating = true)
        }
    }
}

/** Plain-language error with Try again for retryable failures. */
@Composable
internal fun ChatErrorRow(error: ChatError, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val theme = LocalChatTheme.current
    ChatCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(OpenChatIcons.Warning, null, tint = theme.destructiveColor, modifier = Modifier.padding(top = 2.dp).size(18.dp))
                Text(error.userMessage, style = theme.bodyStyle)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val labelStyle = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold)
                if (error.isRetryable) {
                    Text("Try again", style = labelStyle.copy(color = theme.primaryTextColor), modifier = Modifier.clip(RoundedCornerShape(6.dp)).button(null, onClick = onRetry))
                }
                Text("Dismiss", style = labelStyle.copy(color = theme.secondaryTextColor), modifier = Modifier.clip(RoundedCornerShape(6.dp)).button(null, onClick = onDismiss))
            }
        }
    }
}
