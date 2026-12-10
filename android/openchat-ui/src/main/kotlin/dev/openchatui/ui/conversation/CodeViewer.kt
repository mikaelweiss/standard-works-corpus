package dev.openchatui.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.openchatui.core.SyntaxHighlighter
import dev.openchatui.core.SyntaxTokenKind
import dev.openchatui.models.ChatTheme
import dev.openchatui.ui.foundation.DialogSystemBars
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatClipboard
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.codeBackgroundColor
import dev.openchatui.ui.foundation.codeBlockRadius
import dev.openchatui.ui.foundation.codeStyle
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.syntaxPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Labels for code: "swift" on the block, "Swift" in the viewer title, "Code" when unknown. */
public object CodeLanguageLabel {
    public fun block(language: String?): String = language?.trim()?.lowercase()?.ifEmpty { null } ?: "Code"

    public fun display(language: String?): String =
        language?.trim()?.ifEmpty { null }?.replaceFirstChar(Char::uppercaseChar) ?: "Code"
}

internal fun highlightCode(code: String, language: String?, theme: ChatTheme): AnnotatedString {
    val palette = theme.syntaxPalette
    return buildAnnotatedString {
        for (token in SyntaxHighlighter.tokenize(code, SyntaxHighlighter.Language.fromLabel(language))) {
            val italic = token.kind == SyntaxTokenKind.Comment
            withStyle(SpanStyle(color = palette.color(token.kind), fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)) {
                append(token.text)
            }
        }
    }
}

/** Tier 1 code block: language label, syntax colors, horizontal scroll, Copy, and a full-screen viewer. */
@Composable
public fun CodeBlockView(language: String?, code: String, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var didCopy by remember { mutableStateOf(false) }
    var isExpanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.codeBlockRadius)
    val highlighted = remember(code, language, theme) { highlightCode(code, language, theme) }
    Column(modifier.fillMaxWidth().background(theme.codeBackgroundColor, shape).border(1.dp, theme.hairlineColor, shape)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                CodeLanguageLabel.block(language),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    OpenChatClipboard.copy(context, code)
                    didCopy = true
                    scope.launch {
                        delay(1_600)
                        didCopy = false
                    }
                },
                modifier = Modifier.clearAndSetSemantics { contentDescription = if (didCopy) "Copied code" else "Copy code" },
            ) {
                Icon(if (didCopy) OpenChatIcons.Check else OpenChatIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(if (didCopy) "Copied" else "Copy", modifier = Modifier.padding(start = 6.dp))
            }
            IconButton(onClick = { isExpanded = true }) {
                Icon(OpenChatIcons.FullScreen, contentDescription = "Open full screen", modifier = Modifier.size(20.dp))
            }
        }
        HorizontalDivider(color = theme.hairlineColor)
        Text(
            highlighted,
            style = theme.codeStyle.copy(color = theme.mutedTextColor),
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),
        )
    }
    if (isExpanded) CodeViewerPage(language, code, onClose = { isExpanded = false })
}

/**
 * Full-screen code: line numbers in a muted gutter beside syntax-colored, selectable text that
 * scrolls both ways, or wraps long lines.
 */
@Composable
public fun CodeDocumentView(
    language: String?,
    code: String,
    modifier: Modifier = Modifier,
    wrapsLines: Boolean = false,
    showsLineNumbers: Boolean = true,
) {
    val theme = LocalChatTheme.current
    val lines = remember(code) { code.split("\n") }
    val gutter = theme.codeStyle.copy(color = theme.mutedTextColor, textAlign = TextAlign.End)
    val gutterWidth = (lines.size.toString().length * 9).dp
    val vertical = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
    SelectionContainer(modifier) {
        if (wrapsLines) {
            // Wrapped lines break the one-to-one match with a number column, so each line carries its own.
            Column(vertical.padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                lines.forEachIndexed { index, line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (showsLineNumbers) {
                            Text("${index + 1}", style = gutter, modifier = Modifier.widthIn(min = gutterWidth).clearAndSetSemantics {})
                        }
                        Text(highlightCode(line.ifEmpty { " " }, language, theme), style = theme.codeStyle, modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            Row(vertical.horizontalScroll(rememberScrollState()).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (showsLineNumbers) {
                    Text((1..lines.size).joinToString("\n"), style = gutter, modifier = Modifier.clearAndSetSemantics {})
                }
                Text(highlightCode(code, language, theme), style = theme.codeStyle, softWrap = false)
            }
        }
    }
}

/** Full-screen code page: "<Language> code", Close, Copy, and a menu for line wrapping and numbers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun CodeViewerPage(language: String?, code: String, onClose: () -> Unit) {
    val theme = LocalChatTheme.current
    val context = LocalContext.current
    var wrapsLines by rememberSaveable { mutableStateOf(false) }
    var showsLineNumbers by rememberSaveable { mutableStateOf(true) }
    var didCopy by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogSystemBars(theme.canvasColor)
        Scaffold(
            containerColor = theme.canvasColor,
            topBar = {
                TopAppBar(
                    title = { Text("${CodeLanguageLabel.display(language)} code", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(OpenChatIcons.Close, contentDescription = "Close") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = theme.canvasColor),
                    actions = {
                        IconButton(onClick = {
                            OpenChatClipboard.copy(context, code)
                            didCopy = true
                        }) { Icon(if (didCopy) OpenChatIcons.Check else OpenChatIcons.Copy, contentDescription = if (didCopy) "Copied" else "Copy") }
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Icon(OpenChatIcons.MoreVert, contentDescription = "More options") }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Wrap long lines") },
                                    trailingIcon = { Checkbox(checked = wrapsLines, onCheckedChange = null) },
                                    onClick = { wrapsLines = !wrapsLines },
                                )
                                DropdownMenuItem(
                                    text = { Text("Line numbers") },
                                    trailingIcon = { Checkbox(checked = showsLineNumbers, onCheckedChange = null) },
                                    onClick = { showsLineNumbers = !showsLineNumbers },
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            CodeDocumentView(
                language,
                code,
                Modifier.padding(padding).semantics { contentDescription = "${CodeLanguageLabel.display(language)} code" },
                wrapsLines = wrapsLines,
                showsLineNumbers = showsLineNumbers,
            )
        }
    }
}
