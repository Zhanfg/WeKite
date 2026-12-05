package com.github.wekite.features.items.system.servers

import kotlinx.serialization.json.*

/** Bounded, read-only, sequential workflow. One explicit approval covers the displayed steps. */
internal object LocalMcpWorkflow {
    private val allowed = setOf("get_messages", "get_conversation_settings", "get_contact_labels")
    fun parse(value: String): List<String>? {
        val steps = value.split(",")
        return steps.takeIf { it.size in 1..3 && it.distinct().size == it.size && it.all(allowed::contains) }
    }
    fun run(steps: List<String>, canContinue: () -> Boolean, execute: (String) -> JsonElement): JsonObject {
        require(parse(steps.joinToString(",")) == steps)
        val results = mutableListOf<JsonObject>()
        for (step in steps) {
            if (!canContinue()) return report("cancelled", results)
            val data = try { execute(step) } catch (_: Exception) { return report("failed", results, step) }
            if (!canContinue()) return report("cancelled", results)
            results += buildJsonObject { put("tool", step); put("data", data) }
        }
        return report("completed", results)
    }
    private fun report(status: String, results: List<JsonObject>, failed: String? = null) = buildJsonObject {
        put("workflow_status", status)
        put("steps", JsonArray(results))
        if (failed != null) put("failed_step", failed)
    }
}
