package dev.openchatui.ui.conversation

import androidx.compose.ui.zIndex

import androidx.compose.runtime.DisposableEffect

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ReasoningItem
import dev.openchatui.ui.composer.ChatComposerView
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.NoticeBanner
import dev.openchatui.ui.foundation.OpenChatBrandMark
import dev.openchatui.ui.foundation.OpenChatBrandMarkSource
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatSheet
import dev.openchatui.ui.foundation.OpenChatTheme
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.ThemedTextField
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.codeBackgroundColor
import dev.openchatui.ui.foundation.destructiveColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.greetingStyle
import dev.openchatui.ui.foundation.headlineStyle
import dev.openchatui.ui.foundation.mark
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.resolvedGreeting
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.surfaceColor
import dev.openchatui.ui.sheets.ActivitySheet
import dev.openchatui.ui.sheets.ConnectorsSheet
import dev.openchatui.ui.sheets.ConversationShareSheet
import dev.openchatui.ui.sheets.ConversationOutlineSheet
import dev.openchatui.ui.sheets.ModelSelectorSheet
import dev.openchatui.ui.sheets.MoreOptionsSheet
import dev.openchatui.ui.sheets.ProjectPickerSheet
import dev.openchatui.ui.sheets.SkillsSheet
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A complete, embeddable chat screen: thread, floating chrome, composer, inline drawers, and sheets.
 *
 * It is a thin projection over [ChatSession]. Every change to the conversation goes through
 * `ChatSessionCommand`s; this composable only keeps presentation state such as open sheets.
 *
 * Standalone, it re-attaches background runs when the app resumes and detaches when it stops.
 * Inside a workspace shell, the shell does that instead.
 *
 * @param shellChrome Supplied by `ChatWorkspaceView`. Standalone embeds pass `null`.
 * @param initialDraftAttachments Attachments to place in the composer, for demos and restoration.
 * @param initialDrawer Opens the camera or photos drawer on first appearance, for harness scenarios.
 * @param initialSelectedPhotoIds `previewPhotos` IDs already selected when the photos drawer first opens.
 */
@Composable
public fun ChatView(
    session: ChatSession,
    configuration: OpenChatConfiguration,
    modifier: Modifier = Modifier,
    shellChrome: ChatShellChrome? = null,
    initialDraftAttachments: List<ChatAttachment> = emptyList(),
    initialDrawer: ComposerDrawer? = null,
    initialSelectedPhotoIds: List<String> = emptyList(),
) {
    OpenChatTheme(configuration) {
        ChatViewContent(session, configuration, modifier, shellChrome, initialDraftAttachments, initialDrawer, initialSelectedPhotoIds)
    }
}

