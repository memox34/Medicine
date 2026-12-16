package com.medicine.takip

import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException

internal object LocalBackup {
    private val tables = listOf("FamilyProfile", "Plan", "Dose", "StockBox", "Appointment")
    private const val MAX_BYTES = 16 * 1024 * 1024

    suspend fun write(context: Context, database: DoseDatabase, uri: Uri) {
        val data = database.withTransaction {
            val db = database.openHelper.writableDatabase
            JSONObject().put("format", "medicine-backup").put("version", 1).also { backup ->
                for (table in tables) {
                    val rows = JSONArray()
                    db.query("SELECT * FROM $table").use { cursor ->
                        while (cursor.moveToNext()) {
                            val row = JSONObject()
                            cursor.columnNames.forEachIndexed { index, name ->
                                val value = when {
                                    name == "reportPdfUri" || cursor.isNull(index) -> JSONObject.NULL
                                    cursor.getType(index) == Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                                    else -> cursor.getString(index)
                                }
                                row.put(name, value)
                            }
                            rows.put(row)
                        }
                    }
                    backup.put(table, rows)
                }
            }.toString().toByteArray(Charsets.UTF_8)
        }
        if (data.size > MAX_BYTES) throw IOException("Backup exceeds size limit")
        withContext(Dispatchers.IO) {
            val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Backup not writable")
            stream.use { it.write(data) }
        }
    }

    suspend fun restore(context: Context, database: DoseDatabase, uri: Uri) {
        val backup = withContext(Dispatchers.IO) {
            val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("Backup not readable")
            stream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > MAX_BYTES) throw IOException("Backup exceeds size limit")
                    bytes.write(buffer, 0, count)
                }
                JSONObject(bytes.toString(Charsets.UTF_8.name()))
            }
        }
        require(backup.getString("format") == "medicine-backup" && backup.getInt("version") == 1)
        database.withTransaction {
            val db = database.openHelper.writableDatabase
            val rows = tables.associateWith { table -> validatedRows(db, table, backup.getJSONArray(table)) }
            for (table in tables.asReversed()) db.execSQL("DELETE FROM $table")
            for ((table, data) in rows) {
                val (columns, values) = data
                val placeholders = columns.joinToString(", ") { "?" }
                db.compileStatement("INSERT INTO $table (${columns.joinToString(", ")}) VALUES ($placeholders)").use { statement ->
                    for (row in values) {
                        statement.clearBindings()
                        row.forEachIndexed { index, value ->
                            when (value) {
                                is Long -> statement.bindLong(index + 1, value)
                                is String -> statement.bindString(index + 1, value)
                                else -> statement.bindNull(index + 1)
                            }
                        }
                        statement.executeInsert()
                    }
                }
            }
        }
    }

    private fun validatedRows(db: SupportSQLiteDatabase, table: String, rows: JSONArray):
        Pair<List<String>, List<List<Any?>>> {
        val columns = mutableListOf<Pair<String, String>>()
        db.query("PRAGMA table_info($table)").use {
            while (it.moveToNext()) columns.add(it.getString(1) to it.getString(2))
        }
        val values = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            columns.map { (name, type) ->
                val value = if (name == "continuousUse") row.opt(name) ?: JSONObject.NULL else row.get(name)
                when {
                    name == "reportPdfUri" || value == JSONObject.NULL -> null
                    type == "INTEGER" -> (value as? Number)?.toLong() ?: throw IOException("Invalid number")
                    else -> value as? String ?: throw IOException("Invalid text")
                }
            }
        }
        return columns.map { it.first } to values
    }
}
