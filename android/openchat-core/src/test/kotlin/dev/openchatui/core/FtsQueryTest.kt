package dev.openchatui.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** The MATCH builder is pure: these run without a database. Store tests run the same input through SQLite. */
@DisplayName("FTS query building")
class FtsQueryTest {
    @Test
    @DisplayName("Query building quotes every word and drops words with nothing searchable")
    fun ftsQueryBuilding() {
        assertEquals("\"lisbon\"* \"trip\"*", SqliteConversationStore.ftsQuery("  lisbon  trip "))
        assertEquals("\"say\"* \"\"\"hi\"\"\"*", SqliteConversationStore.ftsQuery("say \"hi\""))
        assertNull(SqliteConversationStore.ftsQuery("* - ()"))
        assertNull(SqliteConversationStore.ftsQuery(""))
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("cases")
    @DisplayName("Each dialect turns hostile text into safe prefix phrases")
    fun escaping(input: String, fts5: String?, fts4: String?) {
        assertEquals(fts5, FtsQuery.build(input, FtsDialect.Fts5), "FTS5")
        assertEquals(fts4, FtsQuery.build(input, FtsDialect.Fts4), "FTS4")
    }

    @Test
    @DisplayName("Every hostile query yields null or only balanced quoted phrases")
    fun balancedQuotes() {
        for (query in HOSTILE_QUERIES) {
            for (dialect in FtsDialect.entries) {
                val built = FtsQuery.build(query, dialect) ?: continue
                for (term in built.split(Regex("(?<=\\*) (?=\")|(?<=\") (?=\")"))) {
                    assertTrue(term.startsWith("\""), "$dialect term $term from $query")
                }
                // Outside of doubled quotes, quote characters must pair up.
                assertEquals(0, built.replace("\"\"", "").count { it == '"' } % 2, "$dialect $built from $query")
            }
        }
    }

    @Test
    @DisplayName("Very long input stays linear and keeps every word")
    fun longInput() {
        val input = (1..20_000).joinToString(" ") { "w$it" }
        val start = System.nanoTime()
        val built = FtsQuery.build(input, FtsDialect.Fts5)!!
        assertTrue((System.nanoTime() - start) / 1e9 < 2)
        assertEquals(20_000, built.split(' ').size)
    }

    companion object {
        /** Inputs that would be syntax errors or operators if passed to MATCH unescaped. */
        val HOSTILE_QUERIES: List<String> = listOf(
            "\"", "\"\"", "'", "\"unbalanced", "AND", "OR NOT", "NEAR(a b)", "*", "a*", "^title", "title:café",
            "-", ")(", "c++", "don't", "   ", "", "a OR b", "NOT", "{title body}: x", "😀", "%_", "\\",
            "a\" OR \"b", ";DROP TABLE conversations;--",
            "NEAR/2", "a NEAR/3 b", "body:x", "(", "a AND (b OR c)", "x:y:z", "\t\n\r", "\u0000", "東京 タワー",
            "über straße", "ﬁle", "a-b-c", "**a**", "'quoted'", "\"\"\"\"", "x".repeat(10_000), "👍🏽 ok",
        )

        @JvmStatic
        fun cases(): List<Arguments> = listOf(
            Arguments.of("lisbon", "\"lisbon\"*", "\"lisbon*\""),
            Arguments.of("  lisbon  trip ", "\"lisbon\"* \"trip\"*", "\"lisbon*\" \"trip*\""),
            Arguments.of("say \"hi\"", "\"say\"* \"\"\"hi\"\"\"*", "\"say*\" \"hi*\""),
            Arguments.of("\"", null, null),
            Arguments.of("\"\"", null, null),
            Arguments.of("\"unbalanced", "\"\"\"unbalanced\"*", "\"unbalanced*\""),
            Arguments.of("AND", "\"AND\"*", "\"AND*\""),
            Arguments.of("OR NOT", "\"OR\"* \"NOT\"*", "\"OR*\" \"NOT*\""),
            Arguments.of("NEAR(a b)", "\"NEAR(a\"* \"b)\"*", "\"NEAR a*\" \"b*\""),
            Arguments.of("NEAR/2", "\"NEAR/2\"*", "\"NEAR 2*\""),
            Arguments.of("*", null, null),
            Arguments.of("a*", "\"a*\"*", "\"a*\""),
            Arguments.of("^title", "\"^title\"*", "\"title*\""),
            Arguments.of("title:café", "\"title:café\"*", "\"title café*\""),
            Arguments.of("-", null, null),
            Arguments.of(")(", null, null),
            Arguments.of("c++", "\"c++\"*", "\"c*\""),
            Arguments.of("don't", "\"don't\"*", "\"don t*\""),
            Arguments.of("   ", null, null),
            Arguments.of("", null, null),
            Arguments.of("a\" OR \"b", "\"a\"\"\"* \"OR\"* \"\"\"b\"*", "\"a*\" \"OR*\" \"b*\""),
            Arguments.of("{title body}: x", "\"{title\"* \"body}:\"* \"x\"*", "\"title*\" \"body*\" \"x*\""),
            Arguments.of("😀", null, null),
            Arguments.of("%_", null, null),
            Arguments.of("\\", null, null),
            Arguments.of(";DROP TABLE conversations;--", "\";DROP\"* \"TABLE\"* \"conversations;--\"*", "\"DROP*\" \"TABLE*\" \"conversations*\""),
            Arguments.of("東京 タワー", "\"東京\"* \"タワー\"*", "\"東京*\" \"タワー*\""),
            Arguments.of("café", "\"café\"*", "\"café*\""),
            Arguments.of("x y z", "\"x\"* \"y\"* \"z\"*", "\"x*\" \"y*\" \"z*\""),
            Arguments.of("👍🏽 ok", "\"ok\"*", "\"ok*\""),
            Arguments.of("Ⅻ", "\"Ⅻ\"*", "\"Ⅻ*\""),
        )
    }
}
