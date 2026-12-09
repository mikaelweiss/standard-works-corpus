package dev.openchatui.core

import dev.openchatui.core.CharacterClasses.isLetter
import dev.openchatui.core.CharacterClasses.isNumber
import dev.openchatui.core.CharacterClasses.isPunctuation
import dev.openchatui.core.CharacterClasses.isSymbol
import dev.openchatui.core.CharacterClasses.isWhitespace
import dev.openchatui.core.CharacterClasses.trimSpaces

/** Inline Markdown tokens inside a paragraph, heading, list item, or table cell. */
public sealed interface MarkdownInline {
    public data class Text(val text: String) : MarkdownInline
    public data class Strong(val children: List<MarkdownInline>) : MarkdownInline
    public data class Emphasis(val children: List<MarkdownInline>) : MarkdownInline
    public data class Strikethrough(val children: List<MarkdownInline>) : MarkdownInline
    public data class Code(val code: String) : MarkdownInline
    public data class Link(val text: String, val url: String) : MarkdownInline
    public data class InlineMath(val latex: String) : MarkdownInline
}

/**
 * Tokenizes inline Markdown. Unmatched delimiters stay literal text.
 *
 * Searches for closers are cached per delimiter, so hostile input such as long runs of `*`
 * or `$` stays close to linear instead of quadratic. Text is scanned by Unicode code point.
 */
public class MarkdownInlineParser(public val maxDepth: Int = 8) {
    public fun parse(text: String): List<MarkdownInline> = parse(text.codePointArray(), depth = 0)

    public companion object {
        /** The text with all formatting removed, for search and outlines. */
        public fun plainText(inlines: List<MarkdownInline>): String = inlines.joinToString("") { inline ->
            when (inline) {
                is MarkdownInline.Text -> inline.text
                is MarkdownInline.Code -> inline.code
                is MarkdownInline.InlineMath -> inline.latex
                is MarkdownInline.Strong -> plainText(inline.children)
                is MarkdownInline.Emphasis -> plainText(inline.children)
                is MarkdownInline.Strikethrough -> plainText(inline.children)
                is MarkdownInline.Link -> inline.text
            }
        }

        private const val BACKSLASH = '\\'.code
        private const val BACKTICK = '`'.code
        private const val DOLLAR = '$'.code

        private fun delimiter(chars: IntArray, index: Int): String? {
            val next = if (index + 1 < chars.size) chars[index + 1] else -1
            return when (chars[index]) {
                '*'.code -> if (next == '*'.code) "**" else "*"
                '_'.code -> if (next == '_'.code) "__" else "_"
                '~'.code -> if (next == '~'.code) "~~" else null
                else -> null
            }
        }
    }

