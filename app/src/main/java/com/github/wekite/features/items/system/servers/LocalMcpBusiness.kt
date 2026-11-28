package com.github.wekite.features.items.system.servers

import android.net.Uri
import com.github.wekite.features.api.core.WeApi
import com.github.wekite.features.api.core.WeDatabaseApi
import com.github.wekite.features.api.core.WeMessageApi
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One user-reviewed request at a time; no background harvesting or persistent results. */
internal object LocalMcpBusiness {
    data class Request(val id: String, val name: String, val args: JsonObject, val account: String, val expires: Long) {
        fun summary(): String = buildString {
            appendLine(when (name) {
                "get_account" -> "读取当前登录账号 ID"
                "list_contacts" -> "读取最多 50 位好友的 ID 和显示名称"
                "list_groups" -> "读取最多 50 个群聊的 ID 和名称"
                "list_group_members" -> "读取指定群聊最多 50 位成员 ID"
                "get_messages" -> "读取指定会话最近最多 20 条文本消息"
                "send_text" -> "向指定会话发送一条文本消息"
                "list_unread" -> "读取最多 50 个未读会话及计数"
                "search_messages" -> "搜索指定会话的文本历史（最多 20 条）"
                "poll_new_messages" -> "查询指定会话的新入站文本消息（最多 20 条）"
                "send_image" -> "选择并向指定会话发送一张图片"
                "send_file" -> "选择并向指定会话发送一个文件"
                else -> "未知请求"
            })
            args["conversation_id"]?.let { appendLine("会话 ID：${it.jsonPrimitive.content}") }
            args["keyword"]?.let { appendLine("搜索词：${it.jsonPrimitive.content}") }
            args["after_msg_id"]?.let { appendLine("消息游标：${it.jsonPrimitive.content}") }
            args["text"]?.let { appendLine("完整发送内容："); append(it.jsonPrimitive.content) }
        }
    }
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "WeKite-McpBusiness").apply { isDaemon = true }
    }
    private var active = false
    private var current: Request? = null
    private var phase = ""
    private var result: JsonObject? = null
    private fun now() = System.nanoTime()
    private fun expiration() = now() + TimeUnit.SECONDS.toNanos(120)
    private fun state(value: String, id: String? = null) = buildJsonObject {
        put("status", value)
        if (id != null) put("request_id", id)
    }
    private fun clear() { current = null; phase = ""; result = null }
    private fun expire() { if (current?.let { now() >= it.expires } == true && phase != "running") clear() }
    fun activate() = synchronized(lock) { clear(); active = true }
    fun deactivate() = synchronized(lock) { active = false; clear() }
    fun pending(): Request? = synchronized(lock) { expire(); current?.takeIf { active && phase == "pending" } }

    fun call(name: String, args: JsonObject): JsonObject = synchronized(lock) {
        expire()
        if (!active) return@synchronized state("unavailable")
        if (current?.let { runCatching { WeApi.selfWxId }.getOrDefault("") != it.account } == true) clear()
        if (name == "request_result") {
            val id = args["request_id"]!!.jsonPrimitive.content
            if (current?.id != id) return@synchronized state("not_found")
            val out = result ?: state(phase, id)
            if (result != null) clear()
            return@synchronized out
        }
        if (current != null) return@synchronized state("busy")
        val account = runCatching { WeApi.selfWxId }.getOrDefault("")
        if (account.isBlank()) return@synchronized state("account_not_ready")
        val req = Request(UUID.randomUUID().toString(), name, args, account, expiration())
        current = req
        phase = "pending"
        state("pending", req.id)
    }

    fun reject(id: String) = synchronized(lock) {
        expire()
        val req = current
        if (req?.id == id && phase == "pending") {
            current = req.copy(expires = expiration())
            phase = "rejected"
            result = state("rejected", id)
        }
    }

    fun approve(id: String, attachment: Uri? = null) {
        val req = synchronized(lock) {
            expire()
            val candidate = current
            if (!active || candidate?.id != id || phase != "pending") return
            if ((candidate.name == "send_image" || candidate.name == "send_file") != (attachment != null)) return
            phase = "running"
            candidate
        }
        executor.execute {
            val canRun = synchronized(lock) { active && current?.id == req.id && now() < req.expires }
            val out = if (!canRun) state("cancelled", req.id) else try {
                check(WeApi.selfWxId == req.account)
                val data = execute(req, attachment)
                check(WeApi.selfWxId == req.account)
                buildJsonObject {
                    put("status", "completed")
                    put("request_id", req.id)
                    put("data", data)
                }
            } catch (_: Exception) { state("failed", req.id) }
            synchronized(lock) {
                if (active && current?.id == req.id) {
                    current = req.copy(expires = expiration())
                    phase = "completed"
                    result = out
                }
            }
        }
    }

    private fun execute(req: Request, attachment: Uri?): JsonElement {
        val target = req.args["conversation_id"]?.jsonPrimitive?.content.orEmpty()
        if (req.name != "get_account") check(WeDatabaseApi.isReady)
        return when (req.name) {
            "get_account" -> buildJsonObject { put("account_id", req.account) }
            "list_contacts" -> buildJsonArray {
                WeDatabaseApi.getFriends().take(50).forEach { item -> addJsonObject {
                    put("id", item.wxId); put("name", item.displayName.take(256))
                } }
            }
            "list_groups" -> buildJsonArray {
                WeDatabaseApi.getGroups().take(50).forEach { item -> addJsonObject {
                    put("id", item.wxId); put("name", item.displayName.take(256))
                } }
            }
            "list_group_members" -> buildJsonArray {
                val members = WeDatabaseApi.getChatroomSyncState(target) ?: error("group not ready")
                members.memberIds.take(50).forEach { add(JsonPrimitive(it)) }
            }
            "get_messages" -> buildJsonArray {
                // Fixed, bound, read-only query; no client SQL, files or media access.
                WeDatabaseApi.rawQuery(
                    "SELECT msgId, content, createTime, isSend FROM message WHERE talker = ? AND type = 1 ORDER BY createTime DESC LIMIT 20",
                    arrayOf<Any>(target)
                ).use { cursor ->
                    while (cursor.moveToNext()) addJsonObject {
                        put("id", cursor.getLong(0).toString())
                        put("text", cursor.getString(1).orEmpty().take(2000))
                        put("time_ms", cursor.getLong(2))
                        put("outgoing", cursor.getInt(3) != 0)
                    }
                }
            }
            "list_unread" -> LocalMcpQueries.unread()
            "search_messages" -> LocalMcpQueries.search(target, req.args["keyword"]!!.jsonPrimitive.content)
            "poll_new_messages" -> LocalMcpQueries.poll(target, req.args["after_msg_id"]!!.jsonPrimitive.content.let { if (it == "start") null else it.toLong() })
            "send_image", "send_file" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val selected = LocalMcpAttachment.stage(attachment ?: error("missing selection"), req.name == "send_image")
                var accepted = false
                try {
                    check(synchronized(lock) { active && current?.id == req.id && now() < req.expires })
                    check(WeApi.selfWxId == req.account)
                    accepted = if (req.name == "send_image") {
                        WeMessageApi.sendImage(target, selected.file.absolutePath)
                    } else {
                        WeMessageApi.sendFile(target, selected.file.absolutePath, selected.name)
                    }
                    put("queued", accepted)
                } finally {
                    if (!accepted) selected.file.parentFile?.deleteRecursively()
                }
            }
            "send_text" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val accepted = WeMessageApi.sendText(target, req.args["text"]!!.jsonPrimitive.content)
                put("queued", accepted)
            }
            else -> error("unknown tool")
        }
    }
}
