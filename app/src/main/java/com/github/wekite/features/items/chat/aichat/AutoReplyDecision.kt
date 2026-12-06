package com.github.wekite.features.items.chat.aichat

/** At most one independent candidate. If requested valuation fails or rejects, don't send. */
internal object AutoReplyDecision {
    fun choose(replies: List<String>, valuationRequested: Boolean, index: Int?, rejected: Boolean): String? {
        if (rejected) return null
        if (valuationRequested) return index?.let { replies.getOrNull(it) }
        return replies.firstOrNull()
    }
}
