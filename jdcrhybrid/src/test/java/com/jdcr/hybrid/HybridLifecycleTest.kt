package com.jdcr.hybrid

import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.engine.NavigationListener
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.preload.PreloadManager
import com.jdcr.hybrid.router.JsModule
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor

class HybridLifecycleTest {
    private val plain = PageRequest("local")
    private val editor = plain.copy(bridgeEnable = true)

    @Test
    fun identicalRequestsOnTwoEnginesAreIndependent() = verify {
        val first = create()
        val second = create()
        first.load(editor)
        val document = second.load(editor)
        first.destroy()
        assertSame(document, second.document)
        assertEquals(0, engine.destroyCount)
    }

    @Test
    fun sameUrlReloadRejectsLateCallbacksAndStaleWaiters() = verify {
        val hybrid = create()
        val first = hybrid.load(plain)
        val stale = engine.listener
        stale.onPageFinished("local")
        first.awaitReady()
        val second = hybrid.load(plain)
        stale.onPageFailed("local", Exception())
        assertSame(second, hybrid.document)
        assertTrue(runCatching { first.awaitReady() }.isFailure)
        assertNull(withTimeoutOrNull(20) { second.awaitReady() })
        engine.listener.onPageFinished("local")
        second.awaitReady()
    }

    @Test
    fun preloadingSharesHandshakeButNotWaiterCancellation() = verify {
        val first = pool.preload("a", editor)!!
        assertSame(first, pool.preload("a", editor))
        engine.listener.onPageFinished("local")
        assertNull(withTimeoutOrNull(20) { first.awaitReady() })
        val hybrid = pool.acquire("a", editor)
        assertSame(first, hybrid.document)
        assertFalse(hybrid.emitEvent("hello"))
        bridge.ready.complete(Unit)
        first.awaitReady()
        assertTrue(hybrid.emitEvent("hello"))
        assertEquals(1, engine.loads)
        assertNotSame(hybrid, pool.acquire("a", editor))
    }

    @Test
    fun disablingPreloadDiscardsOnlyUnclaimedPages() = verify {
        pool.preload("a", editor)
        val owned = pool.acquire("a", editor)
        pool.preload("b", editor)
        val forgotten = engine
        pool.enabled = false
        assertFalse(owned.isDestroyed)
        assertEquals(1, forgotten.destroyCount)
        assertNull(pool.preload("c", plain))
        assertSame(forgotten, engine)
        val fresh = pool.acquire("c", plain)
        pool.close()
        pool.close()
        assertFalse(fresh.isDestroyed)
        assertTrue(runCatching { pool.acquire("d", editor) }.isFailure)
    }

    @Test
    fun sameKeyWithDifferentPolicyDoesNotReusePage() = verify {
        pool.preload("a", editor)
        val old = engine
        pool.acquire("a", editor.copy(allowedMethods = emptySet()))
        assertEquals(1, old.destroyCount)
        assertNotSame(old, engine)
    }

    @Test
    fun capacityExpiryAndClaimAreIndependent() = verify {
        val small = PreloadManager(this, 1, 50, dispatcher)
        try {
            small.preload("a", editor)
            val old = engine
            small.preload("b", editor)
            assertEquals(1, old.destroyCount)
            val owned = small.acquire("b", editor)
            small.preload("b", editor)
            val next = engine
            delay(100)
            assertEquals(1, next.destroyCount)
            assertFalse(owned.isDestroyed)
        } finally {
            small.close()
        }
    }

    @Test
    fun failedPreloadIsEvictedAndCanRetry() = verify {
        val first = pool.preload("a", plain)!!
        val failed = engine
        engine.listener.onPageFailed("local", IllegalStateException("offline"))
        assertTrue(runCatching { first.awaitReady() }.isFailure)
        val second = pool.preload("a", plain)
        assertNotSame(first, second)
        assertEquals(1, failed.destroyCount)
    }

    @Test
    fun transferValidatesTargetAndProtectsAgainstLateRelease() = verify {
        val hybrid = create()
        val doc = hybrid.load(editor)
        val a = Host()
        val b = Host()
        val lease = hybrid.attach(a)
        assertSame(lease, hybrid.attach(a))
        assertTrue(runCatching { hybrid.attach(b) }.isFailure)
        assertTrue(runCatching { hybrid.transfer(Host(available = false)) }.isFailure)
        assertFalse(lease.isReleased)
        val next = hybrid.transfer(b)
        lease.release()
        assertTrue(hybrid.isAttached)
        assertTrue(lease.isReleased)
        assertSame(doc, hybrid.document)
        assertEquals(1, a.unbound)
        next.release()
        next.release()
        assertEquals(1, b.unbound)
        assertFalse(hybrid.isAttached)
    }

