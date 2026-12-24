package com.example.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Explicit, local-only recovery of a verified single-account legacy SQLite backup.
 * No network requests, destructive migration, overwrite or batch publication. */
object LegacyRecovery {
    private val tables = listOf(
        "assessments", "assignments", "attendance_records", "chat_messages",
        "completed_syllabus_topics", "daily_subject_revisions", "exams",
        "planner_tasks", "rooms", "schedule_overrides", "study_tasks", "teachers", "timetable_classes"
    )
    data class Result(val inserted: Int, val alreadyPresent: Int, val conflicts: Int)
    private data class Column(val name: String, val type: String, val pk: Int)
    private fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""
    private fun columns(cursor: Cursor): List<Column> = cursor.use {
        buildList {
            while (it.moveToNext()) add(Column(it.getString(1), it.getString(2), it.getInt(5)))
        }
    }
    private fun value(row: Cursor, i: Int): Any? = when (row.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> row.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> row.getDouble(i)
        Cursor.FIELD_TYPE_BLOB -> row.getBlob(i)
        else -> row.getString(i)
    }
    private fun ContentValues.add(name: String, value: Any?) {
        when (value) {
            null -> putNull(name)
            is Long -> put(name, value)
            is Double -> put(name, value)
            is ByteArray -> put(name, value)
            is String -> put(name, value)
            else -> error("Unsupported cell")
        }
    }
    private fun sourceOwner(source: SQLiteDatabase): String? =
        source.rawQuery("SELECT uid FROM user_profiles", null).use { c ->
            if (c.count != 1 || !c.moveToFirst()) null else c.getString(0)
        }
    private fun hasRow(db: SupportSQLiteDatabase, sql: String, args: Array<out Any?>): Boolean =
        db.query(sql, args).use { it.moveToFirst() }

    /** Caller must wrap in a single Room transaction. Existing data always wins. */
    internal fun merge(source: SQLiteDatabase, target: SupportSQLiteDatabase, uid: String,
                       confirmOwner: () -> Boolean): Result {
        require(uid.isNotBlank() && confirmOwner()) { "Sign in to the original account." }
        require(source.version == 10 && target.version == 10) { "Unsupported backup version. Keep your original copy." }
        require(source.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }) {
            "Backup integrity check failed."
        }
        require(sourceOwner(source) == uid) { "Backup belongs to a different or ambiguous account." }
        var inserted = 0
        var present = 0
        var conflicts = 0
        for (table in tables) {
            require(confirmOwner()) { "Account changed during recovery." }
            val quoted = quote(table)
            require(source.rawQuery("SELECT type FROM sqlite_master WHERE name = ?", arrayOf(table)).use {
                it.moveToFirst() && it.getString(0) == "table"
            }) { "Missing backup table." }
            val srcCols = columns(source.rawQuery("PRAGMA table_info($quoted)", null))
            val dstCols = columns(target.query("PRAGMA table_info($quoted)"))
            require(srcCols.isNotEmpty() && srcCols.toSet() == dstCols.toSet()) { "Backup schema differs. Nothing imported." }
            val include = srcCols.filterNot { it.pk == 1 && it.name == "id" && it.type.equals("INTEGER", true) }
            val idIndex = include.indexOfFirst { it.name == "firestoreId" }
            val keys = include.filter { it.pk > 0 }
            source.rawQuery("SELECT "+include.joinToString(","){quote(it.name)}+" FROM $quoted", null).use { cursor ->
                while (cursor.moveToNext()) {
                    require(confirmOwner()) { "Account changed during recovery." }
                    val vals = include.indices.map { value(cursor, it) }
                    val sameWhere = include.joinToString(" AND ") { quote(it.name)+" IS ?" }
                    if (hasRow(target, "SELECT 1 FROM $quoted WHERE $sameWhere LIMIT 1", vals.toTypedArray())) {
                        present++; continue
                    }
                    val stableId = vals.getOrNull(idIndex)
                    if (stableId is String && stableId.isNotBlank() &&
                        hasRow(target, "SELECT 1 FROM $quoted WHERE firestoreId = ? LIMIT 1", arrayOf(stableId))) {
                        conflicts++; continue
                    }
                    if (keys.isNotEmpty()) {
                        val keyValues = keys.map { vals[include.indexOf(it)] }
                        val keyWhere = keys.joinToString(" AND ") { quote(it.name)+" IS ?" }
                        if (hasRow(target, "SELECT 1 FROM $quoted WHERE $keyWhere LIMIT 1", keyValues.toTypedArray())) {
                            conflicts++; continue
                        }
                    }
                    val record = ContentValues()
                    include.forEachIndexed { index, col -> record.add(col.name, vals[index]) }
                    check(target.insert(table, SQLiteDatabase.CONFLICT_ABORT, record) != -1L)
                    inserted++
                }
            }
        }
        require(confirmOwner()) { "Account changed during recovery." }
        return Result(inserted, present, conflicts)
    }

    suspend fun importBackup(context: Context, room: PlannerDatabase, uri: Uri, uid: String,
                       confirmOwner: () -> Boolean): Result = withContext(Dispatchers.IO) {
        require(confirmOwner()) { "Sign in to the original account." }
        val temp = File.createTempFile("legacy-recovery-", ".sqlite", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= 100L * 1024 * 1024) { "Backup exceeds the 100 MB local limit." }
                        output.write(buf, 0, n)
                    }
                }
            } ?: error("Could not open backup file.")
            SQLiteDatabase.openDatabase(temp.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { source ->
                room.withTransaction { merge(source, room.openHelper.writableDatabase, uid, confirmOwner) }
            }
        } finally { temp.delete() }
    }
}
