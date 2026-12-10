package dev.openchatui.ui.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.models.ChatError
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatClipboard
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.glassSurface
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.resolvedIncognitoNotice
import kotlinx.coroutines.launch

/** Distance from the end, in dp, beyond which the thread counts as scrolled up. */
private const val SCROLLED_UP_THRESHOLD_DP = 120

/** The scrolling thread. Rows are plain composables; floating chrome is never drawn inside them. */
@Composable
internal fun MessageThreadView(
    session: ChatSession,
    screen: ChatScreenState,
    configuration: OpenChatConfiguration,
    context: ChatCapabilityContext,
    contentPadding: PaddingValues,
    listState: LazyListState = rememberLazyListState(),
) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val androidContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val conversation by session.conversation.collectAsState()
    val isGenerating by session.isGenerating.collectAsState()
    val lastError by session.lastError.collectAsState()
    val registry = configuration.registry
    val rows = remember(conversation.items, isGenerating) {
        ThreadLayout.rows(conversation.items, isGenerating) { registry.hasToolResultRenderer(it) }
    }
    val lastAssistantMessageId = conversation.messages.lastOrNull { it.role == MessageRole.Assistant }?.id
    val error = lastError?.takeIf { it.kind != ChatError.Kind.Cancelled }

    // Index of the trailing 1dp anchor that "scroll to bottom" targets.
    val bottomIndex = rows.size + (if (error != null) 1 else 0)
    val thresholdPx = with(LocalDensity.current) { SCROLLED_UP_THRESHOLD_DP.dp.toPx() }
    val isScrolledUp by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf false
            if (last.index < info.totalItemsCount - 1) return@derivedStateOf true
            (last.offset + last.size - info.viewportEndOffset) > thresholdPx
        }
    }
    LaunchedEffect(isScrolledUp) { screen.isScrolledUp = isScrolledUp }

    val currentRows by rememberUpdatedState(rows)
    val currentBottomIndex by rememberUpdatedState(bottomIndex)
    LaunchedEffect(listState) {
        snapshotFlow { screen.scrollTarget }.collect { target ->
            if (target == null) return@collect
            val index = if (target == ChatScreenState.BOTTOM_ID) {
                currentBottomIndex
            } else {
                currentRows.indexOfFirst { it.itemId == target || it.id == target }.takeIf { it >= 0 }
            }
            if (index != null) listState.animateScrollToItem(index)
            screen.scrollTarget = null
        }
    }

    // Follows a streaming reply unless the person scrolled up or is finding.
    val fingerprint = streamFingerprint(conversation.items, isGenerating)
    LaunchedEffect(fingerprint) {
        if (!screen.isScrolledUp && !screen.isFindActive && listState.layoutInfo.totalItemsCount > 0) {
            listState.scrollToItem(listState.layoutInfo.totalItemsCount - 1)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 12.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(rows, key = { it.id }, contentType = { it::class.simpleName }) { row ->
            when (row) {
                is ThreadRow.UserMessage -> UserMessageBubble(row.message, screen.activeHighlight)
                is ThreadRow.Reasoning -> ReasoningRow(row.reasoning)
                is ThreadRow.ToolSteps -> ToolStepGroup(row.steps)
                is ThreadRow.Approval -> ToolApprovalCard(
                    row.call,
                    onDecision = { decision -> session.send(ChatSessionCommand.ResolveApproval(row.call.callId, decision)) },
                    icon = configuration.capabilities.firstOrNull { it.id == row.call.capabilityId }?.let { OpenChatIcons.named(it.systemImage) }
                        ?: OpenChatIcons.Tool,
                )
                is ThreadRow.Declined -> DeclinedToolRow(row.call)
                is ThreadRow.ToolResult -> registry.toolResultRenderer(row.capabilityId)?.invoke(row.result, context)
                is ThreadRow.Artifact -> ArtifactView(row.artifact, registry, context)
                is ThreadRow.AssistantMessage -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val message = row.message
                    MarkdownMessageView(message.text, highlight = screen.activeHighlight)
                    if (message.status == ItemStatus.Incomplete) {
                        Text("This reply is incomplete.", style = theme.captionStyle.copy(color = theme.mutedTextColor))
                    }
                    if (row.showsActions && !configuration.messageActions.isEmpty) {
                        MessageActionBar(
                            message = message,
                            options = configuration.messageActions,
                            canRegenerate = message.id == lastAssistantMessageId && !isGenerating,
                            voice = registry.voice,
                            onCopy = { OpenChatClipboard.copy(androidContext, MarkdownPlainText.from(message.text)) },
                            onReadAloud = { readAloud(message, configuration, screen, scope) },
                            onRegenerate = { session.send(ChatSessionCommand.Regenerate) },
                            onFeedback = { session.send(ChatSessionCommand.SetFeedback(message.id, it)) },
                        )
                    }
                    val disclaimer = brand.disclaimer
                    if (row.showsActions && message.id == lastAssistantMessageId && !disclaimer.isNullOrEmpty()) {
                        Text(disclaimer, style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = Modifier.padding(top = 6.dp))
                    }
                    if (row.isFirstReply && conversation.isIncognito) {
                        Text(brand.resolvedIncognitoNotice, style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = Modifier.padding(top = 2.dp))
                    }
                }
                ThreadRow.PendingReply -> PendingReplyIndicator()
            }
        }
        if (error != null) {
            item(key = "error") {
                ChatErrorRow(error, onRetry = { session.send(ChatSessionCommand.Regenerate) }, onDismiss = { session.send(ChatSessionCommand.DismissError) })
            }
        }
        item(key = ChatScreenState.BOTTOM_ID) { Spacer(Modifier.fillMaxWidth().height(1.dp)) }
    }
}

