package com.github.wekite.features.items.system.servers

import kotlinx.serialization.json.*

/** Stateless, deliberately narrow MCP smoke-test protocol. No host data access. */
internal object LocalMcpProtocol {
    private val versions = setOf("2025-03-26", "2025-06-18", "2025-11-25")
    private val json = Json { ignoreUnknownKeys = true }

    fun supports(version: String): Boolean = version in versions

    private fun error(id: JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }

    /** Null means a notification: HTTP transport returns 202 without a body. */
    fun handle(body: String, versionName: String): JsonObject? {
        val parsed = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            return error(JsonNull, -32700, "Parse error")
        }
        val request = parsed as? JsonObject ?: return error(JsonNull, -32600, "Invalid Request")
        val id = request["id"]
        if (id != null && (id !is JsonPrimitive || id is JsonNull || id.booleanOrNull != null && !id.isString)) {
            return error(JsonNull, -32600, "Invalid Request")
        }
        val method = (request["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (request["jsonrpc"] != JsonPrimitive("2.0") || method == null) {
            return error(id ?: JsonNull, -32600, "Invalid Request")
        }
        if (id == null) return null
        val params = request["params"] as? JsonObject
        if (request.containsKey("params") && params == null) return error(id, -32602, "Invalid params")
        val result = when (method) {
            "initialize" -> {
                val requested = (params?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull
                if (requested == null) return error(id, -32602, "Missing protocolVersion")
                buildJsonObject {
                    put("protocolVersion", if (supports(requested)) requested else "2025-11-25")
                    putJsonObject("capabilities") { putJsonObject("tools") {} }
                    putJsonObject("serverInfo") {
                        put("name", "WeKite Local MCP Preview")
                        put("version", versionName)
                    }
                }
            }
            "ping" -> buildJsonObject {}
            "tools/list" -> buildJsonObject {
                putJsonArray("tools") {
                    addJsonObject {
                        put("name", "module_status")
                        put("description", "Return local MCP preview status, without account or chat data.")
                        putJsonObject("inputSchema") {
                            put("type", "object")
                            putJsonObject("properties") {}
                            put("additionalProperties", false)
                        }
                        putJsonObject("annotations") {
                            put("readOnlyHint", true)
                            put("destructiveHint", false)
                            put("openWorldHint", false)
                        }
                    }
                }
            }
            "tools/call" -> {
                if (params?.get("name") != JsonPrimitive("module_status"))
                    return error(id, -32602, "Unknown tool")
                val arguments = params?.get("arguments")
                if (arguments != null && arguments != buildJsonObject {})
                    return error(id, -32602, "module_status takes no arguments")
                buildJsonObject {
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", "WeKite MCP preview is running; no chat/account access enabled.")
                        }
                    }
                    put("isError", false)
                }
            }
            else -> return error(id, -32601, "Method not found")
        }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
    }
}
