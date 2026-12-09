package dev.openchatui.core

import dev.openchatui.core.CharacterClasses.isLetter
import dev.openchatui.core.CharacterClasses.isNumber
import dev.openchatui.core.CharacterClasses.isWhitespace

/** Full-text index flavors. Android's framework SQLite isn't guaranteed to include FTS5. */
internal enum class FtsDialect { Fts5, Fts4 }

/** Turns free text into a MATCH expression that can never be a syntax error. */
internal object FtsQuery {
    /**
     * Every whitespace-separated word that contains a letter or digit becomes a quoted prefix
     * phrase, so quotes, punctuation, and operators such as `OR`, `NEAR`, `*`, `^`, or `title:`
     * are matched as plain text. Returns `null` when nothing searchable is left.
     *
     * - FTS5: `"word"*`, doubling embedded quotes, exactly like iOS.
     * - FTS4: `"tok tok*"`. FTS4 phrases have no quote escape, so every character the `unicode61`
     *   tokenizer would treat as a separator becomes a space; the phrase then matches the same
     *   token sequence FTS5 would.
     */
    fun build(text: String, dialect: FtsDialect = FtsDialect.Fts5): String? {
        val terms = words(text)
            .filter { word -> word.codePoints().anyMatch { isLetter(it) || isNumber(it) } }
            .mapNotNull { word ->
                when (dialect) {
                    FtsDialect.Fts5 -> "\"" + word.replace("\"", "\"\"") + "\"*"
                    FtsDialect.Fts4 -> {
                        val tokens = fts4Tokens(word)
                        if (tokens.isEmpty()) null else "\"" + tokens.joinToString(" ") + "*\""
                    }
                }
            }
        return if (terms.isEmpty()) null else terms.joinToString(" ")
    }

    private fun words(text: String): List<String> {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        text.codePoints().forEach { codePoint ->
            if (isWhitespace(codePoint)) {
                if (current.isNotEmpty()) words.add(current.toString())
                current.setLength(0)
            } else {
                current.appendCodePoint(codePoint)
            }
        }
        if (current.isNotEmpty()) words.add(current.toString())
        return words
    }

    /** Runs of `unicode61` token characters: letters, numbers, marks, and private-use characters. */
    private fun fts4Tokens(word: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        word.codePoints().forEach { codePoint ->
            if (isTokenCharacter(codePoint)) {
                current.appendCodePoint(codePoint)
            } else if (current.isNotEmpty()) {
                tokens.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private fun isTokenCharacter(codePoint: Int): Boolean = isLetter(codePoint) || isNumber(codePoint) ||
        when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(), Character.PRIVATE_USE.toInt() -> true
            else -> false
        }
}
