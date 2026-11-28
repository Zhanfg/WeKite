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
    @Test fun listsOnlyDiagnostics() {
        val result = call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val tools = result["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(2, tools.size)
        assertEquals(setOf("module_status", "host_info"), tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet())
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
    @Test fun hostInfoUsesProvider() {
        val result = LocalMcpProtocol.handle("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"host_info"}}""", "test") { "host-test" }!!
        assertEquals("host-test", result["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }
    @Test fun authenticatedBusinessListsTools() {
        val result = LocalMcpProtocol.handle("""{"jsonrpc":"2.0","id":7,"method":"tools/list"}""", "test",
            business = { _, _ -> buildJsonObject {} })!!
        assertEquals(9, result["result"]!!.jsonObject["tools"]!!.jsonArray.size)
    }
    @Test fun anonymousBusinessDenied() {
        assertEquals(-32602, call("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"get_account"}}""")["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
    @Test fun validBusinessRequestDelegated() {
        var invoked = false
        val result = LocalMcpProtocol.handle("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"get_messages","arguments":{"conversation_id":"wxid_test"}}}""", "test",
            business = { name, _ -> invoked = name == "get_messages"; buildJsonObject { put("status", "pending") } })!!
        assertTrue(invoked)
        assertNotNull(result["result"])
    }
    @Test fun invalidBusinessArgumentsNeverDelegated() {
        val result = LocalMcpProtocol.handle("""{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"get_messages","arguments":{"conversation_id":"invalid id","sql":"SELECT 1"}}}""", "test",
            business = { _, _ -> error("must not execute") })!!
        assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
}
