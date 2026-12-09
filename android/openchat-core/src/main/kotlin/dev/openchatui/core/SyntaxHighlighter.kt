package dev.openchatui.core

import dev.openchatui.core.CharacterClasses.isHexDigit
import dev.openchatui.core.CharacterClasses.isLetter
import dev.openchatui.core.CharacterClasses.isNumber
import dev.openchatui.core.CharacterClasses.isWhitespace

public enum class SyntaxTokenKind {
    Plain,
    Keyword,
    String,
    Comment,
    Type,
    Number,
}

public data class SyntaxToken(val kind: SyntaxTokenKind, val text: String)

/**
 * A small single-pass highlighter for the languages models write most. It never fails:
 * unknown languages and malformed code come back as plain or partially colored text, and the
 * concatenated token text always equals the input.
 *
 * On iOS this lives in the UI layer; here it is pure logic in core so every renderer shares it.
 */
public object SyntaxHighlighter {
    public enum class Language(public val rawValue: String) {
        Swift("swift"),
        Json("json"),
        Python("python"),
        JavaScript("javascript"),
        Bash("bash"),
        Plain("plain");

        internal val keywords: Set<String>
            get() = when (this) {
                Swift -> SWIFT_KEYWORDS
                Json -> setOf("true", "false", "null")
                Python -> PYTHON_KEYWORDS
                JavaScript -> JAVASCRIPT_KEYWORDS
                Bash -> BASH_KEYWORDS
                Plain -> emptySet()
            }

        internal val lineComment: kotlin.String?
            get() = when (this) {
                Swift, JavaScript -> "//"
                Python, Bash -> "#"
                Json, Plain -> null
            }

        internal val hasBlockComments: Boolean
            get() = this == Swift || this == JavaScript

        internal val stringDelimiters: Set<Int>
            get() = when (this) {
                Swift, Json -> setOf('"'.code)
                Python, Bash -> setOf('"'.code, '\''.code)
                JavaScript -> setOf('"'.code, '\''.code, '`'.code)
                Plain -> emptySet()
            }

        internal val capitalizedIdentifiersAreTypes: Boolean
            get() = this == Swift || this == JavaScript || this == Python

        public companion object {
            /** Maps a fence label such as `ts`, `sh`, or `py` to a language. */
            public fun fromLabel(label: kotlin.String?): Language = when (label?.lowercase()?.trim()) {
                "swift" -> Swift
                "json", "jsonc", "json5" -> Json
                "python", "py", "python3" -> Python
                "javascript", "js", "jsx", "typescript", "ts", "tsx", "mjs", "cjs" -> JavaScript
                "bash", "sh", "shell", "zsh", "console", "shellscript" -> Bash
                else -> Plain
            }
        }
    }

