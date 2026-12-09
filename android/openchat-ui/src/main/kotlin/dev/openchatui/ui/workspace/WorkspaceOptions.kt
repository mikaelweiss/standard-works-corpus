package dev.openchatui.ui.workspace

import androidx.compose.ui.graphics.vector.ImageVector
import dev.openchatui.ui.foundation.OpenChatIcons

/** Opt-in parts of the workspace shell. */
public data class WorkspaceShellOptions(
    /** Sliding sidebar with Pinned, Recents, search, and New chat. */
    val sidebar: Boolean = true,
    /** Incognito button on the empty chat. */
    val incognito: Boolean = true,
    /** Projects hub and project assignment. */
    val projects: Boolean = true,
    /** Bottom bar with Chats, Projects, and Artifacts. */
    val bottomBar: Boolean = true,
) {
    public companion object {
        public val Full: WorkspaceShellOptions = WorkspaceShellOptions()
        public val None: WorkspaceShellOptions = WorkspaceShellOptions(sidebar = false, incognito = false, projects = false, bottomBar = false)
    }
}

public enum class WorkspaceTab(public val rawValue: String) {
    Chats("chats"),
    Projects("projects"),
    Artifacts("artifacts");

    public val title: String
        get() = when (this) {
            Chats -> "Chats"
            Projects -> "Projects"
            Artifacts -> "Artifacts"
        }

    public val icon: ImageVector
        get() = when (this) {
            Chats -> OpenChatIcons.ChatsTab
            Projects -> OpenChatIcons.ProjectsTab
            Artifacts -> OpenChatIcons.ArtifactsTab
        }

    public companion object {
        /** The tabs the bottom bar shows: Projects only when the shell offers projects. */
        public fun visibleTabs(showsProjects: Boolean): List<WorkspaceTab> = entries.filter { showsProjects || it != Projects }
    }
}
