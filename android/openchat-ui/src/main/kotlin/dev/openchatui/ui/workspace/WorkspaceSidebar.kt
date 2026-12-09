package dev.openchatui.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatProject
import dev.openchatui.ui.conversation.ConfirmDeleteDialog
import dev.openchatui.ui.conversation.MenuItem
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.Hairline
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatSheet
import dev.openchatui.ui.foundation.PrimaryCircleButton
import dev.openchatui.ui.foundation.ThemedTextField
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.brandTitleStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.glassSurface
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.headlineStyle
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.surfaceColor
import dev.openchatui.ui.sheets.ProjectPickerSheet
import java.util.UUID

/** Sliding sidebar: serif brand title, Pinned (projects and chats), Recents, and a docked search and New chat bar. */
@Composable
internal fun WorkspaceSidebar(
    workspace: ChatWorkspace,
    configuration: OpenChatConfiguration,
    options: WorkspaceShellOptions,
    onClose: () -> Unit,
    onOpenChat: () -> Unit,
) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val conversations by workspace.conversations.collectAsState()
    val projects by workspace.projects.collectAsState()
    val searchResults by workspace.searchResults.collectAsState()
    val selectedId by workspace.selectedConversationId.collectAsState()
    val isIncognito by workspace.isIncognito.collectAsState()
    var searchText by rememberSaveable { mutableStateOf("") }
    var isPinnedExpanded by rememberSaveable { mutableStateOf(true) }
    var expandedProjects by remember { mutableStateOf(setOf<UUID>()) }
    var renaming by remember { mutableStateOf<ChatConversation?>(null) }
    var deleting by remember { mutableStateOf<ChatConversation?>(null) }
    var projectPickerTarget by remember { mutableStateOf<ChatConversation?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    val closeDistance = with(LocalDensity.current) { 60.dp.toPx() }

    val isSearching = searchText.isNotBlank()
    val pinnedChats = conversations.filter { it.isPinned }.sortedByDescending { it.updatedAt }
    val recentChats = conversations.filter { !it.isPinned }.sortedByDescending { it.updatedAt }
    val pinnedProjects = if (options.projects) projects.filter { it.isPinned && !it.isArchived } else emptyList()

    val rowActions = ConversationRowActions(
        isSelected = { it.id == selectedId && !isIncognito },
        onOpen = { conversation ->
            workspace.send(ChatWorkspaceCommand.SelectSession(conversation.id))
            onOpenChat()
        },
        onTogglePin = { workspace.send(ChatWorkspaceCommand.TogglePin(it.id)) },
        onToggleUnread = { workspace.send(ChatWorkspaceCommand.MarkUnread(it.id, !it.isUnread)) },
        onRename = { renaming = it },
        onAssignProject = if (options.projects) ({ projectPickerTarget = it }) else null,
        onDelete = { deleting = it },
    )

    Row(
        Modifier
            .fillMaxHeight()
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta -> dragOffset += delta },
                onDragStopped = {
                    if (dragOffset < -closeDistance) onClose()
                    dragOffset = 0f
                },
            ),
    ) {
        Column(Modifier.width(316.dp).fillMaxHeight().background(theme.surfaceColor).windowInsetsPadding(WindowInsets.statusBars)) {
            Text(brand.appName, style = theme.brandTitleStyle, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            LazyColumn(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (isSearching) {
                    item { SectionHeader("Results") }
                    if (searchResults.isEmpty()) {
                        item { EmptyLine("No chats match your search.") }
                    } else {
                        items(searchResults, key = { "search-${it.id}" }) { ConversationRow(it, rowActions) }
                    }
                } else {
                    if (pinnedChats.isNotEmpty() || pinnedProjects.isNotEmpty()) {
                        item { SectionHeader("Pinned", isExpanded = isPinnedExpanded) { isPinnedExpanded = !isPinnedExpanded } }
                        if (isPinnedExpanded) {
                            pinnedProjectItems(pinnedProjects, conversations, expandedProjects, rowActions) { id ->
                                expandedProjects = if (id in expandedProjects) expandedProjects - id else expandedProjects + id
                            }
                            items(pinnedChats, key = { "pinned-${it.id}" }) { ConversationRow(it, rowActions) }
                        }
                        item { Spacer(Modifier.height(12.dp)) }
                    }
                    item { SectionHeader("Recents") }
                    if (recentChats.isEmpty()) {
                        item { EmptyLine("Your chats show up here.") }
                    } else {
                        items(recentChats, key = { "recent-${it.id}" }) { ConversationRow(it, rowActions) }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
            Row(
                Modifier.fillMaxWidth().imePadding().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                configuration.onOpenSettings?.let { openSettings ->
                    FloatingCircleButton(OpenChatIcons.Settings, "Settings", openSettings)
                }
                Row(
                    Modifier.weight(1f).height(44.dp).glassSurface(CircleShape).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(OpenChatIcons.Search, null, tint = theme.mutedTextColor, modifier = Modifier.size(18.dp))
                    ThemedTextField(searchText, { query ->
                        searchText = query
                        workspace.send(ChatWorkspaceCommand.SearchSessions(query))
                    }, "Search", Modifier.weight(1f))
                    if (isSearching) {
                        Icon(
                            OpenChatIcons.Close,
                            null,
                            tint = theme.mutedTextColor,
                            modifier = Modifier.size(18.dp).clip(CircleShape).button("Clear search") {
                                searchText = ""
                                workspace.send(ChatWorkspaceCommand.SearchSessions(""))
                            },
                        )
                    }
                }
                PrimaryCircleButton(OpenChatIcons.NewChat, "New chat", {
                    workspace.send(ChatWorkspaceCommand.NewSession())
                    onOpenChat()
                }, size = 44.dp)
            }
        }
        Hairline(Modifier.width(1.dp).fillMaxHeight(), theme.hairlineColor)
    }

    renaming?.let { conversation ->
        var title by remember(conversation.id) { mutableStateOf(conversation.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = theme.elevatedSurfaceColor,
            title = { Text("Rename chat", style = theme.headlineStyle) },
            text = { ThemedTextField(title, { title = it }, "Title", Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = {
                    workspace.send(ChatWorkspaceCommand.RenameSession(conversation.id, title))
                    renaming = null
                }, enabled = title.isNotBlank()) { Text("Save", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel", style = theme.bodyStyle.copy(color = theme.secondaryTextColor)) } },
        )
    }
    deleting?.let { conversation ->
        ConfirmDeleteDialog(
            onDelete = {
                workspace.send(ChatWorkspaceCommand.DeleteSession(conversation.id))
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
    projectPickerTarget?.let { conversation ->
        OpenChatSheet(onDismiss = { projectPickerTarget = null }) {
            ProjectPickerSheet(
                workspace,
                conversation.projectId,
                onSelect = { projectId -> workspace.send(ChatWorkspaceCommand.AssignProject(conversation.id, projectId)) },
                onClose = { projectPickerTarget = null },
            )
        }
    }
}

private class ConversationRowActions(
    val isSelected: (ChatConversation) -> Boolean,
    val onOpen: (ChatConversation) -> Unit,
    val onTogglePin: (ChatConversation) -> Unit,
    val onToggleUnread: (ChatConversation) -> Unit,
    val onRename: (ChatConversation) -> Unit,
    val onAssignProject: ((ChatConversation) -> Unit)?,
    val onDelete: (ChatConversation) -> Unit,
)

private fun LazyListScope.pinnedProjectItems(
    projects: List<ChatProject>,
    conversations: List<ChatConversation>,
    expanded: Set<UUID>,
    actions: ConversationRowActions,
    onToggle: (UUID) -> Unit,
) {
    for (project in projects) {
        item(key = "project-${project.id}") { ProjectRow(project, project.id in expanded) { onToggle(project.id) } }
        if (project.id in expanded) {
            val chats = conversations.filter { it.projectId == project.id }.sortedByDescending { it.updatedAt }
            if (chats.isEmpty()) {
                item(key = "project-empty-${project.id}") { EmptyLine("No chats yet", Modifier.padding(start = 34.dp)) }
            } else {
                items(chats, key = { "project-${project.id}-${it.id}" }) { ConversationRow(it, actions, Modifier.padding(start = 24.dp)) }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, isExpanded: Boolean? = null, onClick: (() -> Unit)? = null) {
    val theme = LocalChatTheme.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.button(null, onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold, color = theme.mutedTextColor))
        if (isExpanded != null) {
            Icon(if (isExpanded) OpenChatIcons.ChevronDown else OpenChatIcons.ChevronRight, null, tint = theme.mutedTextColor, modifier = Modifier.size(14.dp))
        }
    }
}

@Composable
private fun EmptyLine(text: String, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    Text(text, style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = modifier.padding(horizontal = 10.dp, vertical = 8.dp))
}

@Composable
private fun ProjectRow(project: ChatProject, isExpanded: Boolean, onToggle: () -> Unit) {
    val theme = LocalChatTheme.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(theme.chipRadius))
            .button("${project.name}, project", onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(OpenChatIcons.Folder, null, tint = theme.secondaryTextColor, modifier = Modifier.size(20.dp))
        Text(project.name, style = theme.bodyStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(if (isExpanded) OpenChatIcons.ChevronDown else OpenChatIcons.ChevronRight, null, tint = theme.mutedTextColor, modifier = Modifier.size(16.dp))
    }
}

/** A chat in the sidebar: unread dot, title, and a long-press menu. */
@Composable
private fun ConversationRow(conversation: ChatConversation, actions: ConversationRowActions, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    var menuOpen by remember { mutableStateOf(false) }
    val isSelected = actions.isSelected(conversation)
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(theme.chipRadius))
                .background(if (isSelected) theme.elevatedSurfaceColor else Color.Transparent)
                .combinedClickable(role = Role.Button, onLongClick = { menuOpen = true }) { actions.onOpen(conversation) }
                .semantics { contentDescription = if (conversation.isUnread) "${conversation.title}, unread" else conversation.title }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(7.dp).alpha(if (conversation.isUnread) 1f else 0f).clip(CircleShape).background(theme.accentColor))
            Text(
                conversation.title,
                style = theme.bodyStyle.copy(fontWeight = if (conversation.isUnread) FontWeight.SemiBold else FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = theme.elevatedSurfaceColor) {
            fun run(action: (ChatConversation) -> Unit): () -> Unit = {
                menuOpen = false
                action(conversation)
            }
            MenuItem(if (conversation.isPinned) "Unpin" else "Pin", OpenChatIcons.Pin, run(actions.onTogglePin))
            MenuItem(
                if (conversation.isUnread) "Mark as read" else "Mark as unread",
                if (conversation.isUnread) OpenChatIcons.MarkRead else OpenChatIcons.MarkUnread,
                run(actions.onToggleUnread),
            )
            MenuItem("Rename", OpenChatIcons.Rename, run(actions.onRename))
            actions.onAssignProject?.let { assign ->
                MenuItem(if (conversation.projectId == null) "Add to project" else "Change project", OpenChatIcons.Folder, run(assign))
            }
            HorizontalDivider(color = theme.hairlineColor)
            MenuItem("Delete", OpenChatIcons.Delete, run(actions.onDelete), destructive = true)
        }
    }
}