    @Test
    fun timeoutCanRetryOnSameHostAndEngine() = verify {
        val hybrid = create()
        val lease = hybrid.attach(Host())
        val doc = hybrid.load(plain.copy(startupTimeoutMs = 20))
        assertTrue(runCatching { doc.awaitReady() }.isFailure)
        assertNull(hybrid.document)
        val retry = hybrid.load(editor)
        bridge.ready.complete(Unit)
        retry.awaitReady()
        assertEquals(2, engine.loads)
        assertFalse(lease.isReleased)
    }

    @Test
    fun unsupportedBridgeOrDisallowedUrlPreservesCurrentPage() = verify {
        val hybrid = JdcrHybrid(
            HybridBackend(Engine(), allowRequest = { it.url == "local" }),
            dispatcher = dispatcher
        )
        val doc = hybrid.load(plain)
        assertTrue(runCatching { hybrid.load(editor) }.isFailure)
        assertTrue(runCatching { hybrid.load(PageRequest("other")) }.isFailure)
        assertSame(doc, hybrid.document)
        hybrid.destroy()
    }

    @Test
    fun transferCancelsOldHostCallOnly() = verify {
        val hybrid = create()
        val a = hybrid.attach(Host())
        val doc = hybrid.load(editor)
        bridge.ready.complete(Unit)
        doc.awaitReady()
        val pending = async { a.callJs("read") }
        bridge.called.await()
        val b = hybrid.transfer(Host())
        pending.join()
        assertTrue(pending.isCancelled)
        bridge.reply.complete(JsReply.Success())
        assertEquals(JsReply.Success(), b.callJs("read"))
        assertEquals(0, bridge.closeCount)
    }

    @Test
    fun changingModeEndsInFlightCallButKeepsHost() = verify {
        val hybrid = create()
        val lease = hybrid.attach(Host())
        hybrid.load(editor)
        bridge.ready.complete(Unit)
        val pending = async { lease.callJs("read") }
        bridge.called.await()
        hybrid.load(plain)
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals(1, bridge.closeCount)
        assertFalse(lease.isReleased)
        assertFalse(hybrid.emitEvent("event"))
        assertEquals(JsReply.Failure("JS_BRIDGE_DISABLED"), lease.callJs("read"))
    }

    @Test
    fun hostCallbackCancelledOnTransferWhileDocumentCallbackCompletes() = verify {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val global = JsModule("work", mapOf("read" to {
            gate.await()
            JsReply.Success(JsonPrimitive("draft"))
        }))
        val screen = JsModule("ui", mapOf("photo" to {
            started.complete(Unit)
            awaitCancellation()
        }))
        router = JsRouter(global)
        val hybrid = create()
        hybrid.load(editor)
        hybrid.attach(Host(JsRouter(screen)))
        val photo = bridge.request("ui.photo")
        val content = bridge.request("work.read")
        started.await()
        hybrid.transfer(Host())
        gate.complete(Unit)
        assertEquals("CALL_CANCELLED", (photo.await() as JsReply.Failure).code)
        assertEquals(JsReply.Success(JsonPrimitive("draft")), content.await())
    }

    @Test
    fun methodPolicyAndNotifyArePerDocument() = verify {
        var count = 0
        router = JsRouter(JsModule("editor", mapOf("ready" to { count++; JsReply.Success() })))
        val hybrid = create()
        hybrid.load(editor.copy(allowedMethods = emptySet()))
        assertEquals(
            "METHOD_DENIED",
            (bridge.request("editor.ready").await() as JsReply.Failure).code
        )
        val old = bridge
        hybrid.load(editor)
        old.receive(JsCall("editor.ready", JsonNull))
        bridge.receive(JsCall("editor.ready", JsonNull))
        assertEquals(JsReply.Success(), bridge.request("editor.ready").await())
        assertEquals(2, count)
    }

    @Test
    fun routerHandlesDuplicatesErrorsAndTimeouts() = verify {
        val module = JsModule(
            "demo", mapOf(
                "slow" to { awaitCancellation() },
                "invalid" to { error("bad data") }
            ))
        assertTrue(runCatching { JsRouter(module, module) }.isFailure)
        val routes = JsRouter(module, timeoutMs = 20)
        assertEquals("40004", (routes.dispatch("missing") as JsReply.Failure).code)
        assertEquals("50001", (routes.dispatch("demo.slow") as JsReply.Failure).code)
        assertEquals("50002", (routes.dispatch("demo.invalid") as JsReply.Failure).code)
    }

    @Test
    fun rendererInvalidationAndReentrantReleaseCleanUpOnce() = verify {
        val hybrid = create()
        val host = Host(releaseDuringBind = true)
        assertTrue(runCatching { hybrid.attach(host) }.isFailure)
        assertEquals(1, host.unbound)
        val lease = hybrid.attach(Host())
        hybrid.load(editor)
        engine.invalidated?.invoke()
        hybrid.destroy()
        assertTrue(lease.isReleased)
        assertEquals(1, engine.destroyCount)
        assertEquals(1, bridge.closeCount)
    }

