package com.jdcr.hybrid

import com.jdcr.hybrid.lease.HostLease
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridLifecycleTest {
    @Test
    fun twoInstancesOwnIndependentEnginesEvenWithIdenticalRequests() = verify { first ->
        val second = Fixture(first.dispatcher)
        try {
            first.hybrid.load(page).awaitReady()
            second.hybrid.load(page).awaitReady()
            val firstHost = FakeHost()
            val secondHost = FakeHost()
            first.hybrid.attach(firstHost)
            val secondLease = second.hybrid.attach(secondHost)

            first.hybrid.close()
            assertEquals(1, first.engine.closeCount)
            assertEquals(0, second.engine.closeCount)
            assertTrue(secondLease.isActive)
            assertSame(secondHost, second.engine.host)
        } finally {
            second.hybrid.close()
        }
    }

    @Test
    fun attachingAndTransferringReuseTheDocumentAndAStaleLeaseCannotDetachIt() = verify { f ->
        val loaded = f.hybrid.preload(page)
        val firstHost = FakeHost()
        val first = f.hybrid.attach(firstHost)
        assertEquals(
            "HOST_ALREADY_ATTACHED",
            failure { f.hybrid.attach(FakeHost()) }.message
        )
        val secondHost = FakeHost()
        val second = f.hybrid.transfer(secondHost)
        first.close()
        second.awaitReady()

        assertFalse(first.isActive)
        assertTrue(second.isActive)
        assertEquals(1, firstHost.unbindCount)
        assertSame(secondHost, f.engine.host)
        assertEquals(listOf(page.url), f.engine.urls)
        assertSame(loaded, f.hybrid.preload(page))

        second.close()
        assertEquals(1, secondHost.unbindCount)
        assertEquals(null, f.engine.host)
        assertEquals(0, f.engine.closeCount)
        f.hybrid.attach(FakeHost()).awaitReady()
        assertSame(loaded, f.hybrid.preload(page))
    }

    @Test
    fun navigatingToAnotherUrlKeepsHostAndEngineButReplacesTheBridge() = verify { f ->
        val host = FakeHost()
        val lease = f.hybrid.attach(host)
        val old = f.hybrid.load(page)
        old.awaitReady()
        val newer = f.hybrid.load(help)
        newer.awaitReady()

        assertEquals("DOCUMENT_REPLACED", failure { old.awaitReady() }.message)
        assertEquals(listOf(page.url, help.url), f.engine.urls)
        assertEquals(1, f.engine.stopCount)
        assertEquals(1, f.transports[0].closeCount)
        assertEquals(0, f.transports[1].closeCount)
        assertTrue(lease.isActive)
        assertSame(host, f.engine.host)
        assertEquals(0, host.unbindCount)
        assertEquals(0, f.engine.closeCount)
        assertEquals(JsonPrimitive(2), lease.callJs("test"))
    }

    @Test
    fun explicitReloadUsesFreshDocumentAndLateFailureDoesNotCloseIt() = verify { f ->
        f.hybrid.load(page).awaitReady()
        val previousCallback = f.engine.failures.single()
        val next = f.hybrid.load(page)
        previousCallback("OLD_LOAD_FAILED")
        next.awaitReady()
        assertSame(next, f.hybrid.preload(page))
        assertEquals(2, f.transports.size)
    }

    @Test
    fun replacingDocumentEndsInFlightCallEvenIfOldTransportLaterReplies() = verify { f ->
        val lease = f.hybrid.attach(FakeHost())
        f.hybrid.load(page).awaitReady()
        val previous = f.transports.single()
        previous.delayReply = true
        val call = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { lease.callJs("test") }
        }
        previous.callStarted.await()
        f.hybrid.load(help).awaitReady()
        previous.reply.complete(JsonPrimitive("late"))

        assertEquals("DOCUMENT_REPLACED", call.await().exceptionOrNull()?.message)
        assertTrue(lease.isActive)
        assertEquals(JsonPrimitive(2), lease.callJs("test"))
    }

    @Test
    fun hostTransferEndsOnlyThePreviousHostsCall() = verify { f ->
        val original = f.hybrid.attach(FakeHost())
        f.hybrid.load(page).awaitReady()
        val transport = f.transports.single()
        transport.delayReply = true
        val call = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { original.callJs("test") }
        }
        transport.callStarted.await()
        val next = f.hybrid.transfer(FakeHost())
        transport.delayReply = false

        assertTrue(call.await().isFailure)
        assertEquals(JsonPrimitive(1), next.callJs("test"))
        assertEquals(0, transport.closeCount)
        assertEquals(listOf(page.url), f.engine.urls)
    }

    @Test
    fun cancellingOnePreloadWaiterLeavesSharedHandshakeRunning() = verify { f ->
        f.readyImmediately = false
        val first = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(page) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(page) }
        first.cancelAndJoin()

        val transport = f.transports.single()
        transport.ready.complete(Unit)
        val document = second.await()
        assertSame(document, f.hybrid.preload(page))
        assertEquals(listOf(page.url), f.engine.urls)
        assertEquals(1, transport.awaitCount)
        assertEquals(listOf(true, false), f.engine.visibility)
    }

    @Test
    fun plainPreloadSharesOneNavigationAndWaitsForPageFinished() = verify { f ->
        val first = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(plain) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(plain) }
        yield()
        assertEquals(listOf(plain.url), f.engine.urls)
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)

        val lease = f.hybrid.attach(FakeHost())
        assertEquals("JS_BRIDGE_DISABLED", failure { lease.callJs("test", timeoutMs = 200) }.message)
        f.engine.finishes.single().invoke()
        assertSame(first.await(), second.await())
        lease.awaitReady()
        assertEquals("JS_BRIDGE_DISABLED", failure { lease.callJs("test") }.message)
        assertEquals(0, f.pluginCreations)
        assertTrue(f.transports.isEmpty())
    }

    @Test
    fun switchingModeAtTheSameUrlReplacesOnlyTheDocument() = verify { f ->
        f.readyImmediately = false
        val host = FakeHost()
        val lease = f.hybrid.attach(host)
        val first = f.hybrid.load(plain)
        val oldFinish = f.engine.finishes.single()
        val oldFailure = f.engine.failures.single()

        val bridged = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(page) }
        val transport = f.transports.single()
        oldFinish()
        oldFailure("OLD_ERROR")
        yield()
        assertFalse(bridged.isCompleted)
        assertEquals("DOCUMENT_REPLACED", failure { first.awaitReady() }.message)
        transport.ready.complete(Unit)
        val bridgedDocument = bridged.await()
        assertEquals(JsonPrimitive(1), lease.callJs("test"))

        val last = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(plain) }
        oldFinish()
        f.engine.failures[1]("OLD_BRIDGE_ERROR")
        yield()
        assertFalse(last.isCompleted)
        f.engine.finishes.last().invoke()
        assertNotSame(bridgedDocument, last.await())
        assertEquals(listOf(page.url, page.url, page.url), f.engine.urls)
        assertEquals(1, transport.closeCount)
        assertEquals(1, f.pluginCreations)
        assertSame(host, f.engine.host)
        assertTrue(lease.isActive)
    }

    @Test
    fun plainPreloadCanRetryAfterAMainDocumentFailure() = verify { f ->
        val broken = f.hybrid.load(plain)
        val oldFinish = f.engine.finishes.single()
        f.engine.failures.single()("DOCUMENT_HTTP_ERROR")
        assertEquals("DOCUMENT_HTTP_ERROR", failure { broken.awaitReady() }.message)

        val retry = async(start = CoroutineStart.UNDISPATCHED) { f.hybrid.preload(plain) }
        oldFinish()
        yield()
        assertFalse(retry.isCompleted)
        f.engine.finishes.last().invoke()
        assertNotSame(broken, retry.await())
        assertEquals(listOf(plain.url, plain.url), f.engine.urls)
        assertEquals(0, f.engine.closeCount)
    }

    @Test
    fun missingPageFinishedTimesOutAndLateCompletionCannotFinishARetry() = verify { f ->
        val request = plain.copy(startupTimeoutMs = 80)
        val timedOut = f.hybrid.load(request)
        val lateFinish = f.engine.finishes.single()
        assertEquals("STARTUP_TIMEOUT", failure { timedOut.awaitReady() }.message)
        val retry = f.hybrid.load(request)
        lateFinish()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { retry.awaitReady() }
        yield()
        assertFalse(pending.isCompleted)
        f.engine.finishes.last().invoke()
        pending.await()
        assertEquals(listOf(request.url, request.url), f.engine.urls)
    }

    @Test
    fun engineOnlyBackendRejectsBridgeBeforeReplacingPlainPage() = verify { f ->
        val engine = FakeEngine()
        val hybrid = Hybrid(Hybrid.Environment(f.dispatcher, {}, {}), Hybrid.Backend(engine), { true })
        try {
            val existing = hybrid.load(plain)
            assertEquals("JS_BRIDGE_UNAVAILABLE", failure { hybrid.load(page) }.message)
            engine.finishes.single().invoke()
            assertSame(existing, hybrid.preload(plain))
            assertEquals(listOf(plain.url), engine.urls)
            assertEquals(0, engine.stopCount)
        } finally {
            hybrid.close()
        }
    }

    @Test
    fun waiterAndStartupDeadlinesAreIndependentAndFailureCanRetryOnSameEngine() = verify { f ->
        f.readyImmediately = false
        val request = page.copy(startupTimeoutMs = 80)
        val first = f.hybrid.load(request)

        assertTrue(failure { first.awaitReady(1) } is TimeoutCancellationException)
        assertEquals(0, f.transports.single().closeCount)
        assertEquals("STARTUP_TIMEOUT", failure { first.awaitReady() }.message)
        assertEquals(1, f.transports.single().closeCount)
        assertEquals(0, f.engine.closeCount)

        f.readyImmediately = true
        val retry = f.hybrid.preload(request)
        assertNotSame(first, retry)
        assertEquals(listOf(request.url, request.url), f.engine.urls)
    }

    @Test
    fun documentFailureKeepsMountedHostAndAllowsAnotherLoad() = verify { f ->
        val lease = f.hybrid.attach(FakeHost())
        f.readyImmediately = false
        val broken = f.hybrid.load(page)
        f.engine.failures.single()("DOCUMENT_HTTP_ERROR")
        assertEquals("DOCUMENT_HTTP_ERROR", failure { broken.awaitReady() }.message)
        assertEquals(1, f.transports.single().closeCount)
        assertTrue(lease.isActive)

        f.readyImmediately = true
        f.hybrid.load(help).awaitReady()
        assertEquals(0, f.engine.closeCount)
        assertEquals(0, f.engine.detachCount)
    }

    @Test
    fun methodPermissionIsPerDocumentAndDeniedNavigationKeepsCurrentDocument() = verify { f ->
        val authorized = page.copy(allowedMethods = setOf("device"))
        f.hybrid.load(authorized).awaitReady()
        val first = f.transports.single()
        first.nativeHandler("device", emptyArgs)
        assertEquals(1, f.pluginCalls)

        assertEquals("URL_DENIED", failure { f.hybrid.load(page.copy(url = "http://bad.test")) }.message)
        assertSame(first, f.transports.single())
        assertEquals(0, first.closeCount)
        f.hybrid.load(help).awaitReady()
        val second = f.transports.last()
        assertEquals("DOCUMENT_REPLACED", failure { first.nativeHandler("device", emptyArgs) }.message)
        assertEquals("METHOD_NOT_ALLOWED", failure { second.nativeHandler("device", emptyArgs) }.message)
        assertEquals(1, f.pluginCalls)
    }

    @Test
    fun reentrantCloseWhileBindingAndRendererFailureReleaseOwnedResourcesOnce() = verify { f ->
        f.hybrid.load(page).awaitReady()
        val host = FakeHost(onBind = { f.hybrid.close() })
        assertEquals("HYBRID_CLOSED", failure { f.hybrid.attach(host) }.message)
        f.hybrid.close()
        assertEquals(1, host.unbindCount)
        assertEquals(1, f.engine.closeCount)
        assertEquals(1, f.transports.single().closeCount)

        val other = Fixture(f.dispatcher)
        val lease = other.hybrid.attach(FakeHost())
        other.hybrid.load(page).awaitReady()
        other.engine.invalidate("RENDERER_GONE")
        assertFalse(lease.isActive)
        assertEquals("RENDERER_GONE", failure { other.hybrid.load(help) }.message)
        assertEquals(1, other.engine.closeCount)
        assertEquals(1, other.transports.single().closeCount)
    }

    private fun verify(block: suspend CoroutineScope.(Fixture) -> Unit) {
        runBlocking {
            val fixture = Fixture(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
            try {
                block(fixture)
            } finally {
                fixture.hybrid.close()
            }
        }
    }

    private suspend fun failure(block: suspend () -> Unit): Throwable =
        runCatching { block() }.exceptionOrNull() ?: error("Expected failure")

    private class Fixture(val dispatcher: CoroutineDispatcher) {
        val engine = FakeEngine()
        val transports = mutableListOf<FakeTransport>()
        var readyImmediately = true
        var pluginCreations = 0
        var pluginCalls = 0
        val hybrid = Hybrid(
            environment = Hybrid.Environment(dispatcher, {}, {}),
            backend = Hybrid.Backend(engine) {
                FakeTransport(transports.size + 1, readyImmediately).also { transports += it }
            },
            allowUrl = { it.startsWith("https://example.test/") },
            plugins = listOf({
                pluginCreations++
                object : HybridPlugin {
                    override val methods = setOf("device")
                    override val requiresHost = false
                    override suspend fun handle(
                        method: String,
                        args: JsonObject,
                        host: HybridHost?
                    ): JsonElement {
                        pluginCalls++
                        return JsonPrimitive("device")
                    }
                }
            })
        )
    }

    private class FakeHost(private val onBind: () -> Unit = {}) : HybridHost {
        var unbindCount = 0

        override fun bind(lease: HostLease): () -> Unit {
            lease.setVisible(true)
            onBind()
            return { unbindCount++ }
        }
    }

    private class FakeEngine : WebEngine {
        var host: HybridHost? = null
        var closeCount = 0
        var stopCount = 0
        var detachCount = 0
        val urls = mutableListOf<String>()
        val visibility = mutableListOf<Boolean>()
        val finishes = mutableListOf<() -> Unit>()
        val failures = mutableListOf<(String) -> Unit>()
        lateinit var invalidate: (String) -> Unit

        override fun attach(host: HybridHost) {
            check(this.host == null)
            this.host = host
        }

        override fun detach() {
            host = null
            detachCount++
        }

        override fun load(url: String, onFailure: (String) -> Unit) {
            urls += url
            failures += onFailure
        }

        override fun load(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
            finishes += onPageFinished
            load(url, onFailure)
        }

        override fun stopLoading() {
            stopCount++
        }

        override fun setVisible(visible: Boolean) {
            visibility += visible
        }

        override fun onInvalidated(listener: (String) -> Unit) {
            invalidate = listener
        }

        override fun close() {
            closeCount++
        }
    }

    private class FakeTransport(private val id: Int, readyImmediately: Boolean) : Transport {
        val ready = CompletableDeferred<Unit>().also { if (readyImmediately) it.complete(Unit) }
        val callStarted = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<JsonElement>()
        var delayReply = false
        var awaitCount = 0
        var closeCount = 0
        lateinit var nativeHandler: suspend (String, JsonObject) -> JsonElement

        override fun bind(handler: suspend (method: String, args: JsonObject) -> JsonElement) {
            nativeHandler = handler
        }

        override suspend fun awaitReady() {
            awaitCount++
            ready.await()
        }

        override suspend fun call(method: String, args: JsonObject): JsonElement {
            callStarted.complete(Unit)
            return if (delayReply) reply.await() else JsonPrimitive(id)
        }

        override fun close() {
            closeCount++
        }
    }

    private companion object {
        val page = Hybrid.PageRequest("https://example.test/editor")
        val plain = page.copy(bridgeEnabled = false)
        val help = Hybrid.PageRequest("https://example.test/help")
        val emptyArgs = JsonObject(emptyMap())
    }
}
