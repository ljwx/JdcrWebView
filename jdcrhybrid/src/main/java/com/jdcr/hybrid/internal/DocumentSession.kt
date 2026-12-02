package com.jdcr.hybrid.internal

import com.jdcr.hybrid.HostLease
import com.jdcr.hybrid.Hybrid
import com.jdcr.hybrid.HybridPlugin
import com.jdcr.hybrid.Transport
import com.jdcr.hybrid.WebEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Bridge, permissions and jobs for one main document. */
internal class DocumentSession(
    private val environment: Hybrid.Environment,
    val request: Hybrid.PageRequest,
    private val transport: Transport?,
    private val currentHost: () -> HostLease?
) {
    val handle = Hybrid.Document(request.copy(allowedMethods = request.allowedMethods.toSet()), environment.uiDispatcher)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + environment.uiDispatcher)
    private val pageFinished = if (transport == null) CompletableDeferred<Unit>(job) else null
    private val plugins = mutableListOf<HybridPlugin>()
    private val methods = mutableMapOf<String, HybridPlugin>()
    private var ready = false
    private var closed = false

    var failure: Exception? = null
    val isStarting: Boolean get() = !ready && !closed && failure == null
    val isReady: Boolean get() = ready && !closed && failure == null

    fun bind(factories: List<() -> HybridPlugin>, checkActive: () -> Unit) {
        val bridge = transport ?: return
        factories.forEach { factory ->
            val plugin = factory()
            plugins += plugin
            checkActive()
            plugin.methods.forEach { name ->
                check(methods.put(name, plugin) == null) { "DUPLICATE_METHOD: $name" }
            }
            checkActive()
        }
        bridge.bind(::invokeNative)
        checkActive()
    }

    fun load(engine: WebEngine, onFailure: (String) -> Unit) {
        val signal = pageFinished
        if (signal == null) {
            engine.load(request.url, onFailure)
        } else {
            engine.load(request.url, onPageFinished = { signal.complete(Unit) }, onFailure = onFailure)
        }
    }

    fun awaitStartup(onReady: () -> Unit, onFailure: (Exception) -> Unit) {
        scope.launch {
            try {
                val completed = withTimeoutOrNull(request.startupTimeoutMs) {
                    if (transport != null) transport.awaitReady() else checkNotNull(pageFinished).await()
                    true
                } == true
                check(completed) { "STARTUP_TIMEOUT" }
                checkOpen()
                ready = true
                onReady()
            } catch (error: Exception) {
                if (!closed && failure == null) onFailure(error)
            }
        }
    }

    suspend fun callJs(
        owner: HostLease,
        method: String,
        arguments: JsonObject,
        timeoutMs: Long
    ): JsonElement {
        require(method.isNotBlank()) { "EMPTY_METHOD" }
        val bridge = checkNotNull(transport) { "JS_BRIDGE_DISABLED" }
        return withLease(owner, timeoutMs) { bridge.call(method, arguments) }
    }

    suspend fun <T> withLease(owner: HostLease, timeoutMs: Long, block: suspend () -> T): T {
        require(timeoutMs > 0) { "INVALID_WAIT_TIMEOUT" }
        checkOwner(owner)
        return withTimeout(timeoutMs) {
            runOwned(owner) {
                handle.waitUntilReady()
                checkOwner(owner)
                block().also { checkOwner(owner) }
            }
        }
    }

    private suspend fun invokeNative(method: String, arguments: JsonObject): JsonElement =
        withContext(environment.uiDispatcher) {
            checkOpen()
            check(ready) { "DOCUMENT_NOT_READY" }
            check(method in request.allowedMethods) { "METHOD_NOT_ALLOWED" }
            val plugin = methods[method] ?: error("METHOD_NOT_FOUND")
            val owner = if (plugin.requiresHost || plugin.requiresVisible) {
                currentHost() ?: error("HOST_REQUIRED")
            } else {
                null
            }
            if (plugin.requiresVisible) check(owner?.visible == true) { "NOT_VISIBLE" }

            runOwned(owner) {
                checkOpen()
                if (owner != null) checkOwner(owner)
                plugin.handle(method, arguments, owner?.host).also {
                    checkOpen()
                    if (owner != null) checkOwner(owner)
                }
            }
        }

    /** Scope each operation to the document and, when present, the host attachment. */
    private suspend fun <T> runOwned(owner: HostLease?, block: suspend () -> T): T {
        try {
            return owned(scope) {
                if (owner == null) block() else owned(owner.scope, block)
            }
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw failure ?: error
        }
    }

    private suspend fun <T> owned(scope: CoroutineScope, block: suspend () -> T): T {
        val task = scope.async { block() }
        try {
            return task.await()
        } finally {
            task.cancel()
        }
    }

    private fun checkOwner(owner: HostLease) {
        checkOpen()
        check(currentHost() === owner) { "STALE_LEASE" }
    }

    private fun checkOpen() {
        failure?.let { throw it }
        check(!closed) { "DOCUMENT_CLOSED" }
    }

    fun close(cause: Exception) {
        if (closed) return
        closed = true
        failure = failure ?: cause
        handle.end(failure ?: cause)
        job.cancel()
        environment.cleanup { transport?.close() }
        plugins.asReversed().forEach { environment.cleanup { it.close() } }
        plugins.clear()
        methods.clear()
    }
}
