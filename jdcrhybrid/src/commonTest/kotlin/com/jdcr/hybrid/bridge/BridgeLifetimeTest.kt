@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.core.OwnerThread
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.DocumentSession
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BridgeLifetimeTest {
    private class Channel : BridgeChannel {
        lateinit var receive: (String) -> Unit
        var closes = 0
        override fun bind(receive: (String) -> Unit) { this.receive = receive }
        override fun send(raw: String) = true
        override fun close() { closes++ }
        fun frame(type: String, session: String = "current") {
            receive("""{"v":1,"type":"$type","session":"$session","method":"read","id":"1"}""")
        }
    }

    @Test
    fun onlyCurrentPeerCanCloseAndReleaseBothDirections() = runTest {
        val channel = Channel()
        val transport = MessageTransport(channel, "current", 15_000)
        val incoming = Job()
        transport.bind { it.task = incoming }
        channel.frame("close")
        channel.frame("hello")
        channel.frame("call")
        val pending = List(2) { async(start = CoroutineStart.UNDISPATCHED) { transport.callJs("read") } }
        channel.frame("close", "previous")
        assertTrue(pending.all { it.isActive })
        assertTrue(incoming.isActive)
        channel.frame("close")
        channel.frame("close")
        val closed = JsReply.Failure(JsErrorCode.BRIDGE_CLOSED)
        pending.forEach { assertEquals(closed, it.await()) }
        assertTrue(incoming.isCancelled)
        assertEquals(closed, transport.callJs("read"))
        assertFalse(transport.emitEvent("tick"))
        transport.close()
        assertEquals(1, channel.closes)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun pendingHandshakeSharesQuotaAcrossCallersAndReusesReplacedKey() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val document = Document(PageRequest("https://local", bridgeEnable = true), dispatcher)
        val session = DocumentSession(
            document, MessageTransport(Channel(), "current", 15_000), JsRouter(),
            OwnerThread(dispatcher), { null }, { _, error -> throw error },
        )
        fun request(key: String? = null) = async(start = CoroutineStart.UNDISPATCHED) {
            session.callJs("read", JsonNull, key)
        }
        try {
            val old = request("title")
            val others = List(BridgeProtocol.MAX_CALLS - 1) { request() }
            val busy = JsReply.Failure(JsErrorCode.BRIDGE_BUSY)
            assertEquals(busy, request().await())
            val replacement = request("title")
            old.join()
            assertTrue(old.isCancelled)
            assertTrue(replacement.isActive)
            assertEquals(busy, request("other").await())
            others.first().cancelAndJoin()
            assertTrue(request("other").isActive)
            assertEquals(busy, request().await())
            assertEquals(0L, testScheduler.currentTime)
        } finally {
            session.close(IllegalStateException("ended"))
        }
    }
}
