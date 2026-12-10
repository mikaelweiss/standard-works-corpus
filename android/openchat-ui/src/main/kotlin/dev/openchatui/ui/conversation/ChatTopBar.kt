package dev.openchatui.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.GhostGlyph
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.MenuBarsGlyph
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.destructiveColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.glassSurface
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.shareItem

/** Floating chrome at the top of the chat, over a soft canvas fade so the thread recedes beneath it. */
@Composable
internal fun ChatTopBar(session: ChatSession, screen: ChatScreenState, shell: ChatShellChrome?, sharesLinks: Boolean) {
    val theme = LocalChatTheme.current
    val conversation by session.conversation.collectAsState()
    val isIncognito = conversation.isIncognito
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to theme.canvasColor,
                    0.6f to theme.canvasColor.copy(alpha = 0.85f),
                    1f to Color.Transparent,
                ),
            )
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shell != null && shell.options.sidebar) {
                FloatingCircleButton("Open sidebar", onClick = shell.openSidebar) { MenuBarsGlyph() }
            }
            Spacer(Modifier.weight(1f))
            when {
                isIncognito && shell != null ->
                    FloatingCircleButton(OpenChatIcons.Close, "Leave Incognito", { shell.workspace.send(ChatWorkspaceCommand.ExitIncognito) })
                conversation.isEmpty -> if (shell != null && shell.options.incognito) {
                    FloatingCircleButton("Start an Incognito chat", { shell.workspace.send(ChatWorkspaceCommand.EnterIncognito) }) { GhostGlyph() }
                }
                else -> SessionCapsule(session, screen, shell, sharesLinks)
            }
        }
        if (isIncognito) {
            Text("Incognito", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold))
        }
    }
}

/** Activity or New chat, plus the session menu, in one floating capsule. */
@Composable
private fun SessionCapsule(session: ChatSession, screen: ChatScreenState, shell: ChatShellChrome?, sharesLinks: Boolean) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val context = LocalContext.current
    val conversation by session.conversation.collectAsState()
    val savedList = shell?.workspace?.conversations?.collectAsState()
    val saved = savedList?.value?.firstOrNull { it.id == conversation.id }
    val hasActivity = conversation.items.any { it is dev.openchatui.models.ArtifactItem }
    var menuOpen by remember { mutableStateOf(false) }

    Row(Modifier.glassSurface(CircleShape), verticalAlignment = Alignment.CenterVertically) {
        if (hasActivity) {
            CapsuleIcon(OpenChatIcons.Activity, "Activity") { screen.activeSheet = ChatSheet.Activity }
        } else if (shell != null) {
            CapsuleIcon(OpenChatIcons.NewChat, "New chat") { shell.workspace.send(ChatWorkspaceCommand.NewSession()) }
        }
        Box {
            CapsuleIcon(OpenChatIcons.More, "More options") { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = theme.elevatedSurfaceColor) {
                fun close(action: () -> Unit): () -> Unit = {
                    menuOpen = false
                    action()
                }
                if (shell != null) {
                    MenuItem("New chat", OpenChatIcons.NewChat, close { shell.workspace.send(ChatWorkspaceCommand.NewSession()) })
                    if (saved != null) {
                        MenuItem(if (saved.isPinned) "Unpin" else "Pin", OpenChatIcons.Pin, close { shell.workspace.send(ChatWorkspaceCommand.TogglePin(saved.id)) })
                    }
                }
                MenuItem("Find in session", OpenChatIcons.Search, close { screen.isFindActive = true })
                MenuItem("Conversation outline", OpenChatIcons.Outline, close { screen.activeSheet = ChatSheet.Outline })
                if (hasActivity) MenuItem("Activity", OpenChatIcons.Activity, close { screen.activeSheet = ChatSheet.Activity })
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
                    }
                    HorizontalDivider(color = theme.hairlineColor)
                    MenuItem("Delete", OpenChatIcons.Delete, close { screen.isConfirmingDelete = true }, destructive = true)
                }
            }
        }
    }
}

@Composable
private fun CapsuleIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    val theme = LocalChatTheme.current
    Box(
        Modifier.size(44.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = theme.primaryTextColor, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun MenuItem(title: String, icon: ImageVector, onClick: () -> Unit, destructive: Boolean = false, enabled: Boolean = true) {
    val theme = LocalChatTheme.current
    val color = if (destructive) theme.destructiveColor else theme.primaryTextColor
    DropdownMenuItem(
        text = { Text(title, style = theme.bodyStyle.copy(color = if (enabled) color else theme.secondaryTextColor)) },
        leadingIcon = { Icon(icon, null, tint = if (enabled) color else theme.secondaryTextColor, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
        enabled = enabled,
    )
}
