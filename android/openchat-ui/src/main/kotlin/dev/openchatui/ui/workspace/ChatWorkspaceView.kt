@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.openchatui.ui.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatTheme
import dev.openchatui.ui.sheets.ArtifactExport
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The full app shell around [ChatView]: a navigation drawer, Incognito, projects, artifacts, and
 * the optional navigation bar. A thin projection over [ChatWorkspace]; every change goes through
 * `ChatWorkspaceCommand`s.
 *
 * When the app resumes it reloads the workspace and re-attaches the active chat's background
 * run; when the app stops it detaches. Opening a chat from outside the shell, for example from a
 * notification through `ChatWorkspace.openConversation`, switches to Chats and closes the drawer.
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
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var isSidebarOpen by rememberSaveable { mutableStateOf(isSidebarInitiallyOpen && options.sidebar) }
        val drawerState = rememberDrawerState(if (isSidebarOpen) DrawerValue.Open else DrawerValue.Closed)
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
        // The drawer's own gestures and the shell's open state stay in step both ways.
        LaunchedEffect(isSidebarOpen) {
            if (isSidebarOpen) drawerState.open() else drawerState.close()
        }
        LaunchedEffect(drawerState) {
            snapshotFlow { drawerState.currentValue }.collect { isSidebarOpen = it == DrawerValue.Open }
        }
        BackHandler(enabled = isSidebarOpen) { isSidebarOpen = false }

        val bottomBar: @Composable () -> Unit = {
            WorkspaceBottomBar(selectedTab, { selectedTab = it }, showsProjects = options.projects)
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = options.sidebar,
            modifier = modifier,
            drawerContent = {
                ModalDrawerSheet {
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
            },
        ) {
            when (selectedTab) {
                WorkspaceTab.Chats -> {
                    val session = activeSession
                    if (session == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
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
                WorkspaceTab.Projects -> ProjectsHubView(
                    workspace,
                    configuration,
                    onOpenChat = { selectedTab = WorkspaceTab.Chats },
                    openSidebar = if (options.sidebar) openSidebar else null,
                    bottomBar = if (options.bottomBar) bottomBar else null,
                )
                WorkspaceTab.Artifacts -> ArtifactsLibraryView(
                    workspace,
                    onOpen = { selectedTab = WorkspaceTab.Chats },
                    openSidebar = if (options.sidebar) openSidebar else null,
                    bottomBar = if (options.bottomBar) bottomBar else null,
                )
            }
        }
    }
}

/** The drawer button for a top app bar's navigation slot. */
@Composable
internal fun DrawerButton(openSidebar: (() -> Unit)?) {
    if (openSidebar != null) {
        IconButton(onClick = openSidebar) { Icon(OpenChatIcons.Menu, contentDescription = "Open navigation drawer") }
    }
}

/** A tab's page: a large top app bar that collapses on scroll, the content, and the navigation bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TabScaffold(
    title: String,
    openSidebar: (() -> Unit)?,
    bottomBar: (@Composable () -> Unit)?,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues, TopAppBarScrollBehavior) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { DrawerButton(openSidebar) },
                actions = actions,
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = { bottomBar?.invoke() },
        floatingActionButton = floatingActionButton,
    ) { padding -> content(padding, scrollBehavior) }
}

/**
 * The Material navigation bar: Chats, Projects, and Artifacts.
 *
 * Hosts that show a `ChatView` outside the workspace, such as a separate Incognito chat, can pass
 * this bar as `ChatShellChrome.bottomBar`.
 */
@Composable
public fun WorkspaceBottomBar(selection: WorkspaceTab, onSelect: (WorkspaceTab) -> Unit, modifier: Modifier = Modifier, showsProjects: Boolean = true) {
    NavigationBar(modifier) {
        for (tab in WorkspaceTab.visibleTabs(showsProjects)) {
            NavigationBarItem(
                selected = tab == selection,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.title) },
            )
        }
    }
}

/** Artifacts and files across every saved chat. Opening one switches to its chat. */
@Composable
internal fun ArtifactsLibraryView(
    workspace: ChatWorkspace,
    onOpen: () -> Unit,
    openSidebar: (() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
) {
    val conversations by workspace.conversations.collectAsState()
    val entries = remember(conversations) { artifactEntries(conversations) }
    TabScaffold("Artifacts", openSidebar, bottomBar) { padding, _ ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    "Artifacts and files from your chats show up here.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(contentPadding = padding) {
                items(entries, key = { it.second.id }) { (conversation, artifact) ->
                    ListItem(
                        headlineContent = { Text(artifact.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(conversation.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(ArtifactExport.icon(artifact), contentDescription = null) },
                        modifier = Modifier.clickableRow {
                            workspace.send(ChatWorkspaceCommand.SelectSession(conversation.id))
                            onOpen()
                        },
                    )
                }
            }
        }
    }
}

internal fun Modifier.clickableRow(onClick: () -> Unit): Modifier =
    this.clickable(role = Role.Button, onClick = onClick)

/** Every artifact across [conversations], newest first, with the chat it belongs to. */
internal fun artifactEntries(conversations: List<ChatConversation>): List<Pair<ChatConversation, ArtifactItem>> =
    conversations
        .flatMap { conversation -> conversation.items.filterIsInstance<ArtifactItem>().map { conversation to it } }
        .sortedByDescending { it.second.createdAt }
