package dev.openchatui.ui.sheets

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.ui.conversation.slug
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.SelectionCheckmark
import dev.openchatui.ui.foundation.SheetDivider
import dev.openchatui.ui.foundation.SheetPrimaryButton
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSearchField
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.SheetTextInput
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.mutedTextColor
import java.util.UUID
import kotlinx.coroutines.launch

/** "Skills" sheet: searchable list; each row opens a detail page with "Add to message". */
@Composable
public fun SkillsSheet(session: ChatSession, onClose: () -> Unit) {
    val theme = LocalChatTheme.current
    val configuration by session.configuration.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedSkillId by rememberSaveable { mutableStateOf<String?>(null) }

    val selected = configuration.skills.firstOrNull { it.id == selectedSkillId }
    if (selected != null) {
        SheetScaffold(selected.name, { selectedSkillId = null }, isPushed = true) {
            Text(selected.slug(), style = theme.captionStyle.copy(color = theme.accentColor, fontWeight = FontWeight.Medium), modifier = Modifier.padding(horizontal = 4.dp))
            Text(selected.summary, style = theme.bodyStyle, modifier = Modifier.padding(horizontal = 4.dp))
            if (selected.isEnabled) {
                SheetPrimaryButton("Remove from message", icon = OpenChatIcons.Minus, onClick = {
                    session.send(ChatSessionCommand.SetSkillEnabled(selected.id, false))
                    selectedSkillId = null
                })
            } else {
                SheetPrimaryButton("Add to message", icon = OpenChatIcons.Add, onClick = {
                    session.send(ChatSessionCommand.SetSkillEnabled(selected.id, true))
                    selectedSkillId = null
                    onClose()
                })
            }
        }
        return
    }

    val needle = query.trim()
    val skills = if (needle.isEmpty()) {
        configuration.skills
    } else {
        configuration.skills.filter { it.name.contains(needle, ignoreCase = true) || it.summary.contains(needle, ignoreCase = true) }
    }
    SheetScaffold("Skills", onClose) {
        SheetSearchField("Search skills", query, { query = it })
        when {
            configuration.skills.isEmpty() -> SheetSection { SheetRow(title = "No skills are set up in this app.") }
            skills.isEmpty() -> SheetSection { SheetRow(title = "No skills match your search.") }
            else -> SheetSection {
                skills.forEachIndexed { index, skill ->
                    if (index > 0) SheetDivider()
                    SheetRow(title = skill.name, icon = OpenChatIcons.Skills, subtitle = skill.summary, onClick = { selectedSkillId = skill.id }) {
                        if (skill.isEnabled) Text("Added", style = theme.captionStyle.copy(color = theme.mutedTextColor)) else DisclosureChevron()
                    }
                }
            }
        }
    }
}

/** "Add to project" or "Change project": searchable project list plus "Create a project". */
@Composable
public fun ProjectPickerSheet(workspace: ChatWorkspace, currentProjectId: UUID?, onSelect: (UUID?) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val allProjects by workspace.projects.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var isCreating by rememberSaveable { mutableStateOf(false) }

    if (isCreating) {
        CreateProjectSheet(
            onCreate = { name, goal ->
                scope.launch {
                    workspace.perform(ChatWorkspaceCommand.CreateProject(name, goal))
                    workspace.projects.value.lastOrNull { it.name == name }?.let { onSelect(it.id) }
                    onClose()
                }
            },
            onClose = { isCreating = false },
            isPushed = true,
        )
        return
    }

    val active = allProjects.filter { !it.isArchived }.sortedByDescending { it.updatedAt }
    val needle = query.trim()
    val projects = if (needle.isEmpty()) active else active.filter { it.name.contains(needle, ignoreCase = true) }
    SheetScaffold(if (currentProjectId == null) "Add to project" else "Change project", onClose) {
        SheetSearchField("Search projects", query, { query = it })
        SheetSection { SheetRow(title = "Create a project", icon = OpenChatIcons.Add, onClick = { isCreating = true }) }
        if (projects.isNotEmpty()) {
            SheetSection(title = "Projects") {
                projects.forEachIndexed { index, project ->
                    if (index > 0) SheetDivider()
                    SheetRow(title = project.name, icon = OpenChatIcons.Folder, onClick = {
                        onSelect(project.id)
                        onClose()
                    }) { SelectionCheckmark(project.id == currentProjectId) }
                }
            }
        } else if (active.isNotEmpty()) {
            SheetSection { SheetRow(title = "No projects match your search.") }
        }
        if (currentProjectId != null) {
            SheetSection {
                SheetRow(title = "Remove from project", icon = OpenChatIcons.FolderRemove, onClick = {
                    onSelect(null)
                    onClose()
                })
            }
        }
    }
}

/** New project: "What are you working on?" and "What are you trying to achieve?". */
@Composable
public fun CreateProjectSheet(onCreate: (name: String, goal: String) -> Unit, onClose: () -> Unit, isPushed: Boolean = false) {
    var name by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf("") }
    SheetScaffold("New project", onClose, isPushed = isPushed) {
        SheetTextInput("What are you working on?", "Project name", name, { name = it })
        SheetTextInput(
            "What are you trying to achieve?",
            "Describe your goal, the audience, and anything to keep in mind.",
            goal,
            { goal = it },
            minLines = 4,
            maxLines = 10,
        )
        SheetPrimaryButton("Create project", enabled = name.isNotBlank(), onClick = {
            onCreate(name.trim(), goal.trim())
            if (!isPushed) onClose()
        })
    }
}