    public fun tokenize(code: String, language: Language): List<SyntaxToken> {
        if (language == Language.Plain) return if (code.isEmpty()) emptyList() else listOf(SyntaxToken(SyntaxTokenKind.Plain, code))
        val chars = code.codePointArray()
        val tokens = mutableListOf<SyntaxToken>()
        val plain = StringBuilder()
        var index = 0
        val keywords = language.keywords

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                tokens.add(SyntaxToken(SyntaxTokenKind.Plain, plain.toString()))
                plain.setLength(0)
            }
        }

        fun emit(kind: SyntaxTokenKind, start: Int, end: Int) {
            flushPlain()
            tokens.add(SyntaxToken(kind, chars.asString(start, end)))
        }

        fun matches(text: String, position: Int): Boolean {
            val needle = text.codePointArray()
            if (position + needle.size > chars.size) return false
            for (offset in needle.indices) {
                if (chars[position + offset] != needle[offset]) return false
            }
            return true
        }

        fun isIdentifierStart(character: Int): Boolean =
            isLetter(character) || character == '_'.code || (language == Language.JavaScript && character == '$'.code)

        fun isIdentifierBody(character: Int): Boolean = isIdentifierStart(character) || isNumber(character)

        while (index < chars.size) {
            val character = chars[index]
            val previous: Int? = if (index > 0) chars[index - 1] else null

            // Line comments. In bash, `#` only starts a comment at a word boundary.
            val marker = language.lineComment
            if (marker != null && matches(marker, index) &&
                (language != Language.Bash || previous == null || isWhitespace(previous))
            ) {
                var end = index
                while (end < chars.size && chars[end] != '\n'.code) end += 1
                emit(SyntaxTokenKind.Comment, index, end)
                index = end
                continue
            }

            if (language.hasBlockComments && matches("/*", index)) {
                var end = index + 2
                while (end < chars.size && !matches("*/", end)) end += 1
                end = minOf(end + 2, chars.size)
                emit(SyntaxTokenKind.Comment, index, end)
                index = end
                continue
            }

            // Triple-quoted strings in Swift and Python.
            if ((language == Language.Swift || language == Language.Python) && matches("\"\"\"", index)) {
                var end = index + 3
                while (end < chars.size && !matches("\"\"\"", end)) end += 1
                end = minOf(end + 3, chars.size)
                emit(SyntaxTokenKind.String, index, end)
                index = end
                continue
            }

            if (character in language.stringDelimiters) {
                var end = index + 1
                while (end < chars.size) {
                    val current = chars[end]
                    if (current == '\\'.code) {
                        end += 2
                        continue
                    }
                    if (current == character) {
                        end += 1
                        break
                    }
                    // Unterminated single-line strings stop at the line end.
                    if (current == '\n'.code && character != '`'.code) break
                    end += 1
                }
                end = minOf(end, chars.size)
                emit(SyntaxTokenKind.String, index, end)
                index = end
                continue
            }

            if (isNumber(character) && (previous == null || !isIdentifierBody(previous))) {
                var end = index + 1
                while (end < chars.size) {
                    val current = chars[end]
                    if (!(isHexDigit(current) || current == '.'.code || current == '_'.code || current == 'x'.code || current == 'X'.code)) break
                    // A dot followed by a non-digit is a member access, not a decimal point.
                    if (current == '.'.code && (end + 1 >= chars.size || !isNumber(chars[end + 1]))) break
                    end += 1
                }
                emit(SyntaxTokenKind.Number, index, end)
                index = end
                continue
            }

            if (language == Language.Swift && character == '@'.code && index + 1 < chars.size && isIdentifierStart(chars[index + 1])) {
                var end = index + 1
                while (end < chars.size && isIdentifierBody(chars[end])) end += 1
                emit(SyntaxTokenKind.Keyword, index, end)
                index = end
                continue
            }

            if (language == Language.Bash && character == '$'.code && index + 1 < chars.size &&
                (isIdentifierStart(chars[index + 1]) || chars[index + 1] == '{'.code)
            ) {
                var end = index + 1
                while (end < chars.size && (isIdentifierBody(chars[end]) || chars[end] == '{'.code || chars[end] == '}'.code)) end += 1
                emit(SyntaxTokenKind.Type, index, end)
                index = end
                continue
            }

            if (isIdentifierStart(character) && (previous == null || !isIdentifierBody(previous))) {
                var end = index + 1
                while (end < chars.size && isIdentifierBody(chars[end])) end += 1
                val word = chars.asString(index, end)
                if (word in keywords) {
                    emit(SyntaxTokenKind.Keyword, index, end)
                } else if (language.capitalizedIdentifiersAreTypes && Character.isUpperCase(word.codePointAt(0))) {
                    emit(SyntaxTokenKind.Type, index, end)
                } else {
                    plain.append(word)
                }
                index = end
                continue
            }

            plain.appendCodePoint(character)
            index += 1
        }
        flushPlain()
        return tokens
    }

    private val SWIFT_KEYWORDS = setOf(
        "actor", "any", "as", "associatedtype", "async", "await", "break", "case", "catch", "class", "continue",
        "default", "defer", "do", "else", "enum", "extension", "fallthrough", "false", "fileprivate", "final",
        "for", "func", "guard", "if", "import", "in", "init", "inout", "internal", "is", "let", "mutating",
        "nil", "nonisolated", "open", "operator", "override", "private", "protocol", "public", "repeat",
        "rethrows", "return", "self", "Self", "some", "static", "struct", "subscript", "super", "switch",
        "throw", "throws", "true", "try", "typealias", "var", "where", "while", "weak", "lazy", "convenience",
    )

    private val PYTHON_KEYWORDS = setOf(
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else",
        "except", "False", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "None",
        "nonlocal", "not", "or", "pass", "raise", "return", "self", "True", "try", "while", "with", "yield",
    )

    private val JAVASCRIPT_KEYWORDS = setOf(
        "async", "await", "break", "case", "catch", "class", "const", "continue", "default", "delete", "do",
        "else", "export", "extends", "false", "finally", "for", "from", "function", "if", "import", "in",
        "instanceof", "interface", "let", "new", "null", "of", "return", "static", "super", "switch", "this",
        "throw", "true", "try", "type", "typeof", "undefined", "var", "void", "while", "yield",
    )

    private val BASH_KEYWORDS = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done", "case", "esac", "in", "function",
        "return", "export", "local", "echo", "cd", "sudo", "exit", "set", "unset", "source",
    )
}
