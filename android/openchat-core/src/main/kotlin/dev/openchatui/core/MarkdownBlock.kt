package dev.openchatui.core

import dev.openchatui.core.CharacterClasses.trimSpaces

public enum class TableAlignment {
    None,
    Leading,
    Center,
    Trailing,
}

public data class MarkdownListItem(
    val text: String,
    /** `null` for plain items, `true` or `false` for task list items. */
    val checkbox: Boolean? = null,
    val children: List<MarkdownBlock> = emptyList(),
)

/** Block-level Markdown AST rendered by the Tier 1 text renderers. */
public sealed interface MarkdownBlock {
    public data class Heading(val level: Int, val text: String) : MarkdownBlock
    public data class Paragraph(val text: String) : MarkdownBlock
    public data class UnorderedList(val items: List<MarkdownListItem>) : MarkdownBlock
    public data class OrderedList(val start: Int, val items: List<MarkdownListItem>) : MarkdownBlock

    /** Rows are normalized to the header's column count. */
    public data class Table(
        val header: List<String>,
        val alignments: List<TableAlignment>,
        val rows: List<List<String>>,
    ) : MarkdownBlock

    public data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
    public data class Blockquote(val blocks: List<MarkdownBlock>) : MarkdownBlock
    public data class DisplayMath(val latex: String) : MarkdownBlock
    public data object ThematicBreak : MarkdownBlock
}

/** Turns streamed or complete message text into blocks. */
public fun interface InlineBlockParser {
    public fun parse(text: String): List<MarkdownBlock>
}

/**
 * Default Markdown parser covering the GitHub-flavored subset models produce,
 * plus `$$...$$` and `\[...\]` display math.
 *
 * Partial input is expected while streaming: an unclosed fence or math block runs to the end.
 */
