package dev.openchatui.ui.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatConversation
import dev.openchatui.ui.conversation.ChatShellChrome
import dev.openchatui.ui.conversation.ChatView
import dev.openchatui.ui.conversation.ComposerDrawer
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.MenuBarsGlyph
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatTheme
import dev.openchatui.ui.foundation.SheetDivider
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.headlineStyle
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.sheets.ArtifactExport
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The full app shell around [ChatView]: sliding sidebar, Incognito, projects, artifacts, and the
 * optional bottom bar. A thin projection over [ChatWorkspace]; every change goes through
 * `ChatWorkspaceCommand`s.
 *
 * When the app resumes it reloads the workspace and re-attaches the active chat's background
 * run; when the app stops it detaches. Opening a chat from outside the shell, for example from a
 * notification through `ChatWorkspace.openConversation`, switches to Chats and closes the sidebar.
 */
@Composable
public fun ChatWorkspaceView(
    workspace: ChatWorkspace,
    configuration: OpenChatConfiguration,
    modifier: Modifier = Modifier,
    options: WorkspaceShellOptions = WorkspaceShellOptions.Full,
    isSidebarInitiallyOpen: Boolean = false,
    initialTab: WorkspaceTab = WorkspaceTab.Chats,
    initialDraftAttachments: List<ChatAttachment> = emptyList(),
    initialDrawer: ComposerDrawer? = null,
    initialSelectedPhotoIds: List<String> = emptyList(),
) {
    OpenChatTheme(configuration) {
        val theme = LocalChatTheme.current
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var isSidebarOpen by rememberSaveable { mutableStateOf(isSidebarInitiallyOpen && options.sidebar) }
        val openSidebar: () -> Unit = {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            isSidebarOpen = true
        }
        var selectedTab by rememberSaveable { mutableStateOf(initialTab) }
        var hasLoaded by remember { mutableStateOf(false) }
        var initialSession by remember { mutableStateOf<ChatSession?>(null) }
        val activeSession by workspace.activeSession.collectAsState()

        LaunchedEffect(workspace) {
            workspace.load()
            if (workspace.activeSession.value == null) workspace.perform(ChatWorkspaceCommand.NewSession())
            initialSession = workspace.activeSession.value
            hasLoaded = true
        }
        // The first resume arrives before loading finishes; later ones pick up changes made elsewhere.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            if (hasLoaded) scope.launch { workspace.refresh() }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
            scope.launch { workspace.detachActiveSession() }
        }
        LaunchedEffect(workspace) {
            workspace.selectedConversationId.drop(1).collect { id ->
                if (id != null) {
                    selectedTab = WorkspaceTab.Chats
                    isSidebarOpen = false
                }
            }
        }
        BackHandler(enabled = isSidebarOpen) { isSidebarOpen = false }

        val bottomBar: @Composable () -> Unit = {
            WorkspaceBottomBar(selectedTab, { selectedTab = it }, showsProjects = options.projects)
        }

        Box(modifier.fillMaxSize().background(theme.canvasColor)) {
            when (selectedTab) {
                WorkspaceTab.Chats -> {
                    val session = activeSession
                    if (session == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = theme.mutedTextColor)
                        }
                    } else {
                        // Only the first session gets the launch-time draft, so harness scenarios open in the right state.
                        val isInitial = initialSession == null || initialSession === session
                        key(session) {
                            ChatView(
                                session = session,
                                configuration = configuration,
                                shellChrome = ChatShellChrome(
                                    workspace = workspace,
                                    options = options,
                                    openSidebar = openSidebar,
                                    bottomBar = if (options.bottomBar) bottomBar else null,
                                ),
                                initialDraftAttachments = if (isInitial) initialDraftAttachments else emptyList(),
                                initialDrawer = if (isInitial) initialDrawer else null,
                                initialSelectedPhotoIds = if (isInitial) initialSelectedPhotoIds else emptyList(),
                            )
                        }
                    }
                }
                WorkspaceTab.Projects -> TabPage(options, openSidebar, bottomBar) {
                    ProjectsHubView(workspace, configuration, onOpenChat = { selectedTab = WorkspaceTab.Chats })
                }
                WorkspaceTab.Artifacts -> TabPage(options, openSidebar, bottomBar) {
                    ArtifactsLibraryView(workspace, onOpen = { selectedTab = WorkspaceTab.Chats })
                }
            }

            AnimatedVisibility(isSidebarOpen, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(theme.canvasColor.copy(alpha = 0.55f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { isSidebarOpen = false }
                        .semantics { contentDescription = "Close sidebar" },
                )
            }
            AnimatedVisibility(isSidebarOpen, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
                WorkspaceSidebar(
                    workspace = workspace,
                    configuration = configuration,
                    options = options,
                    onClose = { isSidebarOpen = false },
                    onOpenChat = {
                        selectedTab = WorkspaceTab.Chats
                        isSidebarOpen = false
                    },
                )
            }
        }
    }
}

