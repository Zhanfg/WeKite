package com.github.wekite.features.items.system.servers

import java.util.concurrent.TimeUnit

/** Process-local grant for one read tool, one account and one conversation. Caller holds business lock. */
internal class LocalMcpReadGrant(private val clock: () -> Long = System::nanoTime) {
    private data class Grant(val account: String, val conversation: String, val tool: String,
        val expires: Long, val remaining: Int)
    private var grant: Grant? = null
    companion object {
        val eligible = setOf("get_messages", "get_conversation_settings", "get_contact_labels", "get_contact", "get_group")
    }
    fun issue(account: String, conversation: String, tool: String): Boolean {
        if (account.isBlank() || conversation.isBlank() || tool !in eligible) return false
        grant = Grant(account, conversation, tool, clock() + TimeUnit.MINUTES.toNanos(10), 10)
        return true
    }
    fun consume(account: String, conversation: String, tool: String): Boolean {
        val value = grant ?: return false
        if (clock() >= value.expires || value.account != account || value.remaining <= 0) {
            clear()
            return false
        }
        if (value.conversation != conversation || value.tool != tool) return false
        grant = value.copy(remaining = value.remaining - 1)
        return true
    }
    fun clear() { grant = null }
    fun active(account: String): Boolean {
        val value = grant ?: return false
        if (value.account != account || clock() >= value.expires || value.remaining <= 0) {
            clear()
            return false
        }
        return true
    }
}
