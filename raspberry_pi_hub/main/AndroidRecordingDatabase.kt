package org.aerovision.hub

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Private app storage; no destructive upgrade and no network credentials. */
class AndroidRecordingDatabase(context: Context, databaseName: String = "aerovision-recordings.db") :
    SQLiteOpenHelper(context, databaseName, null, 1), RecordingDatabase {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA synchronous=FULL")
    }
    override fun onCreate(db: SQLiteDatabase) = Unit // Shared store creates its tables on the worker.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Recording database migration required; existing data is retained")
    }
    override fun execute(sql: String, vararg args: Any?) {
        writableDatabase.execSQL(sql, args)
    }
    override fun query(sql: String, vararg args: String): List<List<String?>> =
        readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add((0 until cursor.columnCount).map { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                })
            }
        }
    override fun <T> transaction(action: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        return try { action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
}
