package dev.openchatui.core

import dev.openchatui.core.SyntaxHighlighter.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@DisplayName("SyntaxHighlighter")
class SyntaxHighlighterTest {
    private fun kinds(code: String, language: Language): Map<SyntaxTokenKind, List<String>> =
        SyntaxHighlighter.tokenize(code, language).groupBy({ it.kind }, { it.text })

    @ParameterizedTest
    @ValueSource(
        strings = [
            "func f() { let s = \"a // b\"; return 1.5 } // done",
            "\"unterminated string\nlet x = 1",
            "/* never closed",
            "\"\"\"\nmulti\n\"\"\"",
            "echo \$HOME # comment\nfoo#notcomment",
            "{\"a\": [1, true, null]}",
            "",
            "emoji \uD83E\uDDEA and ünïcödé",
            "\"trailing escape \\",
        ],
    )
    @DisplayName("Token text always reassembles to the original input")
    fun roundTrips(code: String) {
        for (language in Language.entries) {
            val joined = SyntaxHighlighter.tokenize(code, language).joinToString("") { it.text }
            assertEquals(code, joined, "language $language")
        }
    }

    @Test
    @DisplayName("Swift keywords, types, strings, numbers, comments, and attributes are classified")
    fun swiftClassification() {
        val result = kinds("@MainActor func load(count: Int) -> String { return \"x\" + 42 } // note", Language.Swift)
        assertEquals(listOf("@MainActor", "func", "return"), result[SyntaxTokenKind.Keyword])
        assertEquals(listOf("Int", "String"), result[SyntaxTokenKind.Type])
        assertEquals(listOf("\"x\""), result[SyntaxTokenKind.String])
        assertEquals(listOf("42"), result[SyntaxTokenKind.Number])
        assertEquals(listOf("// note"), result[SyntaxTokenKind.Comment])
    }

    @Test
    @DisplayName("Comment markers inside strings stay part of the string")
    fun commentInsideString() {
        val result = kinds("let url = \"https://example.com\"", Language.Swift)
        assertEquals(listOf("\"https://example.com\""), result[SyntaxTokenKind.String])
        assertNull(result[SyntaxTokenKind.Comment])
    }

    @Test
    @DisplayName("Bash treats # as a comment only at a word boundary and colors variables")
    fun bash() {
        val result = kinds("echo \$HOME a#b # trailing", Language.Bash)
        assertEquals(listOf("# trailing"), result[SyntaxTokenKind.Comment])
        assertEquals(listOf("\$HOME"), result[SyntaxTokenKind.Type])
    }

    @Test
    @DisplayName("A dot before a non-digit ends a number")
    fun memberAccessAfterNumber() {
        assertEquals(listOf("1"), kinds("1.description", Language.Swift)[SyntaxTokenKind.Number])
        assertEquals(listOf("0x1F", "2.5"), kinds("0x1F + 2.5", Language.JavaScript)[SyntaxTokenKind.Number])
    }

    @Test
    @DisplayName("Fence labels map to languages, unknown labels to plain")
    fun labels() {
        assertEquals(Language.JavaScript, Language.fromLabel("TS"))
        assertEquals(Language.Python, Language.fromLabel("py"))
        assertEquals(Language.Bash, Language.fromLabel("zsh"))
        assertEquals(Language.Plain, Language.fromLabel("cobol"))
        assertEquals(Language.Plain, Language.fromLabel(null))
        assertEquals(listOf(SyntaxToken(SyntaxTokenKind.Plain, "x = 1")), SyntaxHighlighter.tokenize("x = 1", Language.Plain))
    }
}
