package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.android.bridge.TrustedOrigin
import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class MessageTransportTest {
    private class Channel : BridgeChannel {
        val sent = mutableListOf<JsonObject>()
        lateinit var receive: (String) -> Unit
        var closes = 0
        var fail = false
        override fun bind(receive: (String) -> Unit) {
            this.receive = receive
        }

        override fun send(raw: String): Boolean {
            if (fail) return false
            sent.add(Json.parseToJsonElement(raw) as JsonObject)
            return true
        }

        override fun close() {
            closes++
        }

        fun frame(type: String, id: String = "1", session: String = "new", value: Int = 1) {
            receive("""{"session":"$session","v":1,"type":"$type","method":"work.read","id":"$id","value":$value}""")
        }
    }

    private val channel = Channel()
    private val calls = mutableListOf<JsCall>()
    private val transport = MessageTransport(channel, "new", 1000).apply { bind { calls.add(it) } }

    @Test
    fun invalidInputAndLateCallsDoNotReachTheChannel() = runBlocking {
        channel.frame("hello")
        assertEquals(JsReply.Failure("INVALID_METHOD"), transport.callJs(" "))
        assertFalse(transport.emitEvent(" "))
        transport.close()
        assertEquals(JsReply.Failure("BRIDGE_UNAVAILABLE"), transport.callJs("read"))
        assertEquals(1, channel.sent.size)
    }

    @Test
    fun invalidAndStaleFramesNeverDispatch() {
        channel.frame("call")
        assertFalse(transport.emitEvent("hello"))
        channel.receive("""{"type":"hello","v":2}""")
        assertTrue(channel.sent.isEmpty())
        channel.frame("hello")
        channel.frame("call", session = "old")
        channel.receive("""{"type":"call","v":1,"id":1}""")
        channel.receive("invalid")
        channel.receive("[".repeat(50000))
        channel.receive(" ".repeat(BridgeProtocol.MAX_CHARS + 1))
        assertTrue(calls.isEmpty())
        channel.frame("notify")
        assertNull(calls.single().reply)
        assertTrue(transport.emitEvent("hello"))
    }

    @Test
    fun replayAndDuplicateRepliesAreIgnored() {
        channel.frame("hello")
        repeat(2) { channel.frame("call") }
        val call = calls.single()
        call.reply!!(JsReply.Success())
        call.reply!!(JsReply.Failure("LATE"))
        channel.frame("call")
        assertEquals(1, calls.size)
        assertEquals(2, channel.sent.size)
        assertEquals(JsonNull, channel.sent.last()["value"])
    }

    @Test
    fun peerCanCancelPendingWorkWithoutALateReply() {
        channel.frame("hello")
        channel.frame("call")
        val task = Job()
        calls.single().task = task
        channel.frame("cancel")
        assertTrue(task.isCancelled)
        calls.single().reply!!(JsReply.Success())
        assertEquals(1, channel.sent.size)
    }

    @Test
    fun outOfOrderRepliesMatchTheCorrectCaller() = runBlocking {
        channel.frame("hello")
        val a = async(start = CoroutineStart.UNDISPATCHED) { transport.callJs("one") }
        val b = async(start = CoroutineStart.UNDISPATCHED) { transport.callJs("two") }
        channel.frame("result", "native-2", value = 2)
        channel.frame("result", "native-1", session = "old", value = 3)
        channel.frame("result", "native-1")
        assertEquals(JsReply.Success(JsonPrimitive(1)), a.await())
        assertEquals(JsReply.Success(JsonPrimitive(2)), b.await())
    }

    @Test
    fun timeoutCancelsRemoteAndDropsLateReply() = runBlocking {
        val bridge = MessageTransport(channel, "new", 20)
        bridge.bind {}
        channel.frame("hello")
        val result = bridge.callJs("slow")
        assertEquals(JsErrorCode.METHOD_REPLY_TIMEOUT, (result as JsReply.Failure).code)
        assertEquals("cancel", channel.sent.last().text("type"))
        channel.frame("result", "native-1")
        bridge.close()
    }

    @Test
    fun oversizedRepliesAndChannelErrorsAreExplicit() = runBlocking {
        channel.frame("hello")
        channel.frame("call")
        val large = JsonPrimitive("a".repeat(BridgeProtocol.MAX_CHARS))
        calls.single().reply!!(JsReply.Success(large))
        assertEquals("REPLY_TOO_LARGE", channel.sent.last().text("error"))
        assertFalse(transport.emitEvent("payload", large))
        assertEquals(JsReply.Failure("MESSAGE_TOO_LARGE"), transport.callJs("payload", large))
        channel.fail = true
        assertFalse(transport.emitEvent("event"))
        assertEquals(JsReply.Failure("SEND_FAILED"), transport.callJs("test"))
    }

    @Test
    fun pendingLimitsAndCloseReleaseBothDirections() = runBlocking {
        withTimeout(2000) {
            channel.frame("hello")
            val waiting = List(BridgeProtocol.MAX_CALLS) {
                channel.frame("call", (it + 1).toString())
                async(start = CoroutineStart.UNDISPATCHED) { transport.callJs("wait") }
            }
            channel.frame("call", "999")
            assertEquals("BRIDGE_BUSY", channel.sent.last().text("error"))
            assertEquals(JsReply.Failure("BRIDGE_BUSY"), transport.callJs("extra"))
            transport.close()
            transport.close()
            waiting.forEach { it.join(); assertTrue(it.isCancelled) }
            assertEquals(1, channel.closes)
            channel.frame("notify")
            assertEquals(BridgeProtocol.MAX_CALLS, calls.size)
        }
    }

    @Test
    fun noImplicitDowngradeForRequiredWebMessage() {
        assertEquals(BridgeMode.WEB_MESSAGE, BridgeMode.AUTO.forLocalAssets(true))
        assertEquals(BridgeMode.JS_INTERFACE, BridgeMode.AUTO.forLocalAssets(false))
        assertTrue(runCatching { BridgeMode.WEB_MESSAGE.forLocalAssets(false) }.isFailure)
        assertEquals(BridgeMode.JS_INTERFACE, BridgeMode.JS_INTERFACE.forLocalAssets(true))
    }

    @Test
    fun originRequiresExactSchemeHostAndPort() {
        val origin = TrustedOrigin("https://editor.example:443")
        assertTrue(origin.matches("https://EDITOR.example/"))
        listOf(
            "*",
            "null",
            "http://editor.example",
            "https://*.example",
            "https://editor.example:8443",
            "https://editor.example.evil.net",
            "https://user@editor.example",
            "https://editor.example/a"
        ).forEach { assertFalse(it, origin.matches(it)) }
        assertTrue(runCatching { TrustedOrigin("*") }.isFailure)
    }
}