/** A Projects or Artifacts page: sidebar button on top, the shell's bottom bar below. */
@Composable
private fun TabPage(options: WorkspaceShellOptions, openSidebar: () -> Unit, bottomBar: @Composable () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (options.sidebar) {
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 16.dp).padding(top = 4.dp)) {
                FloatingCircleButton("Open sidebar", openSidebar) { MenuBarsGlyph() }
            }
        } else {
            Spacer(Modifier.windowInsetsPadding(WindowInsets.statusBars))
        }
        Box(Modifier.weight(1f)) { content() }
        if (options.bottomBar) bottomBar()
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

/**
 * Three icons on the canvas: Chats, Projects, Artifacts. Only the selected tab sits in a 56x38dp pill.
 *
 * Hosts that show a `ChatView` outside the workspace, such as a separate Incognito chat, can pass
 * this bar as `ChatShellChrome.bottomBar`.
 */
@Composable
public fun WorkspaceBottomBar(selection: WorkspaceTab, onSelect: (WorkspaceTab) -> Unit, modifier: Modifier = Modifier, showsProjects: Boolean = true) {
    val theme = LocalChatTheme.current
    Row(modifier.fillMaxWidth().background(theme.canvasColor).padding(horizontal = 32.dp).padding(bottom = 6.dp)) {
        for (tab in WorkspaceTab.visibleTabs(showsProjects)) {
            val isSelected = tab == selection
            Box(
                Modifier
                    .weight(1f)
                    .height(50.dp)
                    .selectable(isSelected, role = Role.Tab) { onSelect(tab) }
                    .semantics { contentDescription = tab.title },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 56.dp, height = 38.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) theme.elevatedSurfaceColor else androidx.compose.ui.graphics.Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(tab.icon, null, tint = if (isSelected) theme.primaryTextColor else theme.mutedTextColor, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/** Artifacts and files across every saved chat. Opening one switches to its chat. */
@Composable
internal fun ArtifactsLibraryView(workspace: ChatWorkspace, onOpen: () -> Unit) {
    val theme = LocalChatTheme.current
    val conversations by workspace.conversations.collectAsState()
    val entries = remember(conversations) { artifactEntries(conversations) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Artifacts", style = theme.headlineStyle, modifier = Modifier.padding(horizontal = 4.dp))
        SheetSection {
            if (entries.isEmpty()) {
                SheetRow(title = "Artifacts and files from your chats show up here.")
            } else {
                entries.forEachIndexed { index, (conversation, artifact) ->
                    if (index > 0) SheetDivider()
                    SheetRow(
                        title = artifact.title,
                        icon = ArtifactExport.icon(artifact),
                        subtitle = conversation.title,
                        onClick = {
                            workspace.send(ChatWorkspaceCommand.SelectSession(conversation.id))
                            onOpen()
                        },
                    ) { DisclosureChevron() }
                }
            }
        }
    }
}

/** Every artifact across [conversations], newest first, with the chat it belongs to. */
internal fun artifactEntries(conversations: List<ChatConversation>): List<Pair<ChatConversation, ArtifactItem>> =
    conversations
        .flatMap { conversation -> conversation.items.filterIsInstance<ArtifactItem>().map { conversation to it } }
        .sortedByDescending { it.second.createdAt }
