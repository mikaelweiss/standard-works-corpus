package dev.openchatui.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.core.MarkdownBlock
import dev.openchatui.core.MarkdownBlockParser
import dev.openchatui.core.MarkdownInline
import dev.openchatui.core.MarkdownInlineParser
import dev.openchatui.core.MarkdownListItem
import dev.openchatui.core.SyntaxHighlighter
import dev.openchatui.core.SyntaxTokenKind
import dev.openchatui.core.TableAlignment
import dev.openchatui.models.ChatTheme
import dev.openchatui.ui.foundation.Hairline
import dev.openchatui.ui.foundation.LocalCapabilityViewRegistry
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.MathRendererSet
import dev.openchatui.ui.foundation.OpenChatClipboard
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.VerticalRule
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.cardRadius
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.codeBackgroundColor
import dev.openchatui.ui.foundation.codeBlockRadius
import dev.openchatui.ui.foundation.codeStyle
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.highlightColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.separatorColor
import dev.openchatui.ui.foundation.surfaceColor
import dev.openchatui.ui.foundation.syntaxPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tier 1 Markdown renderer for assistant prose.
 *
 * Parses with `MarkdownBlockParser` from `:openchat-core`, so partial streamed text renders as it
 * arrives. Math goes to the registry's math renderer when one is registered and falls back to
 * monospace source text otherwise.
 *
 * @param highlight Find-in-session query to highlight.
 */
@Composable
public fun MarkdownMessageView(text: String, modifier: Modifier = Modifier, highlight: String? = null) {
    val blocks = remember(text) { MarkdownBlockParser().parse(text) }
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            for (block in blocks) MarkdownBlockView(block, highlight)
        }
    }
}

/** Builds styled inline text: bold, italic, strikethrough, code, links, and inline math. */
internal class MarkdownInlineRenderer(
    private val theme: ChatTheme,
    private val math: MathRendererSet?,
    private val highlight: String?,
    private val fontSize: Double = theme.typography.bodySize,
    private val weight: FontWeight = FontWeight.Normal,
    private val color: Color = theme.primaryTextColor,
) {
    private data class Style(val bold: Boolean = false, val italic: Boolean = false, val strikethrough: Boolean = false)

    fun text(source: String): AnnotatedString = text(MarkdownInlineParser().parse(source))

    fun text(inlines: List<MarkdownInline>): AnnotatedString {
        val built = buildAnnotatedString { append(inlines, Style()) }
        val query = highlight?.trim()
        if (query.isNullOrEmpty()) return built
        val ranges = HighlightRanges.find(built.text, query)
        if (ranges.isEmpty()) return built
        return buildAnnotatedString {
            append(built)
            for (range in ranges) addStyle(SpanStyle(background = theme.highlightColor), range.first, range.last + 1)
        }
    }

    val baseStyle: TextStyle
        get() = theme.bodyStyle(size = fontSize, weight = weight).copy(color = color)

    private fun spanStyle(style: Style): SpanStyle = SpanStyle(
        fontWeight = if (style.bold) FontWeight.SemiBold else weight,
        fontStyle = if (style.italic) FontStyle.Italic else FontStyle.Normal,
        textDecoration = if (style.strikethrough) TextDecoration.LineThrough else null,
        color = color,
    )

    private fun AnnotatedString.Builder.append(inlines: List<MarkdownInline>, style: Style) {
        for (inline in inlines) {
            when (inline) {
                is MarkdownInline.Text -> withStyle(spanStyle(style)) { append(inline.text) }
                is MarkdownInline.Strong -> append(inline.children, style.copy(bold = true))
                is MarkdownInline.Emphasis -> append(inline.children, style.copy(italic = true))
                is MarkdownInline.Strikethrough -> append(inline.children, style.copy(strikethrough = true))
                is MarkdownInline.Code -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = (fontSize * 0.9).sp,
                        fontWeight = if (style.bold) FontWeight.SemiBold else FontWeight.Normal,
                        color = color,
                        background = theme.elevatedSurfaceColor,
                    ),
                ) { append(inline.code) }
                is MarkdownInline.Link -> {
                    val scheme = inline.url.substringBefore(':', "").lowercase()
                    if (scheme in SAFE_LINK_SCHEMES) {
                        val linkStyle = spanStyle(style).copy(color = theme.accentColor, textDecoration = TextDecoration.Underline)
                        withLink(LinkAnnotation.Url(inline.url, TextLinkStyles(style = linkStyle))) { append(inline.text) }
                    } else {
                        withStyle(spanStyle(style)) { append(inline.text) }
                    }
                }
                is MarkdownInline.InlineMath -> {
                    val renderer = math?.inline
                    if (renderer != null) {
                        append(renderer(inline.latex, theme))
                    } else {
                        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = (fontSize * 0.9).sp, color = theme.secondaryTextColor)) {
                            append(inline.latex)
                        }
                    }
                }
            }
        }
    }

    companion object {
        val SAFE_LINK_SCHEMES: Set<String> = setOf("http", "https", "mailto", "tel")
    }
}