    private fun parse(chars: IntArray, depth: Int): List<MarkdownInline> {
        val result = mutableListOf<MarkdownInline>()
        val buffer = StringBuilder()
        var index = 0
        val failedClosers = mutableSetOf<String>()

        fun flush() {
            if (buffer.isEmpty()) return
            val previous = result.lastOrNull()
            if (previous is MarkdownInline.Text) {
                result[result.size - 1] = MarkdownInline.Text(previous.text + buffer)
            } else {
                result.add(MarkdownInline.Text(buffer.toString()))
            }
            buffer.setLength(0)
        }

        fun emit(inline: MarkdownInline) {
            flush()
            result.add(inline)
        }

        fun matches(pattern: IntArray, position: Int): Boolean {
            if (position < 0 || position + pattern.size > chars.size) return false
            for (offset in pattern.indices) {
                if (chars[position + offset] != pattern[offset]) return false
            }
            return true
        }

        /** First unescaped occurrence of [pattern] at or after [start]. */
        fun find(pattern: IntArray, start: Int, key: String): Int? {
            if (key in failedClosers) return null
            var position = start
            val skipsEscapes = pattern[0] != BACKSLASH
            while (position + pattern.size <= chars.size) {
                if (skipsEscapes && chars[position] == BACKSLASH) {
                    position += 2
                    continue
                }
                if (matches(pattern, position)) return position
                position += 1
            }
            failedClosers.add(key)
            return null
        }

        while (index < chars.size) {
            val character = chars[index]

            // Inline math with \( ... \)
            if (character == BACKSLASH && matches(intArrayOf(BACKSLASH, '('.code), index)) {
                val close = find(intArrayOf(BACKSLASH, ')'.code), index + 2, "\\)")
                if (close != null) {
                    emit(MarkdownInline.InlineMath(trimSpaces(chars.asString(index + 2, close))))
                    index = close + 2
                    continue
                }
            }

            if (character == BACKSLASH && index + 1 < chars.size && (isPunctuation(chars[index + 1]) || isSymbol(chars[index + 1]))) {
                buffer.appendCodePoint(chars[index + 1])
                index += 2
                continue
            }

            if (character == BACKTICK) {
                var run = 0
                while (index + run < chars.size && chars[index + run] == BACKTICK) run += 1
                val fence = IntArray(run) { BACKTICK }
                var search = index + run
                var closing: Int? = null
                val key = "`$run"
                if (key !in failedClosers) {
                    while (search + run <= chars.size) {
                        if (matches(fence, search)) {
                            val afterIsTick = search + run < chars.size && chars[search + run] == BACKTICK
                            if (!afterIsTick) {
                                closing = search
                                break
                            }
                            while (search < chars.size && chars[search] == BACKTICK) search += 1
                            continue
                        }
                        search += 1
                    }
                    if (closing == null) failedClosers.add(key)
                }
                if (closing != null) {
                    var code = chars.asString(index + run, closing)
                    if (code.length >= 2 && code.startsWith(" ") && code.endsWith(" ") && code.any { it != ' ' }) {
                        code = code.substring(1, code.length - 1)
                    }
                    emit(MarkdownInline.Code(code))
                    index = closing + run
                } else {
                    repeat(run) { buffer.append('`') }
                    index += run
                }
                continue
            }

            if (character == DOLLAR) {
                val math = parseDollarMath(chars, index, failedClosers)
                if (math != null) {
                    emit(MarkdownInline.InlineMath(math.first))
                    index = math.second
                    continue
                }
                buffer.append('$')
                index += 1
                continue
            }

            if (character == '['.code) {
                val link = parseLink(chars, index)
                if (link != null) {
                    emit(MarkdownInline.Link(link.first, link.second))
                    index = link.third
                    continue
                }
            }

            val delimiter = if (depth < maxDepth) delimiter(chars, index) else null
            if (delimiter != null) {
                val width = delimiter.length
                val canOpen = index + width < chars.size && !isWhitespace(chars[index + width])
                val intraword = delimiter[0] == '_' && index > 0 && (isLetter(chars[index - 1]) || isNumber(chars[index - 1]))
                if (canOpen && !intraword) {
                    val pattern = delimiter.codePointArray()
                    var search = index + width
                    var closing: Int? = null
                    while (true) {
                        val found = find(pattern, search, delimiter) ?: break
                        val beforeIsSpace = isWhitespace(chars[found - 1])
                        // A single delimiter must not be part of a double one, e.g. "*" inside "**".
                        val partOfLonger = width == 1 && found + 1 < chars.size && chars[found + 1] == pattern[0]
                        if (!beforeIsSpace && found > index + width && !partOfLonger) {
                            closing = found
                            break
                        }
                        search = found + if (partOfLonger) 2 else 1
                    }
                    if (closing != null) {
                        val inner = parse(chars.copyOfRange(index + width, closing), depth + 1)
                        emit(
                            when (delimiter) {
                                "**", "__" -> MarkdownInline.Strong(inner)
                                "~~" -> MarkdownInline.Strikethrough(inner)
                                else -> MarkdownInline.Emphasis(inner)
                            },
                        )
                        index = closing + width
                        continue
                    }
                }
                buffer.append(delimiter)
                index += width
                continue
            }

            buffer.appendCodePoint(character)
            index += 1
        }
        flush()
        return result
    }

    /**
     * `$...$` or `$$...$$`. Currency such as "$5 and $10" is left alone: the opener must be followed
     * by a non-space, the closer preceded by a non-space, and the closer not followed by a digit.
     */
    private fun parseDollarMath(chars: IntArray, index: Int, failedClosers: MutableSet<String>): Pair<String, Int>? {
        val isDouble = index + 1 < chars.size && chars[index + 1] == DOLLAR
        val width = if (isDouble) 2 else 1
        val contentStart = index + width
        if (contentStart >= chars.size || isWhitespace(chars[contentStart]) || chars[contentStart] == DOLLAR) return null
        val key = if (isDouble) "$$" else "$"
        if (key in failedClosers) return null
        var position = contentStart + 1
        while (position + width <= chars.size) {
            if (chars[position] == BACKSLASH) {
                position += 2
                continue
            }
            val isCloser = if (isDouble) {
                chars[position] == DOLLAR && chars[position + 1] == DOLLAR
            } else {
                chars[position] == DOLLAR && !(position + 1 < chars.size && chars[position + 1] == DOLLAR)
            }
            if (isCloser) {
                val afterIndex = position + width
                val followedByDigit = afterIndex < chars.size && isNumber(chars[afterIndex])
                if (!isWhitespace(chars[position - 1]) && !followedByDigit) {
                    return chars.asString(contentStart, position) to afterIndex
                }
            }
            position += 1
        }
        failedClosers.add(key)
        return null
    }

    private fun parseLink(chars: IntArray, index: Int): Triple<String, String, Int>? {
        var position = index + 1
        var nesting = 0
        while (position < chars.size) {
            val character = chars[position]
            if (character == BACKSLASH) {
                position += 2
                continue
            }
            if (character == '['.code) nesting += 1
            if (character == ']'.code) {
                if (nesting == 0) break
                nesting -= 1
            }
            if (character == '\n'.code) return null
            position += 1
        }
        if (position + 1 >= chars.size || chars[position] != ']'.code || chars[position + 1] != '('.code) return null
        val label = chars.asString(index + 1, position)
        var end = position + 2
        while (end < chars.size && chars[end] != ')'.code) {
            if (isWhitespace(chars[end])) return null
            end += 1
        }
        if (end >= chars.size) return null
        val url = chars.asString(position + 2, end)
        if (url.isEmpty()) return null
        return Triple(label, url, end + 1)
    }
}
