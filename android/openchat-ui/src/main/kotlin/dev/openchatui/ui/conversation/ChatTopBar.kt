package dev.openchatui.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.models.ArtifactItem
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.GhostGlyph
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.shareItem

/**
 * The chat's Material top app bar: the drawer button, the chat title with its project under it,
 * New chat or Activity, and the overflow menu. Tapping the project offers to change or remove it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatTopBar(session: ChatSession, screen: ChatScreenState, shell: ChatShellChrome?, sharesLinks: Boolean) {
    val conversation by session.conversation.collectAsState()
    val projects = shell?.workspace?.projects?.collectAsState()?.value.orEmpty()
    val project = conversation.projectId?.let { id -> projects.firstOrNull { it.id == id } }
    val isIncognito = conversation.isIncognito

    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        navigationIcon = {
            if (shell != null && shell.options.sidebar) {
                IconButton(onClick = shell.openSidebar) { Icon(OpenChatIcons.Menu, contentDescription = "Open navigation drawer") }
            }
        },
        title = {
            when {
                isIncognito -> Text("Incognito")
                project != null -> ProjectTitle(conversation.title.takeUnless { conversation.isEmpty }, project.name, shell, onChange = {
                    screen.activeSheet = ChatSheet.ProjectPicker
                }, onRemove = {
                    shell?.workspace?.send(ChatWorkspaceCommand.AssignProject(conversation.id, null))
                })
                !conversation.isEmpty -> Text(conversation.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        actions = {
            when {
                isIncognito && shell != null ->
                    IconButton(onClick = { shell.workspace.send(ChatWorkspaceCommand.ExitIncognito) }) {
                        Icon(OpenChatIcons.Close, contentDescription = "Leave Incognito")
                    }
                conversation.isEmpty -> if (shell != null && shell.options.incognito) {
                    IconButton(
                        onClick = { shell.workspace.send(ChatWorkspaceCommand.EnterIncognito) },
                        modifier = Modifier.semantics { contentDescription = "Start an Incognito chat" },
                    ) { GhostGlyph() }
                }
                else -> SessionActions(session, screen, shell, sharesLinks)
            }
        },
    )
}

/** The chat title with its project as a tappable line under it. */
@Composable
private fun ProjectTitle(chatTitle: String?, projectName: String, shell: ChatShellChrome?, onChange: () -> Unit, onRemove: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.clickable(enabled = shell != null, role = Role.Button) { menuOpen = true },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (chatTitle != null) Text(chatTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(OpenChatIcons.Folder, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    projectName,
                    style = if (chatTitle == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(OpenChatIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            MenuItem("Change project", OpenChatIcons.Folder, {
                menuOpen = false
                onChange()
            })
            MenuItem("Remove from project", OpenChatIcons.Close, {
                menuOpen = false
                onRemove()
            })
        }
    }
}

/** New chat or Activity, then the overflow menu with everything else for this chat. */
@Composable
private fun SessionActions(session: ChatSession, screen: ChatScreenState, shell: ChatShellChrome?, sharesLinks: Boolean) {
    val brand = LocalChatBrand.current
    val context = LocalContext.current
    val conversation by session.conversation.collectAsState()
    val savedList = shell?.workspace?.conversations?.collectAsState()
    val saved = savedList?.value?.firstOrNull { it.id == conversation.id }
    val hasActivity = conversation.items.any { it is ArtifactItem }
    var menuOpen by remember { mutableStateOf(false) }

    if (hasActivity) {
        IconButton(onClick = { screen.activeSheet = ChatSheet.Activity }) { Icon(OpenChatIcons.Activity, contentDescription = "Activity") }
    } else if (shell != null) {
        IconButton(onClick = { shell.workspace.send(ChatWorkspaceCommand.NewSession()) }) { Icon(OpenChatIcons.NewChat, contentDescription = "New chat") }
    }
    Box {
        IconButton(onClick = { menuOpen = true }) { Icon(OpenChatIcons.MoreVert, contentDescription = "More options") }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            fun close(action: () -> Unit): () -> Unit = {
                menuOpen = false
                action()
            }
            if (shell != null) {
                if (hasActivity) MenuItem("New chat", OpenChatIcons.NewChat, close { shell.workspace.send(ChatWorkspaceCommand.NewSession()) })
                if (saved != null) {
                    MenuItem(if (saved.isPinned) "Unpin" else "Pin", OpenChatIcons.Pin, close { shell.workspace.send(ChatWorkspaceCommand.TogglePin(saved.id)) })
                }
            }
            MenuItem("Find in chat", OpenChatIcons.Search, close { screen.isFindActive = true })
            MenuItem("Conversation outline", OpenChatIcons.Outline, close { screen.activeSheet = ChatSheet.Outline })
            MenuItem("Share", OpenChatIcons.Share, close {
                if (sharesLinks) {
                    screen.activeSheet = ChatSheet.Share
                } else {
                    shareItem(context, CapabilityShareItem.Text(SessionTranscript.text(conversation, brand.assistantName)))
                }
            })
            if (shell != null && saved != null) {
                MenuItem("Rename", OpenChatIcons.Rename, close {
                    screen.renameText = saved.title
                    screen.isRenaming = true
                })
                if (shell.options.projects) {
                    MenuItem(if (saved.projectId == null) "Add to project" else "Change project", OpenChatIcons.Folder, close {
                        screen.activeSheet = ChatSheet.ProjectPicker
                    })
                    if (saved.projectId != null) {
                        MenuItem("Remove from project", OpenChatIcons.Close, close {
                            shell.workspace.send(ChatWorkspaceCommand.AssignProject(saved.id, null))
                        })
                    }
                }
                HorizontalDivider()
                MenuItem("Delete", OpenChatIcons.Delete, close { screen.isConfirmingDelete = true }, destructive = true)
            }
        }
    }
}

@Composable
internal fun MenuItem(title: String, icon: ImageVector, onClick: () -> Unit, destructive: Boolean = false, enabled: Boolean = true) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = { Text(title, color = if (enabled) color else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = onClick,
        enabled = enabled,
    )
}
