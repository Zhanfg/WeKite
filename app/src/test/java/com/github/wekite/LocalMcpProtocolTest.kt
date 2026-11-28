package com.github.wekite

import com.github.wekite.features.items.system.servers.LocalMcpProtocol
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LocalMcpProtocolTest {
    private fun call(body: String) = LocalMcpProtocol.handle(body, "test")!!
    @Test fun initializeNegotiates() {
        val result = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        assertEquals("2025-06-18", result["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
    }
    @Test fun listsOnlyStatus() {
        val result = call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val tools = result["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        assertEquals("module_status", tools[0].jsonObject["name"]!!.jsonPrimitive.content)
    }
    @Test fun statusCallWorks() {
        val result = call("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"module_status","arguments":{}}}""")
        assertEquals(false, result["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
    }
    @Test fun unknownToolDenied() {
        val result = call("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"send_message"}}""")
        assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
    @Test fun notificationHasNoBody() {
        assertNull(LocalMcpProtocol.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", "test"))
    }
    @Test fun malformedJsonRejected() {
        assertEquals(-32700, call("{")["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
    @Test fun invalidArgumentsRejected() {
        val result = call("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"module_status","arguments":{"extra":true}}}""")
        assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
}
