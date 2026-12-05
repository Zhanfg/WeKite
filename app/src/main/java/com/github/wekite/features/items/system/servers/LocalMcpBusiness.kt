package com.github.wekite.features.items.system.servers

import android.net.Uri
import com.github.wekite.features.api.core.WeApi
import com.github.wekite.features.api.core.WeDatabaseApi
import com.github.wekite.features.api.core.WeMessageApi
import com.github.wekite.features.api.core.WeConversationApi
import com.github.wekite.features.api.core.WeContactLabelApi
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
                "list_conversations" -> "读取最多 50 个最近会话"
                "get_conversation_settings" -> "读取指定会话置顶及免打扰状态"
                "mark_read" -> "将指定会话标记为已读"
                "set_pinned" -> "修改指定会话置顶状态"
                "set_dnd" -> "修改指定会话免打扰状态"
                "list_labels" -> "读取最多 50 个联系人标签"
                "get_contact_labels" -> "读取指定联系人的标签"
                "create_label" -> "创建一个联系人标签"
                "share_link" -> "向指定会话分享一个网页卡片"
                "send_quote" -> "向指定会话发送一条引用回复"
                "run_read_workflow" -> "顺序执行以下只读工作流步骤"
                "schedule_read_workflow" -> "延时一次性执行指定只读工作流"
                "get_contact" -> "查询指定好友基本信息"
                "get_group" -> "查询指定群聊基本信息"
                "send_video" -> "选择并发送一个本地视频"
                "send_sticker" -> "选择并向指定会话发送一个本地表情包（可能以图片发送）"
                "share_music" -> "向指定会话分享一张音乐卡片"
                "send_voice" -> "选择本地音频，必要时转码为 AMR-NB 后发送"
                "voice_info" -> "选择本地音频并读取格式、时长及转码兼容性"
                "voice_library_list" -> "读取本机语音包库（最多 100 条）"
                "voice_library_import" -> "选择并导入本地语音，必要时转换为微信语音格式"
                "voice_library_rename" -> "重命名本机语音包（保留 ID）"
                "voice_library_delete" -> "删除本机语音包库中的一条语音"
                "voice_library_send" -> "向指定微信会话发送本机语音包库中的语音"
                "voice_codec_capabilities" -> "查询本机音频解码器和 AMR-NB 编码器能力"
                "forward_text_copy" -> "核对原会话消息后，以新文本消息发送至指定会话（非原生转发）"
                "share_video_link" -> "向指定会话分享一个视频链接卡片"
                "get_message_info" -> "读取指定会话内一条消息的基本元数据"
                "search_contacts" -> "按关键词查询最多 50 位好友"
                "search_groups" -> "按关键词查询最多 50 个群聊"
                "list_contacts_by_label" -> "读取指定标签下最多 50 位好友的 ID"
                "share_contact" -> "发送指定联系人名片"
                "list_official_accounts" -> "读取最多 50 个公众号的 ID 和名称"
                "hide_conversation" -> "隐藏指定会话（不删除消息）"
                "revoke_message" -> "撤回指定会话中自己发送的一条消息"
                "send_pat" -> "向指定会话中的指定联系人发送拍一拍"
                "get_group_member" -> "读取指定群聊中一位成员的显示名称"
                "add_contact_label" -> "为指定好友增加一个已有标签"
                "remove_contact_label" -> "移除指定好友的一个已有标签"
                else -> "未知请求"
            })
            args["conversation_id"]?.let { appendLine("会话 ID：${it.jsonPrimitive.content}") }
            args["keyword"]?.let { appendLine("搜索词：${it.jsonPrimitive.content}") }
            args["after_msg_id"]?.let { appendLine("消息游标：${it.jsonPrimitive.content}") }
            for (key in listOf("enabled", "label_name", "url", "title", "message_id", "steps", "delay_seconds", "contact_id", "music_data_url", "source_conversation_id")) {
                args[key]?.let { appendLine("$key: ${it.jsonPrimitive.content}") }
            }
            args["voice_name"]?.let { appendLine("新名称：${it.jsonPrimitive.content}") }
            args["voice_id"]?.let {
                val id = it.jsonPrimitive.content
                appendLine("语音包：${LocalMcpVoiceLibrary.find(id)?.name ?: "未找到"}")
                appendLine("语音包 ID：$id")
            }
            args["text"]?.let { appendLine("完整发送内容："); append(it.jsonPrimitive.content) }
        }
    }
    private val lock = Any()
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "WeKite-McpBusiness").apply { isDaemon = true }
    }
    private val readGrant = LocalMcpReadGrant()
    private var autoApprovedId: String? = null
    private var active = false
    private var current: Request? = null
    private var phase = ""
    private var result: JsonObject? = null
    private var scheduled: java.util.concurrent.ScheduledFuture<*>? = null
    private fun now() = System.nanoTime()
    private fun expiration() = now() + TimeUnit.SECONDS.toNanos(120)
    private fun state(value: String, id: String? = null) = buildJsonObject {
        put("status", value)
        if (id != null) put("request_id", id)
    }
    private fun clear() { autoApprovedId = null; scheduled?.cancel(false); scheduled = null; current = null; phase = ""; result = null }
    private fun expire() { if (current?.let { now() >= it.expires } == true && phase != "running") clear() }
    fun activate() = synchronized(lock) { clear(); readGrant.clear(); active = true }
    fun deactivate() = synchronized(lock) { active = false; readGrant.clear(); clear() }
    fun hasReadGrant(): Boolean = synchronized(lock) { active && readGrant.active(runCatching { WeApi.selfWxId }.getOrDefault("")) }
    fun revokeReadGrant() = synchronized(lock) {
        readGrant.clear()
        if (autoApprovedId != null && current?.id == autoApprovedId) clear()
    }
    fun grantReadAndApprove(id: String) = synchronized(lock) {
        expire()
        val req = current ?: return@synchronized
        if (!active || req.id != id || phase != "pending" || WeApi.selfWxId != req.account) return@synchronized
        val target = req.args["conversation_id"]?.jsonPrimitive?.content.orEmpty()
        if (readGrant.issue(req.account, target, req.name)) {
            autoApprovedId = id
            approve(id)
        }
    }
    fun pending(): Request? = synchronized(lock) { expire(); current?.takeIf { active && phase == "pending" } }

    fun call(name: String, args: JsonObject): JsonObject = synchronized(lock) {
        expire()
        if (!active) return@synchronized state("unavailable")
        if (current?.let { runCatching { WeApi.selfWxId }.getOrDefault("") != it.account } == true) clear()
        if (name == "get_capabilities") return@synchronized buildJsonObject {
            put("status", "completed")
            putJsonObject("readiness") {
                put("database", WeDatabaseApi.isReady)
                put("conversation", WeConversationApi.isActive)
                put("message", WeMessageApi.isActive)
                put("labels", WeContactLabelApi.isActive)
                put("read_workflow", true)
                put("one_shot_scheduler", true)
            }
            put("note", "Feature readiness is not per-method or device compatibility verification.")
        }
        if (name == "get_request_status" || name == "cancel_request") {
            val id = args["request_id"]!!.jsonPrimitive.content
            val req = current
            if (req?.id != id) return@synchronized state("not_found")
            if (name == "get_request_status") return@synchronized state(phase, id)
            if (phase == "running" && req.name !in setOf("run_read_workflow", "schedule_read_workflow"))
                return@synchronized state("already_running", id)
            if (phase in setOf("pending", "scheduled", "running")) {
                scheduled?.cancel(false)
                scheduled = null
                current = req.copy(expires = expiration())
                phase = "cancelled"
                result = state("cancelled", id)
            }
            return@synchronized state(phase, id)
        }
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
        if (readGrant.consume(account, args["conversation_id"]?.jsonPrimitive?.content.orEmpty(), name)) {
            autoApprovedId = req.id
            approve(req.id)
            return@synchronized state(phase, req.id)
        }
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
            if ((candidate.name in setOf("send_image", "send_file", "send_video", "send_sticker", "send_voice", "voice_info", "voice_library_import")) != (attachment != null)) return
            phase = if (candidate.name == "schedule_read_workflow") "scheduled" else "running"
            candidate
        }
        val delay = req.args["delay_seconds"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
        val task = executor.schedule({
            val canRun = synchronized(lock) {
                val allowed = active && current?.id == req.id && now() < req.expires && phase in setOf("scheduled", "running")
                if (allowed) phase = "running"
                allowed
            }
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
                if (active && current?.id == req.id && phase == "running") {
                    scheduled = null
                    current = req.copy(expires = expiration())
                    // Keep status polling consistent with the terminal result.
                    phase = out.getValue("status").jsonPrimitive.content
                    result = out
                }
            }
        }, delay, TimeUnit.SECONDS)
        synchronized(lock) {
            if (current?.id == req.id && phase == "scheduled") scheduled = task
            else if (current?.id != req.id || phase == "cancelled") task.cancel(false)
        }
    }

    private fun stillApproved(req: Request): Boolean =
        synchronized(lock) { active && current?.id == req.id && phase == "running" && now() < req.expires } &&
            runCatching { WeApi.selfWxId == req.account }.getOrDefault(false)

    private fun execute(req: Request, attachment: Uri?): JsonElement {
        check(stillApproved(req))
        val target = req.args["conversation_id"]?.jsonPrimitive?.content.orEmpty()
        if (req.name !in setOf("get_account", "voice_info", "voice_codec_capabilities", "voice_library_list", "voice_library_import", "voice_library_delete", "voice_library_rename")) check(WeDatabaseApi.isReady)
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
            "voice_library_list" -> buildJsonArray {
                LocalMcpVoiceLibrary.list().forEach { pack -> addJsonObject {
                    put("voice_id", pack.id)
                    put("name", pack.name)
                    put("duration_ms", pack.durationMs)
                    put("size_bytes", pack.bytes)
                } }
            }
            "voice_library_import" -> {
                val selected = LocalMcpAttachment.stage(attachment ?: error("missing selection"), false)
                try {
                    check(stillApproved(req))
                    val imported = LocalMcpVoiceLibrary.importPack(selected.file, selected.name) { stillApproved(req) }
                    buildJsonObject {
                        put("voice_id", imported.pack.id)
                        put("name", imported.pack.name)
                        put("duration_ms", imported.pack.durationMs)
                        put("size_bytes", imported.pack.bytes)
                        put("transcoded", imported.transcoded)
                        put("duplicate", imported.duplicate)
                        put("source_mime_type", imported.sourceMime)
                    }
                } finally {
                    selected.file.parentFile?.deleteRecursively()
                }
            }
            "voice_library_rename" -> buildJsonObject {
                check(stillApproved(req))
                val pack = LocalMcpVoiceLibrary.rename(
                    req.args.getValue("voice_id").jsonPrimitive.content,
                    req.args.getValue("voice_name").jsonPrimitive.content
                ) ?: error("voice pack rename failed")
                put("voice_id", pack.id)
                put("name", pack.name)
            }
            "voice_library_delete" -> buildJsonObject {
                check(stillApproved(req))
                put("deleted", LocalMcpVoiceLibrary.delete(req.args.getValue("voice_id").jsonPrimitive.content))
            }
            "voice_library_send" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val pack = LocalMcpVoiceLibrary.find(req.args.getValue("voice_id").jsonPrimitive.content)
                    ?: error("voice pack not found")
                check(stillApproved(req))
                val duration = pack.file.inputStream().buffered().use(LocalMcpAmr::durationMs)
                val queued = WeMessageApi.sendVoice(target, pack.file.absolutePath, duration)
                put("queued", queued)
                put("duration_ms", duration)
                put("delivery_confirmed", false)
            }
            "voice_info" -> {
                val selected = LocalMcpAttachment.stage(attachment ?: error("missing selection"), false)
                try {
                    check(stillApproved(req))
                    LocalMcpAttachment.audioInfo(selected.file)
                } finally {
                    selected.file.parentFile?.deleteRecursively()
                }
            }
            "voice_codec_capabilities" -> buildJsonObject {
                putJsonArray("audio_decoders") {
                    LocalMcpAudioTranscoder.audioDecoders().forEach { add(JsonPrimitive(it)) }
                }
                put("amr_nb_encoder_available", LocalMcpAudioTranscoder.hasAmrNbEncoder())
                put("target_sample_rate_hz", 8_000)
                put("target_channels", 1)
                put("target_bitrate_bps", 12_200)
                put("max_duration_ms", 60_000)
            }
            "send_image", "send_file", "send_video", "send_sticker", "send_voice" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val selected = LocalMcpAttachment.stage(attachment ?: error("missing selection"), req.name in setOf("send_image", "send_sticker"), req.name == "send_video")
                var accepted = false
                try {
                    check(synchronized(lock) { active && current?.id == req.id && now() < req.expires })
                    check(WeApi.selfWxId == req.account)
                    accepted = if (req.name == "send_voice") {
                        check(stillApproved(req))
                        val directDuration = runCatching { LocalMcpAttachment.voiceDurationMs(selected.file) }.getOrNull()
                        var convertedFile: java.io.File? = null
                        val voiceFile: java.io.File
                        val duration: Int
                        if (directDuration != null) {
                            voiceFile = selected.file
                            duration = directDuration
                            put("transcoded", false)
                        } else {
                            val destination = java.io.File.createTempFile("voice-converted-", ".amr", selected.file.parentFile)
                            val conversion = LocalMcpAudioTranscoder.convertToAmrNb(selected.file, destination)
                            convertedFile = destination
                            voiceFile = destination
                            duration = conversion.durationMs
                            put("transcoded", true)
                            put("source_mime_type", conversion.sourceMime)
                            put("encoder", conversion.encoderName)
                            put("output_bytes", conversion.outputBytes)
                        }
                        try {
                            check(stillApproved(req))
                            val submitted = WeMessageApi.sendVoice(target, voiceFile.absolutePath, duration)
                            put("duration_ms", duration)
                            put("delivery_confirmed", false)
                            submitted
                        } finally {
                            convertedFile?.delete()
                        }
                    } else if (req.name == "send_image") {
                        WeMessageApi.sendImage(target, selected.file.absolutePath)
                    } else if (req.name == "send_sticker") {
                        WeMessageApi.sendSticker(target, selected.file.absolutePath)
                    } else if (req.name == "send_video") {
                        WeMessageApi.sendVideo(target, selected.file.absolutePath)
                    } else {
                        WeMessageApi.sendFile(target, selected.file.absolutePath, selected.name)
                    }
                    put("queued", accepted)
                } finally {
                    if (!accepted) selected.file.parentFile?.deleteRecursively()
                }
            }
            "list_conversations" -> WeDatabaseApi.rawQuery(
                "SELECT username, conversationTime, unReadCount FROM rconversation ORDER BY conversationTime DESC LIMIT 50"
            ).use { cursor -> buildJsonArray {
                while (cursor.moveToNext()) addJsonObject {
                    put("conversation_id", cursor.getString(0).orEmpty())
                    put("time_ms", cursor.getLong(1))
                    put("unread_count", cursor.getInt(2))
                }
            } }
            "get_conversation_settings" -> buildJsonObject {
                check(WeConversationApi.isActive)
                check(WeConversationApi.getConversationByTalker(target) != null)
                put("pinned", WeConversationApi.isPinned(target))
                put("muted", WeConversationApi.isDnd(target))
            }
            "mark_read" -> buildJsonObject {
                check(WeConversationApi.isActive)
                put("applied", WeConversationApi.markAsRead(target))
            }
            "set_pinned", "set_dnd" -> buildJsonObject {
                check(WeConversationApi.isActive)
                check(WeConversationApi.getConversationByTalker(target) != null)
                val enabled = req.args["enabled"]!!.jsonPrimitive.content == "true"
                if (req.name == "set_pinned") WeConversationApi.setPinned(target, enabled)
                else WeConversationApi.setDnd(target, enabled)
                val observed = if (req.name == "set_pinned") WeConversationApi.isPinned(target) else WeConversationApi.isDnd(target)
                put("requested", enabled)
                put("observed", observed)
                put("state_matches", observed == enabled)
                put("server_confirmed", false)
            }
            "list_labels" -> buildJsonArray {
                check(WeContactLabelApi.isActive)
                WeContactLabelApi.getAllLabels().take(50).forEach { label -> addJsonObject {
                    put("id", label.labelId); put("name", label.labelName.take(256))
                } }
            }
            "get_contact_labels" -> buildJsonArray {
                check(WeContactLabelApi.isActive)
                WeContactLabelApi.getLabelNamesForContact(target).take(50).forEach { add(JsonPrimitive(it.take(256))) }
            }
            "create_label" -> buildJsonObject {
                check(WeContactLabelApi.isActive)
                val id = WeContactLabelApi.createLabel(req.args["label_name"]!!.jsonPrimitive.content)
                put("confirmed", id != null)
                if (id != null) put("label_id", id)
            }
            "share_link" -> buildJsonObject {
                check(WeMessageApi.isActive)
                put("queued", WeMessageApi.shareWebpage(target, req.args["title"]!!.jsonPrimitive.content,
                    "", req.args["url"]!!.jsonPrimitive.content, null))
            }
            "send_quote" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val id = req.args["message_id"]!!.jsonPrimitive.content.toLong()
                // Verify both conversation and text type before allowing a quote.
                val exists = WeDatabaseApi.rawQuery(
                    "SELECT 1 FROM message WHERE msgId = ? AND talker = ? AND type = 1 LIMIT 1",
                    arrayOf<Any>(id, target)
                ).use { it.moveToFirst() }
                check(exists && stillApproved(req))
                put("queued", WeMessageApi.sendQuoteMsgByMsgId(target, id, req.args["text"]!!.jsonPrimitive.content))
            }
            "run_read_workflow", "schedule_read_workflow" -> {
                val steps = LocalMcpWorkflow.parse(req.args["steps"]!!.jsonPrimitive.content) ?: error("invalid steps")
                LocalMcpWorkflow.run(steps, { stillApproved(req) }) { step ->
                    execute(req.copy(name = step, args = buildJsonObject { put("conversation_id", target) }), null)
                }
            }
            "get_contact" -> buildJsonObject {
                val contact = WeDatabaseApi.getFriend(target) ?: error("contact unavailable")
                put("id", contact.wxId)
                put("name", contact.displayName.take(256))
            }
            "get_group" -> buildJsonObject {
                val group = WeDatabaseApi.getGroup(target) ?: error("group unavailable")
                put("id", group.wxId)
                put("name", group.displayName.take(256))
            }
            "share_contact" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val card = WeDatabaseApi.getFriend(req.args["contact_id"]!!.jsonPrimitive.content) ?: error("contact unavailable")
                check(stillApproved(req))
                put("queued", WeMessageApi.sendShareCard(target, card.wxId))
            }
            "list_official_accounts" -> buildJsonArray {
                WeDatabaseApi.getOfficialAccounts().take(50).forEach { item -> addJsonObject {
                    put("id", item.wxId); put("name", item.nickname.take(256))
                } }
            }
            "hide_conversation" -> buildJsonObject {
                check(WeConversationApi.isActive && stillApproved(req))
                check(WeConversationApi.getConversationByTalker(target) != null)
                put("applied", WeConversationApi.hideConversation(target))
            }
            "revoke_message" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val id = req.args.getValue("message_id").jsonPrimitive.content.toLong()
                val own = WeDatabaseApi.rawQuery(
                    "SELECT 1 FROM message WHERE msgId = ? AND talker = ? AND isSend = 1 LIMIT 1",
                    arrayOf<Any>(id, target)
                ).use { it.moveToFirst() }
                check(own && stillApproved(req))
                put("accepted", WeMessageApi.revokeMsgByMsgId(id))
                put("server_confirmed", false)
            }
            "send_pat" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val person = req.args.getValue("contact_id").jsonPrimitive.content
                if (target.endsWith("@chatroom")) {
                    check(WeDatabaseApi.getChatroomSyncState(target)?.memberIds?.contains(person) == true)
                } else {
                    check(person == target && WeDatabaseApi.getFriend(person) != null)
                }
                check(stillApproved(req))
                put("queued", WeMessageApi.sendPat(target, person))
            }
            "get_group_member" -> buildJsonObject {
                val member = req.args.getValue("contact_id").jsonPrimitive.content
                check(WeDatabaseApi.getChatroomSyncState(target)?.memberIds?.contains(member) == true)
                put("id", member)
                put("name", WeDatabaseApi.getGroupMemberDisplayName(target, member).take(256))
            }
            "add_contact_label", "remove_contact_label" -> buildJsonObject {
                check(WeContactLabelApi.isActive)
                check(WeDatabaseApi.getFriend(target) != null)
                val label = req.args.getValue("label_name").jsonPrimitive.content
                check(WeContactLabelApi.getAllLabels().any { it.labelName == label })
                val before = WeContactLabelApi.getLabelNamesForContact(target)
                val desired = if (req.name == "add_contact_label") (before + label).distinct()
                    else before.filterNot { it == label }
                check(stillApproved(req))
                if (before.toSet() != desired.toSet()) WeContactLabelApi.modifyLabel(target, desired)
                val observed = WeContactLabelApi.getLabelNamesForContact(target)
                put("state_matches", observed.toSet() == desired.toSet())
                put("server_confirmed", false)
            }
            "search_contacts" -> buildJsonArray {
                val keyword = req.args.getValue("keyword").jsonPrimitive.content
                WeDatabaseApi.getFriends().asSequence().filter {
                    it.wxId.contains(keyword, ignoreCase = true) || it.displayName.contains(keyword, ignoreCase = true)
                }.take(50).forEach { item -> addJsonObject {
                    put("id", item.wxId); put("name", item.displayName.take(256))
                } }
            }
            "search_groups" -> buildJsonArray {
                val keyword = req.args.getValue("keyword").jsonPrimitive.content
                WeDatabaseApi.getGroups().asSequence().filter {
                    it.wxId.contains(keyword, ignoreCase = true) || it.displayName.contains(keyword, ignoreCase = true)
                }.take(50).forEach { item -> addJsonObject {
                    put("id", item.wxId); put("name", item.displayName.take(256))
                } }
            }
            "list_contacts_by_label" -> buildJsonArray {
                check(WeContactLabelApi.isActive)
                val label = req.args.getValue("label_name").jsonPrimitive.content
                check(WeContactLabelApi.getAllLabels().any { it.labelName == label })
                val friends = WeDatabaseApi.getFriends().map { it.wxId }.toHashSet()
                WeContactLabelApi.getContactsByLabelName(label).asSequence()
                    .filter { it in friends }.distinct().take(50).forEach { add(JsonPrimitive(it)) }
            }
            "share_music" -> buildJsonObject {
                check(WeMessageApi.isActive && stillApproved(req))
                put("queued", WeMessageApi.shareMusic(target,
                    req.args.getValue("title").jsonPrimitive.content, "",
                    req.args.getValue("url").jsonPrimitive.content,
                    req.args.getValue("music_data_url").jsonPrimitive.content, null))
            }
            "get_message_info" -> buildJsonObject {
                val id = req.args.getValue("message_id").jsonPrimitive.content.toLong()
                WeDatabaseApi.rawQuery(
                    "SELECT msgId, type, createTime, isSend FROM message WHERE msgId = ? AND talker = ? LIMIT 1",
                    arrayOf<Any>(id, target)
                ).use { cursor ->
                    check(cursor.moveToFirst())
                    put("id", cursor.getLong(0).toString())
                    put("type", cursor.getInt(1))
                    put("time_ms", cursor.getLong(2))
                    put("outgoing", cursor.getInt(3) != 0)
                }
            }
            "forward_text_copy" -> buildJsonObject {
                check(WeMessageApi.isActive)
                val source = req.args.getValue("source_conversation_id").jsonPrimitive.content
                val id = req.args.getValue("message_id").jsonPrimitive.content.toLong()
                val expected = req.args.getValue("text").jsonPrimitive.content
                val original = WeDatabaseApi.rawQuery(
                    "SELECT content FROM message WHERE msgId = ? AND talker = ? AND type = 1 LIMIT 1",
                    arrayOf<Any>(id, source)
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                check(original == expected && stillApproved(req))
                put("queued", WeMessageApi.sendText(target, expected))
                put("native_forward", false)
            }
            "share_video_link" -> buildJsonObject {
                check(WeMessageApi.isActive && stillApproved(req))
                put("queued", WeMessageApi.shareVideo(target,
                    req.args.getValue("title").jsonPrimitive.content, "",
                    req.args.getValue("url").jsonPrimitive.content, null))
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
