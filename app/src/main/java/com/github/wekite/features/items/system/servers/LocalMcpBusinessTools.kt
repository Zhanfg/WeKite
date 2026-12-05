package com.github.wekite.features.items.system.servers

import kotlinx.serialization.json.*

internal object LocalMcpBusinessTools {
    private data class Spec(val name: String, val description: String, val fields: List<String> = emptyList())
    private val specs = listOf(
        Spec("get_account", "Request approval to read the current account ID"),
        Spec("list_contacts", "Request approval to list up to 50 friends"),
        Spec("list_groups", "Request approval to list up to 50 groups"),
        Spec("list_group_members", "Request approval to list up to 50 member IDs", listOf("conversation_id")),
        Spec("get_messages", "Request approval to read up to 20 recent text messages in one conversation", listOf("conversation_id")),
        Spec("send_text", "Request on-device approval to send one text message", listOf("conversation_id", "text")),
        Spec("list_unread", "Request approval to list up to 50 conversations with unread counters"),
        Spec("search_messages", "Search text history in one approved conversation, up to 20 matches", listOf("conversation_id", "keyword")),
        Spec("poll_new_messages", "Poll one approved conversation for incoming text after a cursor; start initializes cursor without reading history", listOf("conversation_id", "after_msg_id")),
        Spec("send_image", "Request user selection and confirmation of one local image", listOf("conversation_id")),
        Spec("send_file", "Request user selection and confirmation of one local file", listOf("conversation_id")),
        Spec("list_conversations", "List up to 50 recent conversations after approval"),
        Spec("get_conversation_settings", "Read pinned and mute state for one conversation", listOf("conversation_id")),
        Spec("mark_read", "Mark one approved conversation as read", listOf("conversation_id")),
        Spec("set_pinned", "Set pin state of one approved conversation", listOf("conversation_id", "enabled")),
        Spec("set_dnd", "Set mute state of one approved conversation", listOf("conversation_id", "enabled")),
        Spec("list_labels", "List up to 50 contact labels after approval"),
        Spec("get_contact_labels", "Read labels for one approved contact", listOf("conversation_id")),
        Spec("create_label", "Create one approved contact label", listOf("label_name")),
        Spec("share_link", "Share one approved HTTPS webpage card", listOf("conversation_id", "url", "title")),
        Spec("send_quote", "Reply to one text message in the approved conversation", listOf("conversation_id", "message_id", "text")),
        Spec("run_read_workflow", "Run 1-3 distinct read steps on one approved conversation; steps is comma-separated get_messages,get_conversation_settings,get_contact_labels", listOf("conversation_id", "steps")),
        Spec("schedule_read_workflow", "After on-device approval, run a bounded read workflow once in 1-60 seconds", listOf("conversation_id", "steps", "delay_seconds")),
        Spec("get_request_status", "Get current request state without consuming its result", listOf("request_id")),
        Spec("cancel_request", "Cancel a pending or scheduled request, or stop between read workflow steps", listOf("request_id")),
        Spec("get_capabilities", "Report current host API readiness; does not read account or chat data"),
        Spec("get_contact", "Read display name and ID for one approved friend", listOf("conversation_id")),
        Spec("get_group", "Read display name and ID for one approved group", listOf("conversation_id")),
        Spec("send_video", "Select and confirm one local video", listOf("conversation_id")),
        Spec("share_contact", "Share one approved contact card", listOf("conversation_id", "contact_id")),
        Spec("list_official_accounts", "List up to 50 subscribed official accounts after approval"),
        Spec("hide_conversation", "Hide one approved conversation without deleting messages", listOf("conversation_id")),
        Spec("revoke_message", "Request revocation of one outgoing message in the approved conversation", listOf("conversation_id", "message_id")),
        Spec("send_pat", "Send one approved pat to a member of the specified conversation", listOf("conversation_id", "contact_id")),
        Spec("get_group_member", "Read one approved group member's display name", listOf("conversation_id", "contact_id")),
        Spec("add_contact_label", "Add one existing label to an approved friend, preserving other labels", listOf("conversation_id", "label_name")),
        Spec("remove_contact_label", "Remove one existing label from an approved friend, preserving other labels", listOf("conversation_id", "label_name")),
        Spec("send_sticker", "Select and approve one local sticker; may fall back to image", listOf("conversation_id")),
        Spec("share_music", "Share one approved music card with HTTPS webpage and media URLs", listOf("conversation_id", "title", "url", "music_data_url")),
        Spec("search_contacts", "Find up to 50 approved friend matches by name or ID", listOf("keyword")),
        Spec("search_groups", "Find up to 50 approved group matches by name or ID", listOf("keyword")),
        Spec("list_contacts_by_label", "List up to 50 approved friend IDs under an existing label", listOf("label_name")),
        Spec("send_voice", "Select and approve one local audio file; valid AMR-NB is sent directly, otherwise supported Android decoders and an AMR-NB encoder are used to convert it; maximum 60 seconds", listOf("conversation_id")),
        Spec("forward_text_copy", "Verify original text then send one approved copy, not native forwarding", listOf("conversation_id", "source_conversation_id", "message_id", "text")),
        Spec("share_video_link", "Share one approved HTTPS video link card", listOf("conversation_id", "title", "url")),
        Spec("get_message_info", "Read metadata for one approved message in a specified conversation", listOf("conversation_id", "message_id")),
        Spec("voice_info", "Select one local audio file on the phone and approve metadata inspection; no audio content is exported"),
        Spec("voice_codec_capabilities", "List local Android audio decoders and report AMR-NB encoder availability"),
        Spec("voice_library_list", "List up to 100 locally imported WeChat voice packs"),
        Spec("voice_library_import", "Select and import one local audio file into the private voice library; convert to AMR-NB if needed"),
        Spec("voice_library_rename", "Rename one approved local voice pack without changing its ID", listOf("voice_id", "voice_name")),
        Spec("voice_library_delete", "Delete one voice pack from the private local library", listOf("voice_id")),
        Spec("voice_library_send", "Send one saved voice pack to an approved WeChat conversation", listOf("conversation_id", "voice_id")),
        Spec("request_result", "Poll an approved request; completed results are returned once", listOf("request_id"))
    )
    fun contains(name: String?) = specs.any { it.name == name }
    fun schemas() = specs.map { spec ->
        buildJsonObject {
            put("name", spec.name)
            put("description", spec.description)
            val writes = setOf("send_voice", "voice_library_import", "voice_library_rename", "voice_library_delete", "voice_library_send", "forward_text_copy", "share_video_link", "send_sticker", "share_music", "send_text", "send_image", "send_file", "send_video", "share_contact",
                "share_link", "send_quote", "send_pat", "mark_read", "set_pinned", "set_dnd",
                "create_label", "hide_conversation", "revoke_message", "add_contact_label", "remove_contact_label")
            val controls = setOf("run_read_workflow", "schedule_read_workflow", "cancel_request", "request_result")
            putJsonObject("annotations") {
                put("readOnlyHint", spec.name !in writes && spec.name !in controls)
                put("destructiveHint", spec.name in writes || spec.name == "cancel_request")
                put("openWorldHint", spec.name in writes)
            }
            putJsonObject("inputSchema") {
                put("type", "object")
                putJsonObject("properties") {
                    spec.fields.forEach { field -> putJsonObject(field) { put("type", "string") } }
                }
                putJsonArray("required") { spec.fields.forEach { add(JsonPrimitive(it)) } }
                put("additionalProperties", false)
            }
        }
    }
    fun valid(name: String, args: JsonObject): Boolean {
        val spec = specs.firstOrNull { it.name == name } ?: return false
        if (args.keys != spec.fields.toSet()) return false
        return args.all { (key, value) ->
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@all false
            when (key) {
                "conversation_id", "contact_id", "source_conversation_id" -> text.matches(Regex("[A-Za-z0-9_@.-]{1,128}"))
                "request_id", "voice_id" -> runCatching { java.util.UUID.fromString(text).toString() == text }.getOrDefault(false)
                "text" -> text.isNotBlank() && text.length <= 1000
                "keyword" -> text.isNotBlank() && text.length <= 128
                "after_msg_id" -> text == "start" || (text.matches(Regex("[0-9]{1,19}")) && (text.toLongOrNull() ?: -1L) >= 0L)
                "enabled" -> text == "true" || text == "false"
                "voice_name" -> text.isNotBlank() && text.length <= 48 && text.matches(Regex("[\\p{L}\\p{N} _-]+"))
                "label_name" -> text.isNotBlank() && text.length <= 32 && text.none { it.isISOControl() }
                "title" -> text.isNotBlank() && text.length <= 128 && text.none { it.isISOControl() }
                "message_id" -> (text.toLongOrNull() ?: 0L) > 0 && text.matches(Regex("[0-9]{1,19}"))
                "url", "music_data_url" -> text.length <= 2048 && runCatching {
                    val uri = java.net.URI(text)
                    uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
                }.getOrDefault(false)
                "steps" -> LocalMcpWorkflow.parse(text) != null
                "delay_seconds" -> text.matches(Regex("[0-9]{1,2}")) && (text.toIntOrNull() ?: 0) in 1..60
                else -> false
            }
        } && (name !in setOf("list_group_members", "get_group", "get_group_member") || args["conversation_id"]!!.jsonPrimitive.content.endsWith("@chatroom"))
    }
}
