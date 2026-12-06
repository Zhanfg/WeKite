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
    @Test fun rejectsNonStringProtocolVersion() {
        for (version in listOf("123", "true", "null", "{}")) {
            val response = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":$version}}""")
            assertEquals(-32602, response["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }
    @Test fun rejectsNonStringToolName() {
        for (name in listOf("123", "true", "null", "{}")) {
            val response = call("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":$name}}""")
            assertEquals(-32602, response["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }
    @Test fun helpResourceAndPromptAreAvailable() {
        val resources = call("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}""")
        assertEquals(1, resources["result"]!!.jsonObject["resources"]!!.jsonArray.size)
        val guide = call("""{"jsonrpc":"2.0","id":2,"method":"resources/read","params":{"uri":"wekite://help/connection"}}""")
        assertEquals(1, guide["result"]!!.jsonObject["contents"]!!.jsonArray.size)
        assertEquals(-32602, call("""{"jsonrpc":"2.0","id":3,"method":"resources/read","params":{"uri":"file:///private"}}""")["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val prompts = call("""{"jsonrpc":"2.0","id":4,"method":"prompts/list"}""")
        assertEquals(1, prompts["result"]!!.jsonObject["prompts"]!!.jsonArray.size)
        assertNotNull(call("""{"jsonrpc":"2.0","id":5,"method":"prompts/get","params":{"name":"reviewed_wechat_operation"}}""")["result"])
    }
    @Test fun additionalOperationsValidateExactArguments() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("list_official_accounts", buildJsonObject {}))
        assertTrue(tools.valid("hide_conversation", buildJsonObject { put("conversation_id", "wxid_test") }))
        assertTrue(tools.valid("revoke_message", buildJsonObject { put("conversation_id", "wxid_test"); put("message_id", "42") }))
        assertFalse(tools.valid("revoke_message", buildJsonObject { put("conversation_id", "wxid_test"); put("message_id", "-1") }))
        assertFalse(tools.valid("send_pat", buildJsonObject { put("conversation_id", "wxid_test") }))
        assertTrue(tools.valid("send_pat", buildJsonObject { put("conversation_id", "wxid_test"); put("contact_id", "wxid_test") }))
    }
    @Test fun groupMemberAndLabelEditsAreScoped() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        fun member(target: String) = buildJsonObject {
            put("conversation_id", target); put("contact_id", "wxid_member")
        }
        assertTrue(tools.valid("get_group_member", member("123@chatroom")))
        assertFalse(tools.valid("get_group_member", member("wxid_test")))
        val label = buildJsonObject { put("conversation_id", "wxid_test"); put("label_name", "work") }
        assertTrue(tools.valid("add_contact_label", label))
        assertTrue(tools.valid("remove_contact_label", label))
        assertFalse(tools.valid("add_contact_label", buildJsonObject { put("conversation_id", "wxid_test") }))
        val schemas = tools.schemas().associateBy { it["name"]!!.jsonPrimitive.content }
        assertEquals(false, schemas.getValue("remove_contact_label")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertEquals(true, schemas.getValue("get_group_member")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
    }
    @Test fun stickerAndMusicRequireSafeArguments() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("send_sticker", buildJsonObject { put("conversation_id", "wxid_test") }))
        assertFalse(tools.valid("send_sticker", buildJsonObject {
            put("conversation_id", "wxid_test"); put("path", "/private")
        }))
        fun music(url: String) = buildJsonObject {
            put("conversation_id", "wxid_test"); put("title", "test")
            put("url", "https://example.com/music"); put("music_data_url", url)
        }
        assertTrue(tools.valid("share_music", music("https://example.com/audio")))
        assertFalse(tools.valid("share_music", music("file:///private")))
        assertFalse(tools.valid("share_music", music("https://user@example.com/audio")))
    }
    @Test fun discoveryRequiresBoundedQuery() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        for (name in listOf("search_contacts", "search_groups")) {
            assertTrue(tools.valid(name, buildJsonObject { put("keyword", "test") }))
            assertFalse(tools.valid(name, buildJsonObject { put("keyword", "") }))
            assertFalse(tools.valid(name, buildJsonObject { put("keyword", "x".repeat(129)) }))
        }
        assertTrue(tools.valid("list_contacts_by_label", buildJsonObject { put("label_name", "work") }))
        assertFalse(tools.valid("list_contacts_by_label", buildJsonObject {}))
    }
    @Test fun voiceAndForwardingAreScoped() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("send_voice", buildJsonObject { put("conversation_id", "wxid_test") }))
        assertFalse(tools.valid("send_voice", buildJsonObject {
            put("conversation_id", "wxid_test"); put("path", "/private")
        }))
        fun forward(source: String, text: String) = buildJsonObject {
            put("conversation_id", "wxid_target"); put("source_conversation_id", source)
            put("message_id", "42"); put("text", text)
        }
        assertTrue(tools.valid("forward_text_copy", forward("wxid_source", "hello")))
        assertFalse(tools.valid("forward_text_copy", forward("", "hello")))
        assertFalse(tools.valid("forward_text_copy", forward("wxid_source", "")))
        assertTrue(tools.valid("get_message_info", buildJsonObject {
            put("conversation_id", "wxid_test"); put("message_id", "42")
        }))
        assertFalse(tools.valid("get_message_info", buildJsonObject {
            put("conversation_id", "wxid_test"); put("message_id", "0")
        }))
        assertFalse(tools.valid("share_video_link", buildJsonObject {
            put("conversation_id", "wxid_test"); put("title", "test"); put("url", "file:///private")
        }))
    }
    @Test fun amrFrameDurationAndLimits() {
        val parser = com.github.wekite.features.items.system.servers.LocalMcpAmr
        val magic = "#!AMR\n".toByteArray(Charsets.US_ASCII)
        val frame = byteArrayOf(4) + ByteArray(12)
        fun parse(bytes: ByteArray) = parser.durationMs(bytes.inputStream())
        assertEquals(20, parse(magic + frame))
        assertEquals(40, parse(magic + frame + frame))
        assertEquals(60_000, parse(magic + ByteArray(3000 * frame.size) { frame[it % frame.size] }))
        assertThrows(IllegalArgumentException::class.java) { parse(magic) }
        assertThrows(IllegalArgumentException::class.java) { parse(magic + frame.copyOf(4)) }
        assertThrows(IllegalArgumentException::class.java) { parse(magic + byteArrayOf(0x84.toByte())) }
        assertThrows(IllegalStateException::class.java) { parse(magic + byteArrayOf(76)) }
        assertThrows(IllegalArgumentException::class.java) { parse(magic + ByteArray(3001 * frame.size) { frame[it % frame.size] }) }
        assertThrows(IllegalArgumentException::class.java) { parse("#!AMR-WB\n".toByteArray() + frame) }
    }
    @Test fun audioInfoOnlyAcceptsPhoneSelection() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("voice_info", buildJsonObject {}))
        assertFalse(tools.valid("voice_info", buildJsonObject { put("path", "/private") }))
        assertFalse(tools.valid("voice_info", buildJsonObject { put("uri", "content://example/audio") }))
    }
    @Test fun pcmResamplerProducesExpectedAmrInputRate() {
        val resampler = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 480_000)
        resampler.append(8_000, FloatArray(160) { 0.5f })
        assertEquals(160, resampler.sampleCount())
        assertEquals(320, resampler.toByteArray().size)
        assertEquals(0x00, resampler.toByteArray()[0].toInt() and 0xff)
        assertEquals(0x40, resampler.toByteArray()[1].toInt() and 0xff)

        val sixteen = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 480_000)
        sixteen.append(16_000, FloatArray(320))
        assertEquals(160, sixteen.sampleCount())

        val fortyEight = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 480_000)
        fortyEight.append(48_000, FloatArray(960))
        assertEquals(160, fortyEight.sampleCount())

        val fortyFour = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 480_000)
        fortyFour.append(44_100, FloatArray(441))
        assertEquals(80, fortyFour.sampleCount())
    }
    @Test fun pcmResamplerEnforcesDurationAndStableRate() {
        val bounded = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 160)
        assertThrows(IllegalArgumentException::class.java) { bounded.append(8_000, FloatArray(161)) }
        val stable = com.github.wekite.features.items.system.servers.LocalMcpAudioTranscoder.PcmResampler(8_000, 480_000)
        stable.append(16_000, FloatArray(160))
        assertThrows(IllegalArgumentException::class.java) { stable.append(48_000, FloatArray(160)) }
    }
    @Test fun voiceCodecDiscoveryIsReadOnlyAndHasNoCallerPaths() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("voice_codec_capabilities", buildJsonObject {}))
        assertFalse(tools.valid("voice_codec_capabilities", buildJsonObject { put("path", "/private") }))
        val schema = tools.schemas().associateBy { it["name"]!!.jsonPrimitive.content }
        assertEquals(true, schema.getValue("voice_codec_capabilities")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertEquals(false, schema.getValue("send_voice")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
    }
    @Test fun voiceLibraryToolsAreScopedAndTyped() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        val id = "12345678-1234-1234-1234-123456789abc"
        assertTrue(tools.valid("voice_library_list", buildJsonObject {}))
        assertTrue(tools.valid("voice_library_import", buildJsonObject {}))
        assertFalse(tools.valid("voice_library_import", buildJsonObject { put("path", "/private") }))
        assertTrue(tools.valid("voice_library_delete", buildJsonObject { put("voice_id", id) }))
        assertFalse(tools.valid("voice_library_delete", buildJsonObject { put("voice_id", "../../private") }))
        assertTrue(tools.valid("voice_library_send", buildJsonObject {
            put("conversation_id", "wxid_test"); put("voice_id", id)
        }))
        assertFalse(tools.valid("voice_library_send", buildJsonObject {
            put("conversation_id", "wxid_test"); put("voice_id", "invalid")
        }))
        val schemas = tools.schemas().associateBy { it["name"]!!.jsonPrimitive.content }
        assertTrue(schemas.getValue("voice_library_list")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertFalse(schemas.getValue("voice_library_import")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertFalse(schemas.getValue("voice_library_delete")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertFalse(schemas.getValue("voice_library_send")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
    }
    @Test fun voicePackRenameAndFingerprint() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        val id = "12345678-1234-1234-1234-123456789abc"
        fun rename(name: String) = buildJsonObject {
            put("voice_id", id); put("voice_name", name)
        }
        assertTrue(tools.valid("voice_library_rename", rename("测试 voice-1")))
        assertFalse(tools.valid("voice_library_rename", rename("../private")))
        assertFalse(tools.valid("voice_library_rename", rename(" ")))
        assertFalse(tools.valid("voice_library_rename", rename("x".repeat(49))))
        val library = com.github.wekite.features.items.system.servers.LocalMcpVoiceLibrary
        assertEquals("voice", library.sanitizeName("   "))
        assertEquals("a_b", library.sanitizeName("a/b"))
        val dir = java.nio.file.Files.createTempDirectory("voice-test").toFile()
        try {
            val first = java.io.File(dir, "one.amr").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val second = java.io.File(dir, "two.amr").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertArrayEquals(library.fingerprint(first), library.fingerprint(second))
            second.writeBytes(byteArrayOf(1, 2, 4))
            assertFalse(library.fingerprint(first).contentEquals(library.fingerprint(second)))
        } finally { dir.deleteRecursively() }
        val schemas = tools.schemas().associateBy { it["name"]!!.jsonPrimitive.content }
        assertFalse(schemas.getValue("voice_library_rename")["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
    }
    @Test fun privacyCountersMeasureOnlyValidIntervals() {
        val meter = com.github.wekite.features.items.system.servers.LocalPrivacyTraffic
        fun sample(time: Long, tx: Long, rx: Long) =
            com.github.wekite.features.items.system.servers.LocalPrivacyTraffic.Sample(time, tx, rx)
        val start = sample(1_000, 100, 200)
        val delta = meter.compare(start, sample(4_000, 140, 270))!!
        assertEquals(3_000L, delta.elapsedMs)
        assertEquals(40L, delta.txBytes)
        assertEquals(70L, delta.rxBytes)
        assertEquals(0L, meter.compare(start, start)!!.txBytes)
        assertNull(meter.compare(start, sample(4_000, -1, 270)))
        assertNull(meter.compare(start, sample(4_000, 99, 270)))
        assertNull(meter.compare(start, sample(4_000, 140, 199)))
        assertNull(meter.compare(start, sample(999, 140, 270)))
        assertNull(meter.compare(sample(0, -1, 0), start))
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
        assertEquals(56, result["result"]!!.jsonObject["tools"]!!.jsonArray.size)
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
    @Test fun attachmentRejectsCallerPath() {
        val result = LocalMcpProtocol.handle("""{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"send_file","arguments":{"conversation_id":"wxid_test","path":"/data/private"}}}""", "test",
            business = { _, _ -> error("must not execute") })!!
        assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
    @Test fun newToolsValidateArguments() {
        val valid = listOf(
            "list_unread" to buildJsonObject {},
            "search_messages" to buildJsonObject { put("conversation_id", "wxid_test"); put("keyword", "hello") },
            "poll_new_messages" to buildJsonObject { put("conversation_id", "wxid_test"); put("after_msg_id", "42") },
            "send_image" to buildJsonObject { put("conversation_id", "wxid_test") },
            "send_file" to buildJsonObject { put("conversation_id", "wxid_test") }
        )
        valid.forEach { (name, args) ->
            assertTrue(com.github.wekite.features.items.system.servers.LocalMcpBusinessTools.valid(name, args))
        }
    }
    @Test fun cursorRejectsNegativeAndOverflow() {
        for (cursor in listOf("-1", "999999999999999999999", "NaN")) {
            assertFalse(com.github.wekite.features.items.system.servers.LocalMcpBusinessTools.valid(
                "poll_new_messages", buildJsonObject { put("conversation_id", "wxid_test"); put("after_msg_id", cursor) }))
        }
    }
    @Test fun workflowRejectsWritesAndDuplicates() {
        val parser = com.github.wekite.features.items.system.servers.LocalMcpWorkflow
        assertNull(parser.parse("get_messages,send_text"))
        assertNull(parser.parse("get_messages,get_messages"))
        assertEquals(listOf("get_messages", "get_contact_labels"), parser.parse("get_messages,get_contact_labels"))
    }
    @Test fun workflowStopsOnFailureAndCancellation() {
        val engine = com.github.wekite.features.items.system.servers.LocalMcpWorkflow
        val steps = listOf("get_messages", "get_contact_labels", "get_conversation_settings")
        var count = 0
        val failed = engine.run(steps, { true }) {
            count++
            if (count == 2) error("failed")
            JsonPrimitive("ok")
        }
        assertEquals(2, count)
        assertEquals("failed", failed["workflow_status"]!!.jsonPrimitive.content)
        assertEquals(1, failed["steps"]!!.jsonArray.size)
        val cancelled = engine.run(steps, { false }) { error("must not run") }
        assertEquals("cancelled", cancelled["workflow_status"]!!.jsonPrimitive.content)
    }
    @Test fun automationArgumentValidation() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertTrue(tools.valid("set_pinned", buildJsonObject { put("conversation_id", "wxid_test"); put("enabled", "true") }))
        assertFalse(tools.valid("set_pinned", buildJsonObject { put("conversation_id", "wxid_test"); put("enabled", "yes") }))
        assertFalse(tools.valid("share_link", buildJsonObject { put("conversation_id", "wxid_test"); put("url", "file:///private"); put("title", "test") }))
        assertFalse(tools.valid("run_read_workflow", buildJsonObject { put("conversation_id", "wxid_test"); put("steps", "send_text") }))
    }
    @Test fun schedulerBoundsAndReadOnly() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        fun args(delay: String, steps: String = "get_messages") = buildJsonObject {
            put("conversation_id", "wxid_test"); put("steps", steps); put("delay_seconds", delay)
        }
        assertTrue(tools.valid("schedule_read_workflow", args("1")))
        assertTrue(tools.valid("schedule_read_workflow", args("60")))
        assertFalse(tools.valid("schedule_read_workflow", args("0")))
        assertFalse(tools.valid("schedule_read_workflow", args("61")))
        assertFalse(tools.valid("schedule_read_workflow", args("10", "send_text")))
    }
    @Test fun jobControlIsNotAnonymous() {
        val result = call("""{"jsonrpc":"2.0","id":15,"method":"tools/call","params":{"name":"cancel_request","arguments":{"request_id":"12345678-1234-1234-1234-123456789abc"}}}""")
        assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
    @Test fun grantIsExactBoundedAndRevocable() {
        var now = 0L
        val grant = com.github.wekite.features.items.system.servers.LocalMcpReadGrant { now }
        assertFalse(grant.issue("a", "c", "send_text"))
        assertTrue(grant.issue("a", "c", "get_messages"))
        assertFalse(grant.consume("a", "other", "get_messages"))
        assertFalse(grant.consume("a", "c", "get_contact"))
        repeat(10) { assertTrue(grant.consume("a", "c", "get_messages")) }
        assertFalse(grant.consume("a", "c", "get_messages"))
        assertTrue(grant.issue("a", "c", "get_messages"))
        now = java.util.concurrent.TimeUnit.MINUTES.toNanos(10)
        assertFalse(grant.consume("a", "c", "get_messages"))
        assertTrue(grant.issue("a", "c", "get_messages"))
        assertFalse(grant.consume("other", "c", "get_messages"))
        assertFalse(grant.consume("a", "c", "get_messages"))
        assertTrue(grant.issue("a", "c", "get_messages"))
        grant.clear()
        assertFalse(grant.consume("a", "c", "get_messages"))
    }
    @Test fun extraToolsRejectInvalidTargetsAndPaths() {
        val tools = com.github.wekite.features.items.system.servers.LocalMcpBusinessTools
        assertFalse(tools.valid("get_group", buildJsonObject { put("conversation_id", "wxid_test") }))
        assertTrue(tools.valid("get_group", buildJsonObject { put("conversation_id", "123@chatroom") }))
        assertFalse(tools.valid("send_video", buildJsonObject { put("conversation_id", "wxid_test"); put("path", "/private") }))
        assertTrue(tools.valid("share_contact", buildJsonObject { put("conversation_id", "wxid_test"); put("contact_id", "wxid_friend") }))
    }
}
