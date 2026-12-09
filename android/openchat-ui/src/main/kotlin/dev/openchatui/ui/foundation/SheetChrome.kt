package dev.openchatui.ui.foundation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Hosts sheet content in a modal bottom sheet on the theme canvas. Sheets draw their own header
 * with [SheetScaffold].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun OpenChatSheet(onDismiss: () -> Unit, fullHeight: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val theme = LocalChatTheme.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = fullHeight),
        containerColor = theme.canvasColor,
        contentColor = theme.primaryTextColor,
        scrimColor = theme.canvasColor.copy(alpha = 0.5f),
        dragHandle = {
            Box(Modifier.padding(top = 8.dp).size(width = 36.dp, height = 4.dp).clip(CircleShape).background(theme.primaryTextColor.copy(alpha = 0.3f)))
        },
        content = content,
    )
}

/** Sheet header: circular button at the leading edge and a centered title. */
@Composable
public fun SheetHeader(
    title: String,
    onLeading: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector = OpenChatIcons.Close,
    leadingLabel: String = "Close",
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val theme = LocalChatTheme.current
    Box(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
        Text(
            title,
            style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 56.dp).semantics { heading() },
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FloatingCircleButton(leadingIcon, leadingLabel, onLeading, size = 36.dp)
            Spacer(Modifier.weight(1f))
            trailing()
        }
    }
}

/**
 * Sheet body: header plus a scrolling column of grouped sections.
 *
 * @param isPushed Pushed detail pages show a back chevron instead of a close button.
 */
@Composable
public fun SheetScaffold(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isPushed: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val theme = LocalChatTheme.current
    Column(modifier.fillMaxWidth().background(theme.canvasColor)) {
        SheetHeader(
            title = title,
            onLeading = onClose,
            leadingIcon = if (isPushed) OpenChatIcons.ChevronLeft else OpenChatIcons.Close,
            leadingLabel = if (isPushed) "Back" else "Close",
        )
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(22.dp),
            content = content,
        )
    }
}

/** A titled group of rows on a rounded card. */
@Composable
public fun SheetSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.cardRadius)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            Text(title, style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() })
        }
        Column(
            Modifier.fillMaxWidth().clip(shape).background(theme.surfaceColor).border(1.dp, theme.hairlineColor, shape),
            content = content,
        )
        if (footer != null) {
            Text(footer, style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

@Composable
public fun SheetDivider() {
    Hairline(Modifier.padding(start = 16.dp))
}

/** Icon, title, optional subtitle, and a trailing accessory. Clickable when [onClick] is set. */
@Composable
public fun SheetRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    accessory: @Composable RowScope.() -> Unit = {},
) {
    val theme = LocalChatTheme.current
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(20.dp).width(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = theme.bodyStyle)
            if (subtitle != null) {
                Text(subtitle, style = theme.captionStyle.copy(color = theme.mutedTextColor), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        accessory()
    }
}

/** Trailing chevron for rows that open a detail page. */
@Composable
public fun DisclosureChevron() {
    Icon(OpenChatIcons.ChevronRight, contentDescription = null, tint = LocalChatTheme.current.mutedTextColor, modifier = Modifier.size(18.dp))
}

@Composable
public fun SelectionCheckmark(isSelected: Boolean) {
    Icon(
        OpenChatIcons.Check,
        contentDescription = if (isSelected) "Selected" else null,
        tint = LocalChatTheme.current.accentColor,
        modifier = Modifier.size(18.dp).alpha(if (isSelected) 1f else 0f),
    )
}

/** A single- or multi-line text field drawn with theme tokens and a placeholder. */
@Composable
public fun ThemedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    maxLines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val theme = LocalChatTheme.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        textStyle = theme.bodyStyle,
        cursorBrush = SolidColor(theme.accentColor),
        singleLine = maxLines == 1,
        minLines = minLines,
        maxLines = maxLines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = theme.bodyStyle.copy(color = theme.mutedTextColor))
                inner()
            }
        },
    )
}

/** Rounded search field used in sheets. */
@Composable
public fun SheetSearchField(prompt: String, text: String, onTextChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(theme.chipRadius)).background(theme.surfaceColor).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(OpenChatIcons.Search, contentDescription = null, tint = theme.mutedTextColor, modifier = Modifier.size(18.dp))
        ThemedTextField(text, onTextChange, prompt, Modifier.weight(1f))
        if (text.isNotEmpty()) {
            Icon(
                OpenChatIcons.Close,
                contentDescription = null,
                tint = theme.mutedTextColor,
                modifier = Modifier.size(18.dp).clip(CircleShape).button("Clear search") { onTextChange("") },
            )
        }
    }
}

/** Full-width capsule for a sheet's main action. */
@Composable
public fun SheetPrimaryButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val theme = LocalChatTheme.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(theme.primaryActionFill.copy(alpha = if (enabled) 1f else 0.4f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = theme.primaryActionForeground, modifier = Modifier.size(18.dp))
        Text(title, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold, color = theme.primaryActionForeground))
    }
}

/** Labeled input card. */
@Composable
public fun SheetTextInput(
    label: String,
    prompt: String,
    text: String,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    maxLines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.cardRadius)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 4.dp))
        ThemedTextField(
            value = text,
            onValueChange = onTextChange,
            placeholder = prompt,
            minLines = minLines,
            maxLines = maxLines,
            keyboardType = keyboardType,
            modifier = Modifier.fillMaxWidth().clip(shape).background(theme.surfaceColor).border(1.dp, theme.hairlineColor, shape).padding(14.dp),
        )
    }
}

/** A row of mutually exclusive options in a capsule, with the selected one on an elevated pill. */
@Composable
public fun <T> SegmentedPicker(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalChatTheme.current
    Row(modifier.fillMaxWidth().clip(CircleShape).background(theme.canvasColor).padding(3.dp)) {
        for (option in options) {
            val isSelected = option == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(if (isSelected) theme.elevatedSurfaceColor else Color.Transparent)
                    .selectable(isSelected, role = Role.Tab) { onSelect(option) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(option),
                    style = theme.captionStyle.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) theme.primaryTextColor else theme.secondaryTextColor,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

/** A switch drawn with theme tokens. Disabled switches say why in the row's subtitle. */
@Composable
public fun ThemedSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String, enabled: Boolean = true) {
    val theme = LocalChatTheme.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label },
        colors = SwitchDefaults.colors(
            checkedThumbColor = theme.onAccentColor,
            checkedTrackColor = theme.accentColor,
            checkedBorderColor = theme.accentColor,
            uncheckedThumbColor = theme.secondaryTextColor,
            uncheckedTrackColor = theme.elevatedSurfaceColor,
            uncheckedBorderColor = theme.separatorColor,
        ),
    )
}
