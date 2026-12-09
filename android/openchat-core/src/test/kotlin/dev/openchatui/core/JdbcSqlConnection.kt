package dev.openchatui.core

import dev.openchatui.models.ChatError
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.Types

/**
 * [SqlConnection] over xerial's sqlite-jdbc, so JVM unit tests run the store's real SQL,
 * including FTS5 and FTS4, without an Android device.
 *
 * Mirrors the Android driver's setup: WAL for on-disk files, a 5 s busy timeout, and foreign keys.
 */
internal class JdbcSqlConnection private constructor(private val connection: Connection) : SqlConnection {
    private var transactionDepth = 0

    override fun execute(sql: String, args: List<Any?>) = wrap("execute") {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, args)
            statement.execute()
        }
        Unit
    }

    override fun query(sql: String, args: List<Any?>): List<SqlRow> = wrap("query") {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, args)
            statement.executeQuery().use { result ->
                val columns = result.metaData.columnCount
                val rows = mutableListOf<SqlRow>()
                while (result.next()) {
                    rows.add(SqlRow(List(columns) { column -> result.getObject(column + 1) }))
                }
                rows
            }
        }
    }

    override fun <T> transaction(body: () -> T): T {
        if (transactionDepth > 0) return body()
        rawExecute("BEGIN IMMEDIATE")
        transactionDepth += 1
        try {
            val result = body()
            rawExecute("COMMIT")
            return result
        } catch (error: Throwable) {
            // A failed COMMIT may already have rolled back; the original error is what matters.
            runCatching { rawExecute("ROLLBACK") }
            throw error
        } finally {
            transactionDepth -= 1
        }
    }

    override fun close() {
        connection.close()
    }

    private fun rawExecute(sql: String) = wrap(sql) {
        connection.createStatement().use { it.execute(sql) }
        Unit
    }

    private fun bind(statement: PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { offset, value ->
            val index = offset + 1
            when (value) {
                null -> statement.setNull(index, Types.NULL)
                is Boolean -> statement.setLong(index, if (value) 1 else 0)
                is Int -> statement.setLong(index, value.toLong())
                is Long -> statement.setLong(index, value)
                is Double -> statement.setDouble(index, value)
                is ByteArray -> statement.setBytes(index, value)
                else -> statement.setString(index, value.toString())
            }
        }
    }

    private inline fun <T> wrap(context: String, block: () -> T): T = try {
        block()
    } catch (error: SQLException) {
        throw ChatError(ChatError.Kind.StorageFailed, "SQLite $context failed: $error", cause = error)
    }

    companion object {
        fun inMemory(): JdbcSqlConnection = open("jdbc:sqlite::memory:", onDisk = false)

        fun open(file: File): JdbcSqlConnection {
            file.parentFile?.mkdirs()
            return open("jdbc:sqlite:${file.path}", onDisk = true)
        }

        private fun open(url: String, onDisk: Boolean): JdbcSqlConnection {
            val connection = JdbcSqlConnection(DriverManager.getConnection(url))
            if (onDisk) connection.query("PRAGMA journal_mode = WAL")
            connection.query("PRAGMA busy_timeout = 5000")
            connection.execute("PRAGMA foreign_keys = ON")
            return connection
        }
    }
}
