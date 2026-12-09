package dev.openchatui.core

import android.content.Context
import android.database.Cursor
import android.database.SQLException
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteProgram
import dev.openchatui.models.ChatError

/**
 * [SqlConnection] over the platform `android.database.sqlite` stack.
 *
 * Transactions use `beginTransactionNonExclusive` (SQLite `BEGIN IMMEDIATE`) rather than raw
 * `BEGIN` statements: in WAL mode Android pools connections, and only its own transaction API
 * pins every statement of a transaction to the same connection.
 */
internal class AndroidSqlConnection(
    private val database: SQLiteDatabase,
    private val helper: SQLiteOpenHelper? = null,
) : SqlConnection {
    override fun execute(sql: String, args: List<Any?>) = wrap("execute") {
        if (args.isEmpty()) {
            database.execSQL(sql)
        } else {
            database.execSQL(sql, args.map(::normalize).toTypedArray())
        }
    }

    override fun query(sql: String, args: List<Any?>): List<SqlRow> = wrap("query") {
        val factory = SQLiteDatabase.CursorFactory { _, driver, table, program ->
            bind(program, args)
            SQLiteCursor(driver, table, program)
        }
        database.rawQueryWithFactory(factory, sql, null, "").use { cursor ->
            val rows = mutableListOf<SqlRow>()
            while (cursor.moveToNext()) {
                rows.add(SqlRow(List(cursor.columnCount) { column -> value(cursor, column) }))
            }
            rows
        }
    }

    override fun <T> transaction(body: () -> T): T {
        wrap("begin") { database.beginTransactionNonExclusive() }
        try {
            val result = body()
            database.setTransactionSuccessful()
            return result
        } finally {
            wrap("commit") { database.endTransaction() }
        }
    }

    override fun close() {
        if (helper != null) helper.close() else database.close()
    }

    private fun normalize(value: Any?): Any? = when (value) {
        is Boolean -> if (value) 1L else 0L
        is Int -> value.toLong()
        else -> value
    }

    private fun bind(program: SQLiteProgram, args: List<Any?>) {
        args.forEachIndexed { offset, raw ->
            val index = offset + 1
            when (val value = normalize(raw)) {
                null -> program.bindNull(index)
                is Long -> program.bindLong(index, value)
                is Double -> program.bindDouble(index, value)
                is ByteArray -> program.bindBlob(index, value)
                else -> program.bindString(index, value.toString())
            }
        }
    }

    private fun value(cursor: Cursor, column: Int): Any? = when (cursor.getType(column)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(column)
        else -> cursor.getString(column)
    }

    private inline fun <T> wrap(context: String, block: () -> T): T = try {
        block()
    } catch (error: SQLException) {
        throw ChatError(ChatError.Kind.StorageFailed, "SQLite $context failed: $error", cause = error)
    }

    /**
     * Owns the database file. `onConfigure` turns on foreign keys and the busy timeout; schema
     * creation and upgrades run the store's shared migration inside the helper's transaction, and a
     * database from a newer release is refused rather than silently downgraded.
     */
    private class Helper(context: Context, name: String?) :
        SQLiteOpenHelper(context, name, null, SqliteConversationStore.SCHEMA_VERSION) {
        init {
            // In-memory databases can't use WAL.
            if (name != null) setWriteAheadLoggingEnabled(true)
        }

        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            // PRAGMA busy_timeout returns a row, so it must go through rawQuery rather than execSQL.
            db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() }
        }

        override fun onCreate(db: SQLiteDatabase) {
            SqliteConversationStore.migrate(AndroidSqlConnection(db))
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            SqliteConversationStore.migrate(AndroidSqlConnection(db))
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw ChatError(
                ChatError.Kind.StorageFailed,
                "Database schema $oldVersion is newer than supported schema $newVersion",
            )
        }
    }

    companion object {
        /** Opens `name` in the app's `databases` directory, or a private in-memory database when `name` is `null`. */
        fun open(context: Context, name: String?): AndroidSqlConnection {
            val helper = Helper(context.applicationContext, name)
            val database = try {
                helper.writableDatabase
            } catch (error: SQLException) {
                throw ChatError(ChatError.Kind.StorageFailed, "SQLite open failed: $error", cause = error)
            }
            return AndroidSqlConnection(database, helper)
        }
    }
}