@Composable
private fun renderer(
    highlight: String?,
    size: Double? = null,
    weight: FontWeight = FontWeight.Normal,
    color: Color? = null,
): MarkdownInlineRenderer {
    val theme = LocalChatTheme.current
    val math = LocalCapabilityViewRegistry.current?.mathRenderers
    return MarkdownInlineRenderer(theme, math, highlight, size ?: theme.typography.bodySize, weight, color ?: theme.primaryTextColor)
}

@Composable
private fun InlineText(source: String, renderer: MarkdownInlineRenderer, modifier: Modifier = Modifier, lineSpacing: Double = 0.0) {
    val text = remember(source, renderer.baseStyle, lineSpacing) { renderer.text(source) }
    val style = renderer.baseStyle
    Text(text, style = style.copy(lineHeight = (style.fontSize.value + 4 + lineSpacing).sp), modifier = modifier)
}

@Composable
internal fun MarkdownBlockView(block: MarkdownBlock, highlight: String?) {
    val theme = LocalChatTheme.current
    when (block) {
        is MarkdownBlock.Heading -> {
            val size = when (block.level) {
                1 -> theme.typography.bodySize * 1.4
                2 -> theme.typography.bodySize * 1.25
                3 -> theme.typography.bodySize * 1.1
                else -> theme.typography.bodySize
            }
            InlineText(
                block.text,
                renderer(highlight, size, FontWeight.SemiBold),
                Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp).semantics { heading() },
                lineSpacing = 2.0,
            )
        }
        is MarkdownBlock.Paragraph -> InlineText(block.text, renderer(highlight), lineSpacing = theme.typography.bodyLineSpacing)
        is MarkdownBlock.UnorderedList -> MarkdownList(block.items, highlight) { "•" }
        is MarkdownBlock.OrderedList -> MarkdownList(block.items, highlight) { index -> "${block.start + index}." }
        is MarkdownBlock.Table -> MarkdownTable(block.header, block.alignments, block.rows, highlight)
        is MarkdownBlock.CodeBlock -> CodeBlockView(block.language, block.code)
        is MarkdownBlock.Blockquote -> Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            VerticalRule(Modifier.fillMaxHeight(), theme.separatorColor)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (child in block.blocks) MarkdownBlockView(child, highlight)
            }
        }
        is MarkdownBlock.DisplayMath -> DisplayMathView(block.latex)
        MarkdownBlock.ThematicBreak -> Hairline(Modifier.padding(vertical = 4.dp), theme.separatorColor)
    }
}

@Composable
private fun MarkdownList(items: List<MarkdownListItem>, highlight: String?, marker: (Int) -> String) {
    val theme = LocalChatTheme.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { index, item ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val checked = item.checkbox
                if (checked != null) {
                    Icon(
                        if (checked) OpenChatIcons.CheckboxOn else OpenChatIcons.CheckboxOff,
                        contentDescription = if (checked) "Done" else "Not done",
                        tint = if (checked) theme.accentColor else theme.secondaryTextColor,
                        modifier = Modifier.padding(top = 3.dp).size((theme.typography.bodySize + 2).dp),
                    )
                } else {
                    Text(
                        marker(index),
                        style = theme.bodyStyle.copy(color = theme.secondaryTextColor, textAlign = TextAlign.End),
                        modifier = Modifier.widthIn(min = 14.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val color = if (checked == true) theme.secondaryTextColor else null
                    val itemRenderer = renderer(highlight, color = color)
                    val text = remember(item.text, itemRenderer.baseStyle) { itemRenderer.text(item.text) }
                    val decoration = if (checked == true) TextDecoration.LineThrough else null
                    Text(text, style = itemRenderer.baseStyle.copy(textDecoration = decoration, lineHeight = (theme.typography.bodySize + 4 + theme.typography.bodyLineSpacing).sp))
                    for (child in item.children) MarkdownBlockView(child, highlight)
                }
            }
        }
    }
}

