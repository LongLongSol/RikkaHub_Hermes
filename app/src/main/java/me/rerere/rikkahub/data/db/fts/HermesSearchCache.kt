package me.rerere.rikkahub.data.db.fts

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.uuid.Uuid

private const val HISTORY_WRITE_BATCH_SIZE = 64

internal class HermesSearchCache(private val database: AppDatabase) {
    private val db get() = database.openHelper.writableDatabase

    suspend fun save(conversationId: Uuid, messages: List<UIMessage>, supersededIds: Set<Uuid> = emptySet()) =
        withContext(Dispatchers.IO) {
            val id = conversationId.toString()
            for (batch in messages.asSequence().chunked(HISTORY_WRITE_BATCH_SIZE)) {
                ensureActive()
                val entries = batch.map { message ->
                    // Inline images can be large; the server remains the source for these attachments.
                    val cacheable = if (message.hasBase64Part()) {
                        message.copy(parts = message.parts.filterNot { it is UIMessagePart.Image && it.url.startsWith("data:") })
                    } else {
                        message
                    }
                    Triple(cacheable, JsonInstant.encodeToString(cacheable), cacheable.extractFtsText())
                }
                database.withTransaction {
                    if (!database.conversationDao().existsById(id)) return@withTransaction
                    for ((message, json, text) in entries) {
                        currentCoroutineContext().ensureActive()
                        saveMessage(id, message, json, text)
                    }
                }
            }
            for (batch in supersededIds.asSequence().chunked(HISTORY_WRITE_BATCH_SIZE)) {
                ensureActive()
                database.withTransaction {
                    for (messageId in batch) {
                        db.execSQL(
                            "DELETE FROM hermes_search_message WHERE conversation_id = ? AND message_id = ?",
                            arrayOf(id, messageId.toString()),
                        )
                    }
                }
            }
        }

    private fun saveMessage(conversationId: String, message: UIMessage, json: String, text: String) {
        val messageId = message.id.toString()
        val cached = db.query(
            "SELECT message_json, fts_rowid FROM hermes_search_message WHERE conversation_id = ? AND message_id = ?",
            arrayOf(conversationId, messageId),
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0) to if (cursor.isNull(1)) null else cursor.getLong(1)
            } else {
                null
            }
        }
        if (cached?.first == json) return

        val oldRowid = cached?.second
        val newRowid = when {
            text.isBlank() -> {
                if (oldRowid != null) db.execSQL("DELETE FROM message_fts WHERE rowid = ?", arrayOf(oldRowid))
                null
            }
            oldRowid != null -> {
                db.execSQL(
                    "UPDATE message_fts SET text = ? WHERE rowid = ? AND text <> ?",
                    arrayOf<Any?>(text, oldRowid, text),
                )
                oldRowid
            }
            else -> db.compileStatement(
                "INSERT INTO message_fts(text, node_id, message_id, conversation_id) VALUES (?, ?, ?, ?)"
            ).use { statement ->
                statement.bindString(1, text)
                statement.bindString(2, messageId)
                statement.bindString(3, messageId)
                statement.bindString(4, conversationId)
                statement.executeInsert()
            }
        }
        if (cached == null) {
            db.execSQL(
                """
                INSERT INTO hermes_search_message(conversation_id, message_id, created_at, message_json, fts_rowid)
                VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(conversationId, messageId, message.createdAt.toString(), json, newRowid),
            )
        } else {
            db.execSQL(
                """
                UPDATE hermes_search_message SET created_at = ?, message_json = ?, fts_rowid = ?
                WHERE conversation_id = ? AND message_id = ?
                """.trimIndent(),
                arrayOf<Any?>(message.createdAt.toString(), json, newRowid, conversationId, messageId),
            )
        }
    }

    /** Read the cached suffix starting at the hit, leaving more recent live messages to the session. */
    suspend fun historyFrom(conversationId: Uuid, messageId: Uuid): List<UIMessage> = withContext(Dispatchers.IO) {
        val id = conversationId.toString()
        db.query(
            """
            SELECT message_json FROM hermes_search_message
            WHERE conversation_id = ? AND created_at >= (
                SELECT created_at FROM hermes_search_message WHERE conversation_id = ? AND message_id = ?
            )
            ORDER BY created_at, rowid
            """.trimIndent(),
            arrayOf(id, id, messageId.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    ensureActive()
                    add(JsonInstant.decodeFromString<UIMessage>(cursor.getString(0)))
                }
            }
        }
    }
}
