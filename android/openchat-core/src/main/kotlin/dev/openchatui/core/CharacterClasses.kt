package dev.openchatui.core

/**
 * Code point predicates matching Swift's `Character` properties, so parsers classify text the
 * same way on both platforms.
 */
internal object CharacterClasses {
    /** Swift `Character.isWhitespace`: Unicode White_Space, including newlines and no-break spaces. */
    fun isWhitespace(codePoint: Int): Boolean =
        Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85

    /** Swift `CharacterSet.whitespaces`: spaces and tabs, but not newlines. */
    fun isInlineSpace(char: Char): Boolean =
        char == ' ' || char == '\t' || Character.getType(char) == Character.SPACE_SEPARATOR.toInt()

    fun isLetter(codePoint: Int): Boolean = Character.isLetter(codePoint)

    fun isNumber(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

    fun isPunctuation(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt() -> true
        else -> false
    }

    fun isSymbol(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.MATH_SYMBOL.toInt(), Character.CURRENCY_SYMBOL.toInt(),
        Character.MODIFIER_SYMBOL.toInt(), Character.OTHER_SYMBOL.toInt() -> true
        else -> false
    }

    fun isHexDigit(codePoint: Int): Boolean =
        codePoint in '0'.code..'9'.code || codePoint in 'a'.code..'f'.code || codePoint in 'A'.code..'F'.code

    /** Trims spaces and tabs (not newlines) from both ends, like `trimmingCharacters(in: .whitespaces)`. */
    fun trimSpaces(text: CharSequence): String = text.trim(::isInlineSpace).toString()
}

internal fun String.codePointArray(): IntArray = codePoints().toArray()

internal fun IntArray.asString(from: Int = 0, to: Int = size): String = String(this, from, to - from)