/** Header row, divider, and body rows in a horizontally scrolling grid with per-column alignment. */
@Composable
private fun MarkdownTable(header: List<String>, alignments: List<TableAlignment>, rows: List<List<String>>, highlight: String?) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.cardRadius)
    val headerRenderer = renderer(highlight, theme.typography.bodySize * 0.92, FontWeight.SemiBold)
    val cellRenderer = renderer(highlight, theme.typography.bodySize * 0.92)
    Box(Modifier.fillMaxWidth().clip(shape).background(theme.surfaceColor).border(1.dp, theme.hairlineColor, shape)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(14.dp)) {
            header.forEachIndexed { column, title ->
                val alignment = when (alignments.getOrNull(column)) {
                    TableAlignment.Center -> Alignment.CenterHorizontally
                    TableAlignment.Trailing -> Alignment.End
                    else -> Alignment.Start
                }
                val gap = if (column < header.lastIndex) 20.dp else 0.dp
                Column(Modifier.width(IntrinsicSize.Max), horizontalAlignment = alignment) {
                    Text(headerRenderer.text(title), style = headerRenderer.baseStyle, softWrap = false, modifier = Modifier.padding(end = gap))
                    Hairline(Modifier.padding(vertical = 10.dp), theme.separatorColor)
                    rows.forEachIndexed { rowIndex, row ->
                        Text(
                            cellRenderer.text(row.getOrElse(column) { "" }),
                            style = cellRenderer.baseStyle,
                            softWrap = false,
                            modifier = Modifier.padding(end = gap, bottom = if (rowIndex < rows.lastIndex) 10.dp else 0.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Display math via the registered renderer, or a monospace fallback that scrolls horizontally. */
@Composable
private fun DisplayMathView(latex: String) {
    val theme = LocalChatTheme.current
    val display = LocalCapabilityViewRegistry.current?.mathRenderers?.display
    if (display != null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { display(latex, theme) }
    } else {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(theme.chipRadius))
                .background(theme.surfaceColor)
                .semantics { contentDescription = "Math: $latex" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                latex,
                style = theme.codeStyle.copy(color = theme.secondaryTextColor),
                softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/** Tier 1 code block: language label, syntax colors, horizontal scroll, and one-tap Copy. */
@Composable
public fun CodeBlockView(language: String?, code: String, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var didCopy by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.codeBlockRadius)
    val label = language?.trim()?.lowercase()?.ifEmpty { null } ?: "Code"
    val highlighted = remember(code, language, theme) {
        val palette = theme.syntaxPalette
        buildAnnotatedString {
            for (token in SyntaxHighlighter.tokenize(code, SyntaxHighlighter.Language.fromLabel(language))) {
                val italic = token.kind == SyntaxTokenKind.Comment
                withStyle(SpanStyle(color = palette.color(token.kind), fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)) {
                    append(token.text)
                }
            }
        }
    }
    Column(modifier.fillMaxWidth().clip(shape).background(theme.codeBackgroundColor).border(1.dp, theme.hairlineColor, shape)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = theme.captionStyle, modifier = Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(6.dp)).button(if (didCopy) "Copied code" else "Copy code") {
                    OpenChatClipboard.copy(context, code)
                    didCopy = true
                    scope.launch {
                        delay(1_600)
                        didCopy = false
                    }
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(if (didCopy) OpenChatIcons.Check else OpenChatIcons.Copy, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(14.dp))
                Text(if (didCopy) "Copied" else "Copy", style = theme.captionStyle)
            }
        }
        Hairline()
        Text(
            highlighted,
            style = theme.codeStyle.copy(color = theme.mutedTextColor),
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),
        )
    }
}
