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
        Spec("request_result", "Poll an approved request; completed results are returned once", listOf("request_id"))
    )
    fun contains(name: String?) = specs.any { it.name == name }
    fun schemas() = specs.map { spec ->
        buildJsonObject {
            put("name", spec.name)
            put("description", spec.description)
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
                "conversation_id" -> text.matches(Regex("[A-Za-z0-9_@.-]{1,128}"))
                "request_id" -> text.matches(Regex("[a-f0-9-]{36}"))
                "text" -> text.isNotBlank() && text.length <= 1000
                "keyword" -> text.isNotBlank() && text.length <= 128
                "after_msg_id" -> text == "start" || (text.matches(Regex("[0-9]{1,19}")) && (text.toLongOrNull() ?: -1L) >= 0L)
                else -> false
            }
        } && (name != "list_group_members" || args["conversation_id"]!!.jsonPrimitive.content.endsWith("@chatroom"))
    }
}