@Composable
private fun ChatViewContent(
    session: ChatSession,
    configuration: OpenChatConfiguration,
    modifier: Modifier,
    shellChrome: ChatShellChrome?,
    initialDraftAttachments: List<ChatAttachment>,
    initialDrawer: ComposerDrawer?,
    initialSelectedPhotoIds: List<String>,
) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val screen = remember(session) { ChatScreenState(initialDrawer, initialDraftAttachments, initialSelectedPhotoIds) }
    val capabilityContext = remember(session) { ChatCapabilityContext(session, screen, configuration, androidContext.applicationContext) }
    val listState = rememberLazyListState()
    val conversation by session.conversation.collectAsState()
    val isGenerating by session.isGenerating.collectAsState()
    val draft by session.draft.collectAsState()
    var greetingTime by remember { mutableStateOf(ZonedDateTime.now()) }

    LaunchedEffect(theme) { capabilityContext.theme = theme }

    // Lifecycle: refresh the greeting, and when standalone, re-attach or detach background runs.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        greetingTime = ZonedDateTime.now()
        if (shellChrome == null) session.send(ChatSessionCommand.ResumeIfNeeded)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // The microphone stops when the app leaves the screen, so voice mode ends with it.
        screen.voiceMode?.let { screen.endedVoiceChatMillis = it.end() }
        screen.voiceMode = null
        if (shellChrome == null) session.send(ChatSessionCommand.Detach)
    }
    DisposableEffect(screen) {
        onDispose {
            screen.voiceMode?.end()
            screen.voiceMode = null
        }
    }

    LaunchedEffect(screen.notice) {
        val notice = screen.notice ?: return@LaunchedEffect
        delay(4_000)
        if (screen.notice == notice) screen.notice = null
    }
    LaunchedEffect(screen.findQuery, screen.isFindActive) {
        if (!screen.isFindActive) {
            screen.findQuery = ""
            screen.find = FindInSessionState()
            return@LaunchedEffect
        }
        screen.find = screen.find.updated(session.search(screen.findQuery))
        screen.scrollTarget = screen.find.currentItemId
    }

    BackHandler(enabled = screen.isFindActive || screen.drawer != null) {
        if (screen.isFindActive) screen.isFindActive = false else screen.drawer = null
    }

    val isEmpty = conversation.items.none { it !is ReasoningItem || it.hasVisibleContent } && !isGenerating
    val showsShellBottomBar = ShellBottomBarRules.showsBottomBar(
        hasBottomBar = shellChrome?.bottomBar != null,
        draft = draft,
        hasDraftAttachments = screen.draftAttachments.isNotEmpty(),
        isDrawerOpen = screen.drawer != null,
        isComposerFocused = screen.isComposerFocused,
        isFindActive = screen.isFindActive,
        isVoiceModeActive = screen.voiceMode != null,
    )
    val canUseProjects = shellChrome != null && shellChrome.options.projects && !conversation.isIncognito

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = theme.canvasColor,
        contentColor = theme.primaryTextColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { ChatTopBar(session, screen, shellChrome, configuration.sharing != null) },
        bottomBar = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val endedVoiceChat = screen.endedVoiceChatMillis
                AnimatedVisibility(endedVoiceChat != null && screen.voiceMode == null, enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut()) {
                    val reply = conversation.messages.lastOrNull { it.role == dev.openchatui.models.MessageRole.Assistant }
                    dev.openchatui.ui.composer.VoiceChatEndedPill(endedVoiceChat ?: 0L, reply?.feedback) { feedback ->
                        if (reply != null) session.send(ChatSessionCommand.SetFeedback(reply.id, feedback))
                    }
                }
                AnimatedVisibility(screen.notice != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    NoticeBanner(screen.notice.orEmpty(), onDismiss = { screen.notice = null }, modifier = Modifier.padding(horizontal = 16.dp))
                }
                Column(Modifier.background(theme.canvasColor)) {
                    if (screen.isFindActive) {
                        FindInSessionBar(screen, Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp))
                    } else {
                        ChatComposerView(session, screen, configuration, canUseProjects)
                    }
                    val bar = shellChrome?.bottomBar
                    AnimatedVisibility(showsShellBottomBar && bar != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                        bar?.invoke()
                    }
                    // Keeps controls above the system bar and the keyboard. The navigation bar pads itself, so it needs none.
                    // Drawers extend their color into it.
                    if (!(showsShellBottomBar && bar != null)) {
                        val insetColor = when (screen.drawer) {
                            ComposerDrawer.Camera -> theme.codeBackgroundColor
                            ComposerDrawer.Photos -> theme.surfaceColor
                            null -> theme.canvasColor
                        }
                        Spacer(Modifier.fillMaxWidth().background(insetColor).windowInsetsBottomHeight(WindowInsets.navigationBars.union(WindowInsets.ime)))
                    }
                }
            }
        },
    ) { padding ->
        if (screen.voiceMode?.isMicMuted == true) {
            Box(Modifier.fillMaxWidth().padding(padding).padding(top = 6.dp).zIndex(1f), contentAlignment = Alignment.TopCenter) {
                androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.CircleShape, color = androidx.compose.material3.MaterialTheme.colorScheme.errorContainer) {
                    Text("Microphone off", style = androidx.compose.material3.MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
        }
        if (isEmpty) {
            EmptyState(greetingTime, Modifier.padding(padding))
        } else {
            Box(Modifier.fillMaxSize()) {
                MessageThreadView(session, screen, configuration, capabilityContext, padding, listState)
                AnimatedVisibility(
                    visible = screen.isScrolledUp && !screen.isFindActive,
                    enter = fadeIn() + scaleIn(initialScale = 0.8f),
                    exit = fadeOut() + scaleOut(targetScale = 0.8f),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(padding).padding(bottom = 10.dp),
                ) {
                    androidx.compose.material3.SmallFloatingActionButton(
                        onClick = { screen.scrollTarget = ChatScreenState.BOTTOM_ID },
                        containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) { androidx.compose.material3.Icon(OpenChatIcons.ArrowDown, contentDescription = "Scroll to bottom") }
                }
            }
        }
    }

    screen.activeSheet?.let { sheet ->
        val close = { screen.activeSheet = null }
        OpenChatSheet(onDismiss = close, fullHeight = sheet == ChatSheet.Connectors || sheet == ChatSheet.LiveVoice) {
            when (sheet) {
                ChatSheet.Model -> ModelSelectorSheet(session, configuration, close)
                ChatSheet.More -> MoreOptionsSheet(session, configuration, close)
                ChatSheet.Connectors -> ConnectorsSheet(session, configuration, close)
                ChatSheet.Skills -> SkillsSheet(session, close)
                ChatSheet.ProjectPicker -> shellChrome?.workspace?.let { workspace ->
                    ProjectPickerSheet(workspace, conversation.projectId, { projectId -> assignProject(projectId, session, workspace, scope) }, close)
                }
                ChatSheet.Outline -> ConversationOutlineSheet(session, onJump = { screen.scrollTarget = it }, onClose = close)
                ChatSheet.Activity -> ActivitySheet(session.activityItems, onOpen = { screen.fullScreenArtifact = it }, onClose = close)
                ChatSheet.LiveVoice -> configuration.registry.liveVoice?.invoke(capabilityContext, close)
                ChatSheet.Share -> configuration.sharing?.let { ConversationShareSheet(conversation, it, close) }
                is ChatSheet.Capability -> SheetScaffold(sheet.title, close) { sheet.content() }
            }
        }
    }

    screen.fullScreenArtifact?.let { artifact ->
        FullScreenArtifact(artifact, configuration, capabilityContext) { screen.fullScreenArtifact = null }
    }

    if (screen.isRenaming) {
        dev.openchatui.ui.workspace.RenameChatDialog(
            screen.renameText,
            onRename = { title -> shellChrome?.workspace?.send(ChatWorkspaceCommand.RenameSession(conversation.id, title)) },
            onDismiss = { screen.isRenaming = false },
        )
    }

    if (screen.isConfirmingDelete) {
        ConfirmDeleteDialog(
            onDelete = {
                shellChrome?.workspace?.send(ChatWorkspaceCommand.DeleteSession(conversation.id))
                screen.isConfirmingDelete = false
            },
            onDismiss = { screen.isConfirmingDelete = false },
        )
    }
}

/** Centered brand mark and serif time-of-day greeting. */
@Composable
private fun EmptyState(now: ZonedDateTime, modifier: Modifier) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    Column(
        modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
    ) {
        if (brand.mark != OpenChatBrandMarkSource.None) OpenChatBrandMark(size = 44.dp)
        Text(brand.resolvedGreeting(now), style = theme.greetingStyle.copy(textAlign = TextAlign.Center))
    }
}

