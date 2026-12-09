package dev.openchatui.core

import dev.openchatui.core.MarkdownBlock.Blockquote
import dev.openchatui.core.MarkdownBlock.CodeBlock
import dev.openchatui.core.MarkdownBlock.DisplayMath
import dev.openchatui.core.MarkdownBlock.Heading
import dev.openchatui.core.MarkdownBlock.OrderedList
import dev.openchatui.core.MarkdownBlock.Paragraph
import dev.openchatui.core.MarkdownBlock.Table
import dev.openchatui.core.MarkdownBlock.ThematicBreak
import dev.openchatui.core.MarkdownBlock.UnorderedList
import dev.openchatui.core.MarkdownInline.Code
import dev.openchatui.core.MarkdownInline.Emphasis
import dev.openchatui.core.MarkdownInline.InlineMath
import dev.openchatui.core.MarkdownInline.Link
import dev.openchatui.core.MarkdownInline.Strikethrough
import dev.openchatui.core.MarkdownInline.Strong
import dev.openchatui.core.MarkdownInline.Text
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class MarkdownParserTest {
    @Nested
    @DisplayName("Markdown block parser")
    inner class BlockParser {
        private val parser = MarkdownBlockParser()

        @Test
        @DisplayName("Headings, paragraphs, and thematic breaks")
        fun basics() {
            val blocks = parser.parse("# Title #\nLine one\nline two\n\n---\n####### not a heading\n#hashtag")
            assertEquals(
                listOf(
                    Heading(1, "Title"),
                    Paragraph("Line one\nline two"),
                    ThematicBreak,
                    Paragraph("####### not a heading\n#hashtag"),
                ),
                blocks,
            )
        }

        @Test
        @DisplayName("Table alignment row sets column alignment")
        fun tableAlignment() {
            val blocks = parser.parse("| Name | Qty | Price | Note |\n|:-----|:---:|------:|------|\n| Apple | 2 | $1 | ok |")
            assertEquals(
                listOf(
                    Table(
                        header = listOf("Name", "Qty", "Price", "Note"),
                        alignments = listOf(TableAlignment.Leading, TableAlignment.Center, TableAlignment.Trailing, TableAlignment.None),
                        rows = listOf(listOf("Apple", "2", "$1", "ok")),
                    ),
                ),
                blocks,
            )
        }

        @Test
        @DisplayName("Ragged rows are padded or trimmed to the header width")
        fun raggedRows() {
            val blocks = parser.parse("A | B | C\n--- | --- | ---\n1 | 2\n1 | 2 | 3 | 4")
            val none = TableAlignment.None
            assertEquals(
                listOf(Table(listOf("A", "B", "C"), listOf(none, none, none), listOf(listOf("1", "2", ""), listOf("1", "2", "3")))),
                blocks,
            )
        }

        @Test
        @DisplayName("Escaped pipes stay inside a cell")
        fun escapedPipes() {
            val blocks = parser.parse("| Expr | Meaning |\n|---|---|\n| a \\| b | either |")
            val none = TableAlignment.None
            assertEquals(listOf(Table(listOf("Expr", "Meaning"), listOf(none, none), listOf(listOf("a | b", "either")))), blocks)
        }

        @Test
        @DisplayName("A header without a matching alignment row is not a table")
        fun notATable() {
            val blocks = parser.parse("a | b\n--- | --- | ---")
            assertFalse(blocks.any { it is Table })
        }

        @Test
        @DisplayName("Fenced code keeps its language and content verbatim")
        fun fencedCode() {
            val blocks = parser.parse("```swift\nlet x = 1\n\n# not heading\n```\nAfter\n~~~\nplain\n~~~")
            assertEquals(
                listOf(
                    CodeBlock("swift", "let x = 1\n\n# not heading"),
                    Paragraph("After"),
                    CodeBlock(null, "plain"),
                ),
                blocks,
            )
        }

        @Test
        @DisplayName("An unclosed fence runs to the end while streaming")
        fun unclosedFence() {
            val blocks = parser.parse("Intro\n```python\nprint('hi')\nfor i in")
            assertEquals(listOf(Paragraph("Intro"), CodeBlock("python", "print('hi')\nfor i in")), blocks)
        }

        @Test
        @DisplayName("A shorter fence doesn't close a longer one")
        fun fenceLengths() {
            assertEquals(listOf(CodeBlock(null, "```\ninner\n```")), parser.parse("````\n```\ninner\n```\n````"))
        }

        @Test
        @DisplayName("Nested lists and task checkboxes")
        fun nestedLists() {
            val blocks = parser.parse("- [ ] Buy milk\n- [x] Call Sam\n  - child one\n  - child two\n- Plain\n\n3. Third\n4. Fourth")
            assertEquals(
                listOf(
                    UnorderedList(
                        listOf(
                            MarkdownListItem("Buy milk", checkbox = false),
                            MarkdownListItem(
                                "Call Sam",
                                checkbox = true,
                                children = listOf(UnorderedList(listOf(MarkdownListItem("child one"), MarkdownListItem("child two")))),
                            ),
                            MarkdownListItem("Plain"),
                        ),
                    ),
                    OrderedList(3, listOf(MarkdownListItem("Third"), MarkdownListItem("Fourth"))),
                ),
                blocks,
            )
        }

        @Test
        @DisplayName("Lazy continuation lines join the list item")
        fun lazyContinuation() {
            val blocks = parser.parse("1. First line\ncontinues here\n2. Second")
            assertEquals(listOf(OrderedList(1, listOf(MarkdownListItem("First line continues here"), MarkdownListItem("Second")))), blocks)
        }

        @Test
        @DisplayName("Blockquotes parse their contents as blocks")
        fun blockquote() {
            val blocks = parser.parse("> # Note\n> Be careful\n>\n> - one")
            assertEquals(
                listOf(Blockquote(listOf(Heading(1, "Note"), Paragraph("Be careful"), UnorderedList(listOf(MarkdownListItem("one")))))),
                blocks,
            )
        }

        @Test
        @DisplayName("Display math on one line, across lines, and with brackets")
        fun displayMath() {
            val blocks = parser.parse("\$\$E = mc^2\$\$\n\n\$\$\n\\int_0^1 x\\,dx\n= \\frac{1}{2}\n\$\$\n\\[\na^2 + b^2\n\\]")
            assertEquals(
                listOf(
                    DisplayMath("E = mc^2"),
                    DisplayMath("\\int_0^1 x\\,dx\n= \\frac{1}{2}"),
                    DisplayMath("a^2 + b^2"),
                ),
                blocks,
            )
        }

        @Test
        @DisplayName("Windows and old Mac line endings parse like Unix ones")
        fun lineEndings() {
            assertEquals(parser.parse("# A\n\nB\nC"), parser.parse("# A\r\n\r\nB\rC"))
        }

        @Test
        @DisplayName("Nesting deeper than maxDepth is flattened instead of recursing")
        fun depthLimit() {
            val blocks = MarkdownBlockParser(maxDepth = 2).parse(">>>> deep")
            val inner = ((blocks.single() as Blockquote).blocks.single() as Blockquote).blocks.single()
            assertEquals(Paragraph("> deep"), inner)
        }

        @Test
        @DisplayName("Hostile input never crashes")
        fun hostileInput() {
            val tabbed = "  - x\n".repeat(500).mapIndexed { index, character -> if (index % 7 == 0) "\t" else character.toString() }.joinToString("")
            val inputs = listOf(
                ">".repeat(5_000) + " deep",
                "- ".repeat(2_000),
                tabbed,
                "|".repeat(3_000) + "\n" + "-|".repeat(1_500),
                "```", "\$\$", "\\[", "| a |\n|", "\r\n\r\n\r", "\u0000\uFFFD\uD83D\uDE00",
                "*_~`$[".repeat(2_000),
            )
            for (input in inputs) {
                parser.parse(input)
            }
        }
    }

    @Nested
    @DisplayName("Markdown inline parser")
    inner class InlineParser {
        private val parser = MarkdownInlineParser()

        @Test
        @DisplayName("Emphasis, strong, strikethrough, code, and links")
        fun formatting() {
            val inlines = parser.parse("A **bold** and *it* ~~gone~~ `x*y` [site](https://example.com).")
            assertEquals(
                listOf(
                    Text("A "), Strong(listOf(Text("bold"))), Text(" and "), Emphasis(listOf(Text("it"))), Text(" "),
                    Strikethrough(listOf(Text("gone"))), Text(" "), Code("x*y"), Text(" "),
                    Link("site", "https://example.com"), Text("."),
                ),
                inlines,
            )
        }

        @Test
        @DisplayName("Inline math with dollars and parentheses")
        fun inlineMath() {
            assertEquals(listOf(Text("Area is "), InlineMath("\\pi r^2"), Text(" here")), parser.parse("Area is \$\\pi r^2\$ here"))
            assertEquals(listOf(Text("Also "), InlineMath("x+1"), Text(".")), parser.parse("Also \\( x+1 \\)."))
        }

        @Test
        @DisplayName("Currency is not mistaken for math")
        fun currency() {
            assertEquals(listOf(Text("It costs $5 and $10 today")), parser.parse("It costs $5 and $10 today"))
            assertEquals(listOf(Text("Between $5 and $10")), parser.parse("Between $5 and $10"))
            assertEquals(listOf(Text("Pay $ 5 or "), InlineMath("x")), parser.parse("Pay $ 5 or \$x\$"))
        }

        @Test
        @DisplayName("Unmatched delimiters stay literal and snake_case is untouched")
        fun unmatched() {
            assertEquals(listOf(Text("2 * 3 = 6 and **open")), parser.parse("2 * 3 = 6 and **open"))
            assertEquals(listOf(Text("use snake_case_name")), parser.parse("use snake_case_name"))
            assertEquals(listOf(Text("``unclosed")), parser.parse("``unclosed"))
        }

        @Test
        @DisplayName("Backslash escapes punctuation and symbols but not letters")
        fun escapes() {
            assertEquals(listOf(Text("*not em* and \\n")), parser.parse("\\*not em\\* and \\n"))
        }

        @Test
        @DisplayName("Characters outside the Basic Multilingual Plane survive intact")
        fun astralCharacters() {
            assertEquals(listOf(Strong(listOf(Text("\uD83E\uDDEA lab"))), Text(" \uD83D\uDE00")), parser.parse("**\uD83E\uDDEA lab** \uD83D\uDE00"))
        }

        @Test
        @DisplayName("Plain text strips formatting")
        fun plainText() {
            assertEquals("Step one x", MarkdownInlineParser.plainText(parser.parse("**Step** [one](u) `x`")))
        }

        @Test
        @DisplayName("Hostile delimiter runs finish quickly without crashing")
        fun hostile() {
            val start = System.nanoTime()
            parser.parse("*".repeat(20_000))
            parser.parse("\$a ".repeat(10_000))
            parser.parse("[".repeat(5_000) + "](")
            parser.parse("\\".repeat(5_001))
            val elapsedSeconds = (System.nanoTime() - start) / 1e9
            assertTrue(elapsedSeconds < 5, "took $elapsedSeconds s")
        }
    }
}
