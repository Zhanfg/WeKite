package com.github.wekite

import com.github.wekite.features.items.chat.aichat.AiEndpoint
import com.github.wekite.features.items.chat.aichat.AutoReplyDecision
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AiReplyPrototypeTest {
    @Test fun endpoints() {
        assertEquals("https://example.com/v1/systemone", AiEndpoint.resolve("https://example.com/", "/v1/systemone"))
        assertEquals("https://example.com/api/v1/systemone", AiEndpoint.resolve("https://example.com/api/v1/", "/v1/systemone"))
        assertEquals("https://example.com/v1/chat/completions", AiEndpoint.resolve("https://example.com/v1", "/v1/chat/completions"))
        assertEquals("https://example.com/custom/systemone", AiEndpoint.resolve("https://example.com/custom/systemone/", "/v1/systemone"))
        assertEquals("http://127.0.0.1:8080/v1/systemone", AiEndpoint.resolve("http://127.0.0.1:8080", "/v1/systemone"))
        for (raw in listOf("http://example.com", "https://u:p@example.com", "https://example.com/v1?token=x", "not a URL")) {
            assertEquals("", AiEndpoint.resolve(raw, "/v1/systemone"))
        }
    }

    @Test fun replySelection() {
        val candidates = listOf("第一条", "第二条")
        assertEquals("第一条", AutoReplyDecision.choose(candidates, false, null, false))
        assertEquals("第二条", AutoReplyDecision.choose(candidates, true, 1, false))
        assertNull(AutoReplyDecision.choose(candidates, true, null, true))
        assertNull(AutoReplyDecision.choose(candidates, true, null, false))
        assertNull(AutoReplyDecision.choose(candidates, true, 3, false))
        assertNull(AutoReplyDecision.choose(emptyList(), false, null, false))
    }
}
