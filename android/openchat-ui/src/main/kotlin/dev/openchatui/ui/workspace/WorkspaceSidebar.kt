package dev.openchatui.ui.workspace

import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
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
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatSheet
import dev.openchatui.ui.foundation.SheetSearchField
import dev.openchatui.ui.sheets.ProjectPickerSheet
import java.util.UUID

/**
 * Navigation drawer content: the app name, search, New chat, Pinned (projects and chats), Recents,
 * and Settings. Long-press a chat for its menu.
 */
@Composable
internal fun WorkspaceSidebar(
    workspace: ChatWorkspace,
    configuration: OpenChatConfiguration,
    options: WorkspaceShellOptions,
    onClose: () -> Unit,
    onOpenChat: () -> Unit,
) {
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

    Column(Modifier.fillMaxWidth()) {
        Text(
            brand.appName,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp, bottom = 12.dp).semantics { heading() },
        )
        SheetSearchField("Search chats", searchText, { query ->
            searchText = query
            workspace.send(ChatWorkspaceCommand.SearchSessions(query))
        })
        Spacer(Modifier.height(8.dp))
        NavigationDrawerItem(
            label = { Text("New chat") },
            icon = { Icon(OpenChatIcons.NewChat, contentDescription = null) },
            selected = false,
            onClick = {
                workspace.send(ChatWorkspaceCommand.NewSession())
                onOpenChat()
            },
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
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
                }
                item { SectionHeader("Recents") }
                if (recentChats.isEmpty()) {
                    item { EmptyLine("Your chats show up here.") }
                } else {
                    items(recentChats, key = { "recent-${it.id}" }) { ConversationRow(it, rowActions) }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
        configuration.onOpenSettings?.let { openSettings ->
            HorizontalDivider(Modifier.padding(horizontal = 28.dp))
            NavigationDrawerItem(
                label = { Text("Settings") },
                icon = { Icon(OpenChatIcons.Settings, contentDescription = null) },
                selected = false,
                onClick = {
                    onClose()
                    openSettings()
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }

    renaming?.let { conversation ->
        RenameChatDialog(
            conversation.title,
            onRename = { title -> workspace.send(ChatWorkspaceCommand.RenameSession(conversation.id, title)) },
            onDismiss = { renaming = null },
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

/** Material dialog with an outlined field for a chat's new title. */
@Composable
internal fun RenameChatDialog(currentTitle: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var title by remember(currentTitle) { mutableStateOf(TextFieldValue(currentTitle, TextRange(currentTitle.length))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = { OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = {
            TextButton(onClick = {
                onRename(title.text.trim())
                onDismiss()
            }, enabled = title.text.isNotBlank()) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
        item(key = "project-${project.id}") {
            NavigationDrawerItem(
                label = { Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                icon = { Icon(OpenChatIcons.Folder, contentDescription = null) },
                badge = { Icon(if (project.id in expanded) OpenChatIcons.ChevronDown else OpenChatIcons.ChevronRight, contentDescription = null) },
                selected = false,
                onClick = { onToggle(project.id) },
                modifier = Modifier.semantics { contentDescription = "${project.name}, project" },
            )
        }
        if (project.id in expanded) {
            val chats = conversations.filter { it.projectId == project.id }.sortedByDescending { it.updatedAt }
            if (chats.isEmpty()) {
                item(key = "project-empty-${project.id}") { EmptyLine("No chats yet", Modifier.padding(start = 40.dp)) }
            } else {
                items(chats, key = { "project-${project.id}-${it.id}" }) { ConversationRow(it, actions, Modifier.padding(start = 24.dp)) }
            }
        }
    }
}

/** A drawer subheader. Pinned can collapse. */
@Composable
private fun SectionHeader(title: String, isExpanded: Boolean? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .then(if (onClick != null) Modifier.combinedClickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (isExpanded != null) {
            Icon(
                if (isExpanded) OpenChatIcons.ChevronDown else OpenChatIcons.ChevronRight,
                contentDescription = if (isExpanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun EmptyLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * A chat in the drawer, drawn like a navigation drawer item so long-press can open its menu: the
 * selected chat sits on the secondary container pill, and unread chats are bold with a dot.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(conversation: ChatConversation, actions: ConversationRowActions, modifier: Modifier = Modifier) {
    var menuOpen by remember { mutableStateOf(false) }
    val isSelected = actions.isSelected(conversation)
    Box(modifier) {
        Surface(
            shape = CircleShape,
            color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .semantics {
                    selected = isSelected
                    contentDescription = if (conversation.isUnread) "${conversation.title}, unread" else conversation.title
                },
        ) {
            Row(
                Modifier
                    .combinedClickable(role = Role.Button, onLongClick = { menuOpen = true }) { actions.onOpen(conversation) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    conversation.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (conversation.isUnread) FontWeight.Bold else FontWeight.Normal),
                    color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(8.dp).alpha(if (conversation.isUnread) 1f else 0f).background(MaterialTheme.colorScheme.secondary, CircleShape))
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
            HorizontalDivider()
            MenuItem("Delete", OpenChatIcons.Delete, run(actions.onDelete), destructive = true)
        }
    }
}
