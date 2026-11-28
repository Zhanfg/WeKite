package com.github.wekite.features.items.system.servers

import android.database.Cursor
import com.github.wekite.features.api.core.WeDatabaseApi
import kotlinx.serialization.json.*

/** Fixed, parameter-bound queries, scoped by the approved conversation where applicable. */
internal object LocalMcpQueries {
    private fun messages(cursor: Cursor) = buildJsonArray {
        while (cursor.moveToNext()) addJsonObject {
            put("id", cursor.getLong(0).toString())
            put("text", cursor.getString(1).orEmpty().take(2000))
            put("time_ms", cursor.getLong(2))
            put("outgoing", cursor.getInt(3) != 0)
        }
    }

    fun unread(): JsonArray = WeDatabaseApi.rawQuery(
        "SELECT username, unReadCount, unReadMuteCount, atCount FROM rconversation " +
            "WHERE unReadCount > 0 OR unReadMuteCount > 0 OR atCount > 0 ORDER BY conversationTime DESC LIMIT 50"
    ).use { cursor -> buildJsonArray {
        while (cursor.moveToNext()) addJsonObject {
            put("conversation_id", cursor.getString(0).orEmpty())
            put("unread_count", cursor.getInt(1))
            put("muted_unread_count", cursor.getInt(2))
            put("mention_count", cursor.getInt(3))
        }
    } }

    fun search(target: String, keyword: String): JsonArray = WeDatabaseApi.rawQuery(
        "SELECT msgId, content, createTime, isSend FROM message WHERE talker = ? AND type = 1 " +
            "AND instr(content, ?) > 0 ORDER BY createTime DESC, msgId DESC LIMIT 20",
        arrayOf<Any>(target, keyword)
    ).use(::messages)

    fun poll(target: String, after: Long?): JsonObject {
        // A start cursor initializes at the current incoming-text high-water mark, not history.
        if (after == null) {
            val latest = WeDatabaseApi.rawQuery(
                "SELECT COALESCE(MAX(msgId), 0) FROM message WHERE talker = ? AND type = 1 AND isSend = 0",
                arrayOf<Any>(target)
            ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            return buildJsonObject {
                put("next_cursor", latest.toString())
                put("initialized", true)
                putJsonArray("events") {}
            }
        }
        val batch = WeDatabaseApi.rawQuery(
            "SELECT msgId, content, createTime, isSend FROM message WHERE talker = ? AND type = 1 " +
                "AND isSend = 0 AND msgId > ? ORDER BY msgId ASC LIMIT 21",
            arrayOf<Any>(target, after)
        ).use(::messages)
        val events = batch.take(20)
        return buildJsonObject {
            put("next_cursor", events.lastOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content ?: after.toString())
            put("has_more", batch.size > 20)
            put("events", JsonArray(events))
        }
    }
}