/** Changes whenever streamed content grows, so the thread can follow the reply. */
private fun streamFingerprint(items: List<dev.openchatui.models.ChatItem>, isGenerating: Boolean): Int {
    var hash = items.size
    when (val last = items.lastOrNull()) {
        is MessageItem -> hash = 31 * hash + last.text.length
        is ReasoningItem -> hash = 31 * hash + last.displayText.length
        null -> Unit
        else -> hash = 31 * hash + last.id.hashCode()
    }
    return 31 * hash + if (isGenerating) 1 else 0
}

private fun readAloud(message: MessageItem, configuration: OpenChatConfiguration, screen: ChatScreenState, scope: kotlinx.coroutines.CoroutineScope) {
    val voice = configuration.registry.voice
    if (voice == null) {
        screen.show("Read Aloud isn't set up in this app.")
        return
    }
    if (voice.speakingMessageId == message.id) {
        voice.stopSpeaking()
    } else {
        val text = MarkdownPlainText.from(message.text)
        scope.launch { voice.readAloud(text, message.id) }
    }
}

/** Floating find bar that replaces the composer: query, "N of M", previous/next, and Done. */
@Composable
internal fun FindInSessionBar(screen: ChatScreenState, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun step(forward: Boolean) {
        if (screen.find.total == 0) return
        screen.find = if (forward) screen.find.next() else screen.find.previous()
        screen.scrollTarget = screen.find.currentItemId
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.weight(1f).height(48.dp).glassSurface(CircleShape).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(OpenChatIcons.Search, null, tint = theme.mutedTextColor, modifier = Modifier.size(18.dp))
            BasicTextField(
                value = screen.findQuery,
                onValueChange = { screen.findQuery = it },
                singleLine = true,
                textStyle = theme.bodyStyle,
                cursorBrush = SolidColor(theme.accentColor),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { step(forward = true) }),
                modifier = Modifier.weight(1f).focusRequester(focus),
                decorationBox = { inner ->
                    if (screen.findQuery.isEmpty()) Text("Find in session", style = theme.bodyStyle.copy(color = theme.mutedTextColor))
                    inner()
                },
            )
            if (screen.findQuery.isNotBlank()) Text(screen.find.label, style = theme.captionStyle, maxLines = 1)
            Icon(OpenChatIcons.ChevronUp, null, tint = theme.primaryTextColor, modifier = Modifier.size(28.dp).clip(CircleShape).button("Previous match") { step(forward = false) }.padding(4.dp))
            Icon(OpenChatIcons.ChevronDown, null, tint = theme.primaryTextColor, modifier = Modifier.size(28.dp).clip(CircleShape).button("Next match") { step(forward = true) }.padding(4.dp))
        }
        Text(
            "Done",
            style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.height(48.dp).glassSurface(CircleShape).button(null) { screen.isFindActive = false }.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}
