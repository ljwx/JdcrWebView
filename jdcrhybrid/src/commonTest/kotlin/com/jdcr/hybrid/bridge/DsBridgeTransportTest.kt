package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.bridge.dsbridge.DsBridgePort
import com.jdcr.hybrid.bridge.dsbridge.DsBridgeTransport
import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlin.test.*

class DsBridgeTransportTest {
    private class Port : DsBridgePort {
        lateinit var incoming: (JsCall) -> Unit
        lateinit var reply: (JsReply) -> Unit
        var unbound = 0
        var disposed = 0
        var failCleanup = false
        override fun bind(onReady: (Result<Unit>) -> Unit, onCall: (JsCall) -> Unit): () -> Unit {
            incoming = onCall
            onReady(Result.success(Unit))
            return { unbound++ }
        }

        override fun callHandler(
            method: String,
            payload: JsonElement,
            reply: (JsReply) -> Unit
        ): () -> Unit {
            this.reply = reply
            return {
                disposed++
                if (failCleanup) error("cleanup failure")
            }
        }

        override fun emitEvent(name: String, payload: JsonElement) = true
    }

    @Test
    fun unboundAndInvalidCallsReturnFailures() = runBlocking {
        val bridge = DsBridgeTransport(Port())
        assertEquals(JsReply.Failure("BRIDGE_UNAVAILABLE"), bridge.callJs("read"))
        bridge.bind {}
        assertEquals(JsReply.Failure("INVALID_METHOD"), bridge.callJs(" "))
        assertFalse(bridge.emitEvent(""))
        bridge.close()
        assertEquals(JsReply.Failure("BRIDGE_UNAVAILABLE"), bridge.callJs("read"))
    }

    @Test
    fun callbackAdapterAcceptsOnlyTheFirstReply() = runBlocking {
        val port = Port()
        val bridge = DsBridgeTransport(port)
        bridge.bind {}
        val result = async(start = CoroutineStart.UNDISPATCHED) { bridge.callJs("device.read") }
        port.reply(JsReply.Success())
        port.reply(JsReply.Failure("late"))
        assertEquals(JsReply.Success(), result.await())
        assertEquals(1, port.disposed)
    }

    @Test
    fun unbindCancelsPendingAndIgnoresOldCallbacks() = runBlocking {
        val port = Port()
        val bridge = DsBridgeTransport(port)
        var received = 0
        var replies = 0
        bridge.bind {
            received++
            it.reply?.invoke(JsReply.Success())
            it.reply?.invoke(JsReply.Success())
        }
        val call = JsCall("device.getDeviceInfo", JsonNull) { replies++ }
        port.incoming(call)
        val result = async(start = CoroutineStart.UNDISPATCHED) { bridge.callJs("wait") }
        bridge.close()
        bridge.close()
        port.incoming(call)
        port.reply(JsReply.Success())
        result.join()
        assertTrue(result.isCancelled)
        assertEquals(1, received)
        assertEquals(1, replies)
        assertEquals(1, port.unbound)
        assertEquals(1, port.disposed)
    }

    @Test
    fun cleanupFailureDoesNotChangeSaveOrCancellation() = runBlocking {
        val port = Port().apply { failCleanup = true }
        val bridge = DsBridgeTransport(port)
        bridge.bind {}
        val save = async(start = CoroutineStart.UNDISPATCHED) { bridge.callJs("application.saveWork") }
        port.reply(JsReply.Success())
        assertEquals(JsReply.Success(), save.await())
        val load = async(start = CoroutineStart.UNDISPATCHED) { bridge.callJs("application.loadWork") }
        load.cancel()
        load.join()
        assertTrue(load.isCancelled)
        bridge.close()
        assertEquals(2, port.disposed)
        assertEquals(1, port.unbound)
    }

    @Test
    fun timeoutDisposesPendingCallback() = runBlocking {
        val port = Port()
        val bridge = DsBridgeTransport(port, timeoutMs = 20)
        bridge.bind {}
        val result = bridge.callJs("slow") as JsReply.Failure
        assertEquals(JsErrorCode.METHOD_REPLY_TIMEOUT, result.code)
        assertEquals(1, port.disposed)
        bridge.close()
    }
}
