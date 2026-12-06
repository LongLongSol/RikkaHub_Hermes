package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val Migration_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) = createHermesSearchCache(db)
}

// 与 message_fts 一样由应用维护。Room 的 message_node 继续只保存本地会话的消息。
internal fun createHermesSearchCache(db: SupportSQLiteDatabase) {
    db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS hermes_search_message(
            conversation_id TEXT NOT NULL REFERENCES conversationentity(id) ON DELETE CASCADE,
            message_id TEXT NOT NULL,
            created_at TEXT NOT NULL,
            message_json TEXT NOT NULL,
            fts_rowid INTEGER UNIQUE,
            PRIMARY KEY(conversation_id, message_id)
        )
        """.trimIndent()
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS index_hermes_search_message_time ON hermes_search_message(conversation_id, created_at)"
    )
    db.execSQL(
        """
        CREATE TRIGGER IF NOT EXISTS delete_hermes_search_fts AFTER DELETE ON hermes_search_message
        WHEN OLD.fts_rowid IS NOT NULL BEGIN
            DELETE FROM message_fts WHERE rowid = OLD.fts_rowid;
        END
        """.trimIndent()
    )
}