    @Test
    fun finishedDocumentIsEvictedAfterRendererLoss() = verify {
        val prepared = pool.preload("a", editor)!!
        bridge.ready.complete(Unit)
        prepared.awaitReady()
        val invalid = engine
        engine.invalidated?.invoke()
        prepared.awaitEnd()
        val acquired = pool.acquire("a", editor)
        assertNotSame(prepared, acquired.document)
        assertEquals(1, invalid.destroyCount)
    }

    @Test
    fun permissionsAreSnapshottedAtLoad() = verify {
        val methods = mutableSetOf<String>()
        val hybrid = create()
        hybrid.load(editor.copy(allowedMethods = methods))
        methods.add("work.export")
        assertEquals(
            "METHOD_DENIED",
            (bridge.request("work.export").await() as JsReply.Failure).code
        )
    }

    @Test
    fun cancellingOneCallerDoesNotCancelTheHostOrPage() = verify {
        val hybrid = create()
        val lease = hybrid.attach(Host())
        val document = hybrid.load(editor)
        bridge.ready.complete(Unit)
        val request = async { lease.callJs("read") }
        bridge.called.await()
        request.cancel()
        request.join()
        assertSame(document, hybrid.document)
        assertFalse(lease.isReleased)
        bridge.reply.complete(JsReply.Success())
        assertEquals(JsReply.Success(), lease.callJs("read"))
    }

    @Test
    fun documentCallStartsOffscreenAndSurvivesTransfer() = verify {
        val hybrid = create()
        hybrid.load(editor)
        val result = async { hybrid.callJs("config") }
        bridge.ready.complete(Unit)
        bridge.called.await()
        hybrid.attach(Host())
        hybrid.transfer(Host())
        bridge.reply.complete(JsReply.Success(JsonPrimitive(42)))
        assertEquals(JsReply.Success(JsonPrimitive(42)), result.await())
    }

    @Test
    fun documentCallEndsOnReloadEvenWhenUrlMatches() = verify {
        val hybrid = create()
        assertEquals(JsReply.Failure("NO_DOCUMENT"), hybrid.callJs("read"))
        hybrid.load(editor)
        val old = bridge
        old.ready.complete(Unit)
        val result = async { hybrid.callJs("read") }
        old.called.await()
        hybrid.load(editor)
        result.join()
        assertTrue(result.isCancelled)
        old.reply.complete(JsReply.Success())
        assertFalse(bridge.reply.isCompleted)
    }

    private fun verify(block: suspend Fixture.() -> Unit) = runBlocking {
        withTimeout(3000) {
            val fixture = Fixture(this)
            try {
                fixture.block()
            } finally {
                fixture.close()
            }
        }
    }

    private class Fixture(scope: CoroutineScope) : HybridFactory, CoroutineScope by scope {
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val pool = PreloadManager(this, dispatcher = dispatcher)
        private val instances = mutableListOf<JdcrHybrid>()
        lateinit var engine: Engine
        lateinit var bridge: Bridge
        var router = JsRouter()

        override fun create(): JdcrHybrid {
            engine = Engine()
            val backend = HybridBackend(engine, createTransport = { Bridge().also { bridge = it } })
            return JdcrHybrid(backend, router, dispatcher).also { instances.add(it) }
        }

        fun close() {
            pool.close()
            instances.forEach { it.destroy() }
        }
    }

    private class Host(
        override val router: JsRouter? = null,
        val available: Boolean = true,
        val releaseDuringBind: Boolean = false
    ) : HybridHost {
        var unbound = 0
        override fun checkAvailable(engine: WebEngine) = check(available)
        override fun isSameTarget(other: HybridHost) = other === this
        override fun bind(engine: WebEngine, lease: HostLease): () -> Unit {
            if (releaseDuringBind) lease.release()
            return { unbound++ }
        }
    }

    private class Engine : WebEngine {
        var loads = 0
        var destroyCount = 0
        var invalidated: (() -> Unit)? = null
        lateinit var listener: NavigationListener
        override fun loadUrl(url: String, listener: NavigationListener) {
            loads++
            this.listener = listener
        }

        override fun stopLoading() = Unit
        override fun setActive(active: Boolean) = Unit
        override fun setOnInvalidatedListener(listener: (() -> Unit)?) {
            invalidated = listener
        }

        override fun destroy() {
            destroyCount++
        }
    }

    private class Bridge : JsTransport {
        val ready = CompletableDeferred<Unit>()
        val called = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<JsReply>()
        var closeCount = 0
        lateinit var receive: (JsCall) -> Unit
        override fun bind(onCall: (JsCall) -> Unit) {
            receive = onCall
        }

        fun request(method: String): CompletableDeferred<JsReply> {
            val result = CompletableDeferred<JsReply>()
            receive(JsCall(method, JsonNull) { result.complete(it) })
            return result
        }

        override suspend fun awaitBridgeReady() = ready.await()
        override suspend fun callJs(method: String, payload: JsonElement): JsReply {
            called.complete(Unit)
            return reply.await()
        }

        override fun emitEvent(name: String, payload: JsonElement) = true
        override fun close() {
            closeCount++
        }
    }
}
