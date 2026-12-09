package dev.openchatui.core

import java.io.Closeable

/**
 * The small slice of SQLite that [SqliteConversationStore] needs.
 *
 * All SQL lives in the store; implementations only bind, step, and manage transactions, so the
 * Android driver and the JVM test driver run identical statements.
 *
 * Arguments may be `null`, [String], [Long], [Int], [Double], [Boolean] (stored as 0 or 1), or
 * [ByteArray] (stored as a BLOB).
 */
internal interface SqlConnection : Closeable {
    /** Runs one statement that returns no rows. */
    fun execute(sql: String, args: List<Any?> = emptyList())

    /** Runs one statement and returns every row. */
    fun query(sql: String, args: List<Any?> = emptyList()): List<SqlRow>

    /**
     * Runs [body] inside an immediate (write-locking) transaction, committing on success and
     * rolling back if anything throws. Nested calls join the outer transaction.
     */
    fun <T> transaction(body: () -> T): T
}

/** One result row. Column values are `null`, [Long], [Double], [String], or [ByteArray]. */
internal class SqlRow(private val values: List<Any?>) {
    fun string(column: Int): String? = when (val value = values[column]) {
        null -> null
        is ByteArray -> value.toString(Charsets.UTF_8)
        else -> value.toString()
    }

    fun long(column: Int): Long? = when (val value = values[column]) {
        is Long -> value
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }

    fun bytes(column: Int): ByteArray? = when (val value = values[column]) {
        null -> null
        is ByteArray -> value
        else -> value.toString().toByteArray(Charsets.UTF_8)
    }
}

internal fun SqlConnection.userVersion(): Int = query("PRAGMA user_version").firstOrNull()?.long(0)?.toInt() ?: 0