public class MarkdownBlockParser(
    /** Nesting deeper than this (quotes, lists) is flattened into text. */
    public val maxDepth: Int = 12,
) : InlineBlockParser {
    override fun parse(text: String): List<MarkdownBlock> {
        val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
        return parseLines(normalized.split("\n"), depth = 0)
    }

    // Blocks

    private fun parseLines(lines: List<String>, depth: Int): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        val paragraph = mutableListOf<String>()
        var index = 0

        fun flushParagraph() {
            val text = paragraph.joinToString("\n") { trimSpaces(it) }
            if (text.isNotEmpty()) blocks.add(MarkdownBlock.Paragraph(text))
            paragraph.clear()
        }

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = trimSpaces(line)

            if (trimmed.isEmpty()) {
                flushParagraph()
                index += 1
                continue
            }

            val fence = fenceOpening(line)
            if (fence != null) {
                flushParagraph()
                val codeLines = mutableListOf<String>()
                index += 1
                while (index < lines.size) {
                    val candidate = lines[index]
                    if (isFenceClosing(candidate, fence.marker, fence.length)) {
                        index += 1
                        break
                    }
                    codeLines.add(removeIndent(candidate, fence.indent))
                    index += 1
                }
                blocks.add(MarkdownBlock.CodeBlock(fence.language, codeLines.joinToString("\n")))
                continue
            }

            val math = displayMathOpening(trimmed)
            if (math != null) {
                flushParagraph()
                if (math.singleLine != null) {
                    if (math.singleLine.isNotEmpty()) blocks.add(MarkdownBlock.DisplayMath(math.singleLine))
                    index += 1
                    continue
                }
                val mathLines = mutableListOf<String>()
                if (math.remainder.isNotEmpty()) mathLines.add(math.remainder)
                index += 1
                while (index < lines.size) {
                    val candidate = trimSpaces(lines[index])
                    index += 1
                    if (candidate.endsWith(math.closer)) {
                        val content = trimSpaces(candidate.dropLast(math.closer.length))
                        if (content.isNotEmpty()) mathLines.add(content)
                        break
                    }
                    mathLines.add(candidate)
                }
                blocks.add(MarkdownBlock.DisplayMath(mathLines.joinToString("\n")))
                continue
            }

            val heading = heading(trimmed)
            if (heading != null) {
                flushParagraph()
                blocks.add(heading)
                index += 1
                continue
            }

            if (isThematicBreak(trimmed)) {
                flushParagraph()
                blocks.add(MarkdownBlock.ThematicBreak)
                index += 1
                continue
            }

            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoted = mutableListOf<String>()
                while (index < lines.size) {
                    val candidate = trimSpaces(lines[index])
                    if (!candidate.startsWith(">")) break
                    var content = candidate.substring(1)
                    if (content.startsWith(" ")) content = content.substring(1)
                    quoted.add(content)
                    index += 1
                }
                if (depth >= maxDepth) {
                    blocks.add(MarkdownBlock.Paragraph(quoted.joinToString("\n")))
                } else {
                    blocks.add(MarkdownBlock.Blockquote(parseLines(quoted, depth + 1)))
                }
                continue
            }

            if (index + 1 < lines.size) {
                val alignments = tableAlignments(lines[index + 1])
                if (alignments != null) {
                    val header = tableCells(line)
                    if (header.size == alignments.size && line.contains("|")) {
                        flushParagraph()
                        val rows = mutableListOf<List<String>>()
                        index += 2
                        while (index < lines.size) {
                            val candidate = lines[index]
                            if (!candidate.contains("|") || trimSpaces(candidate).isEmpty()) break
                            var cells = tableCells(candidate)
                            if (cells.size > header.size) cells = cells.take(header.size)
                            if (cells.size < header.size) cells = cells + List(header.size - cells.size) { "" }
                            rows.add(cells)
                            index += 1
                        }
                        blocks.add(MarkdownBlock.Table(header, alignments, rows))
                        continue
                    }
                }
            }

            val marker = listMarker(line)
            if (marker != null) {
                flushParagraph()
                val (block, next) = parseList(lines, index, marker, depth)
                blocks.add(block)
                index = next
                continue
            }

            paragraph.add(line)
            index += 1
        }
        flushParagraph()
        return blocks
    }

    private fun parseList(lines: List<String>, start: Int, first: ListMarker, depth: Int): Pair<MarkdownBlock, Int> {
        val items = mutableListOf<MarkdownListItem>()
        val currentText = mutableListOf<String>()
        val childLines = mutableListOf<String>()
        var index = start

        fun flushItem() {
            if (currentText.isEmpty() && childLines.isEmpty()) return
            var text = currentText.joinToString(" ")
            var checkbox: Boolean? = null
            if (text.startsWith("[ ] ") || text == "[ ]") {
                checkbox = false
                text = trimSpaces(text.substring(3))
            } else if (text.startsWith("[x] ") || text.startsWith("[X] ") || text == "[x]" || text == "[X]") {
                checkbox = true
                text = trimSpaces(text.substring(3))
            }
            var children = emptyList<MarkdownBlock>()
            if (childLines.isNotEmpty()) {
                val minIndent = childLines.filter { trimSpaces(it).isNotEmpty() }.minOfOrNull(::indentWidth) ?: 0
                val dedented = childLines.map { removeIndent(it, minIndent) }
                if (depth >= maxDepth) {
                    val flat = dedented.map(::trimSpaces).filter { it.isNotEmpty() }.joinToString(" ")
                    if (flat.isNotEmpty()) text += " $flat"
                } else {
                    children = parseLines(dedented, depth + 1)
                }
            }
            items.add(MarkdownListItem(text, checkbox, children))
            currentText.clear()
            childLines.clear()
        }

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = trimSpaces(line)
            val indent = indentWidth(line)

            if (trimmed.isEmpty()) {
                // A blank line continues the list only if the next content line belongs to it.
                var lookahead = index + 1
                while (lookahead < lines.size && trimSpaces(lines[lookahead]).isEmpty()) lookahead += 1
                if (lookahead >= lines.size) break
                val next = lines[lookahead]
                val nextIndent = indentWidth(next)
                if (nextIndent > first.indent) {
                    childLines.add("")
                    index += 1
                    continue
                }
                val nextMarker = listMarker(next)
                if (nextMarker != null && nextMarker.ordered == first.ordered && nextIndent == first.indent) {
                    index += 1
                    continue
                }
                break
            }

            val marker = listMarker(line)
            if (marker != null && indent <= first.indent + 1 && indent + 1 >= first.indent) {
                if (marker.ordered != first.ordered) break
                flushItem()
                currentText.add(marker.content)
                index += 1
                continue
            }

            if (indent > first.indent) {
                childLines.add(line)
                index += 1
                continue
            }

            // Lazy continuation of the current item's text.
            if (childLines.isEmpty() && currentText.isNotEmpty() && !startsBlock(trimmed)) {
                currentText.add(trimmed)
                index += 1
                continue
            }
            break
        }
        flushItem()
        val block = if (first.ordered) MarkdownBlock.OrderedList(first.start, items) else MarkdownBlock.UnorderedList(items)
        return block to index
    }

    // Line classification

    private class Fence(val marker: Char, val length: Int, val indent: Int, val language: String?)

    private class ListMarker(val ordered: Boolean, val start: Int, val indent: Int, val content: String)

    private class MathOpening(val closer: String, val singleLine: String?, val remainder: String)

    private companion object {
        fun indentWidth(line: String): Int {
            var width = 0
            for (character in line) {
                when (character) {
                    ' ' -> width += 1
                    '\t' -> width += 4
                    else -> return width
                }
            }
            return width
        }

        fun removeIndent(line: String, count: Int): String {
            var removed = 0
            var index = 0
            while (index < line.length && removed < count) {
                when (line[index]) {
                    ' ' -> removed += 1
                    '\t' -> removed += 4
                    else -> return line.substring(index)
                }
                index += 1
            }
            return line.substring(index)
        }

        fun fenceOpening(line: String): Fence? {
            val indent = indentWidth(line)
            if (indent >= 4) return null
            val trimmed = trimSpaces(line)
            val marker = trimmed.firstOrNull() ?: return null
            if (marker != '`' && marker != '~') return null
            val length = trimmed.takeWhile { it == marker }.length
            if (length < 3) return null
            val info = trimSpaces(trimmed.substring(length))
            if (marker == '`' && info.contains('`')) return null
            val language = info.split(' ').firstOrNull()?.takeIf { it.isNotEmpty() }
            return Fence(marker, length, indent, language)
        }

        fun isFenceClosing(line: String, marker: Char, length: Int): Boolean {
            if (indentWidth(line) >= 4) return false
            val trimmed = trimSpaces(line)
            return trimmed.length >= length && trimmed.all { it == marker }
        }

        fun displayMathOpening(trimmed: String): MathOpening? {
            for ((opener, closer) in listOf("$$" to "$$", "\\[" to "\\]")) {
                if (!trimmed.startsWith(opener)) continue
                val rest = trimmed.substring(opener.length)
                if (rest.endsWith(closer) && rest.length >= closer.length) {
                    val content = trimSpaces(rest.dropLast(closer.length))
                    if (content.isNotEmpty()) return MathOpening(closer, content, "")
                    // "$$$$" or "\[\]": empty math, nothing to render.
                    if (rest.length == closer.length) return MathOpening(closer, "", "")
                }
                // Closer mid-line means inline math inside a paragraph, not a block.
                if (rest.contains(closer)) return null
                return MathOpening(closer, null, trimSpaces(rest))
            }
            return null
        }

        fun heading(trimmed: String): MarkdownBlock.Heading? {
            val hashes = trimmed.takeWhile { it == '#' }.length
            if (hashes !in 1..6) return null
            val rest = trimmed.substring(hashes)
            if (rest.isNotEmpty() && rest[0] != ' ' && rest[0] != '\t') return null
            var text = trimSpaces(rest)
            // Strip an optional closing sequence of hashes.
            val trailing = text.takeLastWhile { it == '#' }.length
            if (trailing > 0) {
                val candidate = text.dropLast(trailing)
                if (candidate.isEmpty() || candidate.last() == ' ') text = trimSpaces(candidate)
            }
            return MarkdownBlock.Heading(hashes, text)
        }

        fun isThematicBreak(trimmed: String): Boolean {
            val compact = trimmed.filter { it != ' ' && it != '\t' }
            if (compact.length < 3) return false
            val first = compact[0]
            if (first != '-' && first != '*' && first != '_') return false
            return compact.all { it == first }
        }

        fun listMarker(line: String): ListMarker? {
            val indent = indentWidth(line)
            val trimmed = line.trimStart { it == ' ' || it == '\t' }
            val first = trimmed.firstOrNull() ?: return null
            if (first == '-' || first == '*' || first == '+') {
                val rest = trimmed.substring(1)
                if (!rest.startsWith(' ') && !rest.startsWith('\t')) return null
                return ListMarker(false, 1, indent, trimSpaces(rest))
            }
            val digits = trimmed.takeWhile { it in '0'..'9' }
            if (digits.length !in 1..9) return null
            val afterDigits = trimmed.substring(digits.length)
            val delimiter = afterDigits.firstOrNull() ?: return null
            if (delimiter != '.' && delimiter != ')') return null
            val rest = afterDigits.substring(1)
            if (!rest.startsWith(' ') && !rest.startsWith('\t')) return null
            return ListMarker(true, digits.toIntOrNull() ?: 1, indent, trimSpaces(rest))
        }

        fun startsBlock(trimmed: String): Boolean =
            trimmed.startsWith("#") || trimmed.startsWith(">") || trimmed.startsWith("```") || trimmed.startsWith("~~~") ||
                trimmed.startsWith("$$") || trimmed.startsWith("\\[") || isThematicBreak(trimmed)

        fun tableAlignments(line: String): List<TableAlignment>? {
            if (!line.contains("-")) return null
            val cells = tableCells(line)
            if (cells.isEmpty()) return null
            val alignments = mutableListOf<TableAlignment>()
            for (cell in cells) {
                val leading = cell.startsWith(":")
                val trailing = cell.endsWith(":") && cell.length > 1
                val dashes = cell.trimStart(':').trimEnd(':')
                if (dashes.isEmpty() || !dashes.all { it == '-' }) return null
                alignments.add(
                    when {
                        leading && trailing -> TableAlignment.Center
                        leading -> TableAlignment.Leading
                        trailing -> TableAlignment.Trailing
                        else -> TableAlignment.None
                    },
                )
            }
            // A lone "---" is a thematic break, not a one-column table.
            if (cells.size == 1 && !line.contains("|")) return null
            return alignments
        }

        /** Splits a table row on unescaped pipes, dropping the optional outer pipes. */
        fun tableCells(line: String): List<String> {
            val cells = mutableListOf<String>()
            val current = StringBuilder()
            var escaped = false
            val trimmedLine = trimSpaces(line)
            for (character in trimmedLine) {
                if (escaped) {
                    if (character != '|') current.append('\\')
                    current.append(character)
                    escaped = false
                } else if (character == '\\') {
                    escaped = true
                } else if (character == '|') {
                    cells.add(current.toString())
                    current.setLength(0)
                } else {
                    current.append(character)
                }
            }
            if (escaped) current.append('\\')
            cells.add(current.toString())
            if (trimmedLine.startsWith("|") && cells.isNotEmpty() && trimSpaces(cells.first()).isEmpty()) {
                cells.removeAt(0)
            }
            if (trimmedLine.endsWith("|") && !trimmedLine.endsWith("\\|") && cells.isNotEmpty() && trimSpaces(cells.last()).isEmpty()) {
                cells.removeAt(cells.size - 1)
            }
            return cells.map(::trimSpaces)
        }
    }
}