/** Assigns the saved conversation to a project, or restarts an unsaved empty chat inside it. */
private fun assignProject(projectId: UUID?, session: ChatSession, workspace: ChatWorkspace, scope: kotlinx.coroutines.CoroutineScope) {
    val conversationId = session.conversation.value.id
    if (workspace.conversations.value.any { it.id == conversationId }) {
        workspace.send(ChatWorkspaceCommand.AssignProject(conversationId, projectId))
    } else {
        val draft = session.draft.value
        scope.launch {
            workspace.perform(ChatWorkspaceCommand.NewSession(projectId))
            workspace.activeSession.value?.draft?.value = draft
        }
    }
}

@Composable
private fun FullScreenArtifact(artifact: ArtifactItem, configuration: OpenChatConfiguration, context: ChatCapabilityContext, dismiss: () -> Unit) {
    val theme = LocalChatTheme.current
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        dev.openchatui.ui.foundation.DialogSystemBars(theme.canvasColor)
        Box(Modifier.fillMaxSize().background(theme.canvasColor)) {
            val renderer = configuration.registry.fullScreenArtifactRenderer
            if (renderer != null) {
                renderer(artifact, context, dismiss)
            } else {
                SheetScaffold(artifact.title, dismiss) { ArtifactFallbackCard(artifact) }
            }
        }
    }
}

@Composable
internal fun ConfirmDeleteDialog(onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete this chat?") },
        text = { Text("This can't be undone.") },
        confirmButton = {
            TextButton(onClick = onDelete) { Text("Delete", color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
