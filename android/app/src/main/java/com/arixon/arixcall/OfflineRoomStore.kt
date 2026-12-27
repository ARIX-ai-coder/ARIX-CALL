package com.arixon.arixcall

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class OfflineRoomMessage(
    val id: String,
    val sender: String,
    val body: String,
    val timestamp: Long,
    val isMine: Boolean
)

/** Durable local history and cross-restart duplicate protection for the public room. */
internal class OfflineRoomStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "arix_offline_room.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE room_messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                sender TEXT NOT NULL,
                body TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                is_mine INTEGER NOT NULL DEFAULT 0
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun insert(message: OfflineRoomMessage): Boolean {
        val values = ContentValues().apply {
            put("message_id", message.id)
            put("sender", message.sender.take(24))
            put("body", message.body.take(1000))
            put("created_at", message.timestamp)
            put("is_mine", if (message.isMine) 1 else 0)
        }
        return writableDatabase.insertWithOnConflict(
            "room_messages", null, values, SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    @Synchronized
    fun hasMessage(id: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM room_messages WHERE message_id = ? LIMIT 1",
            arrayOf(id)
        ).use { return it.moveToFirst() }
    }

    @Synchronized
    fun getRecent(limit: Int = 300): List<OfflineRoomMessage> {
        val result = mutableListOf<OfflineRoomMessage>()
        readableDatabase.rawQuery(
            "SELECT message_id, sender, body, created_at, is_mine FROM room_messages ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 500).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    OfflineRoomMessage(
                        id = cursor.getString(0),
                        sender = cursor.getString(1),
                        body = cursor.getString(2),
                        timestamp = cursor.getLong(3),
                        isMine = cursor.getInt(4) == 1
                    )
                )
            }
        }
        return result.asReversed()
    }
}
