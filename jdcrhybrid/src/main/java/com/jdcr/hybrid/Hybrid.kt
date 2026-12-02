package com.jdcr.hybrid

import com.jdcr.hybrid.internal.DocumentSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Owns one engine and at most one host attachment and one document session.
 * Creation, load, attachment and close use the UI thread. Suspend functions dispatch to it.
 */
class Hybrid(
    private val environment: Environment,
    private val backend: Backend,
    private val allowUrl: (String) -> Boolean,
    plugins: List<() -> HybridPlugin> = emptyList()
) {
    data class Environment(
        val uiDispatcher: CoroutineDispatcher,
        val checkUiThread: () -> Unit,
        val report: (Throwable) -> Unit
    ) {
        internal fun log(error: Throwable) {
            runCatching { report(error) }
        }

        internal inline fun cleanup(block: () -> Unit) {
            try {
                block()
            } catch (error: Exception) {
                log(error)
            }
        }
    }

    /** With the bridge enabled, readiness means a JS handshake; otherwise it means main-document load. */
    data class PageRequest(
        val url: String,
        val allowedMethods: Set<String> = emptySet(),
        val startupTimeoutMs: Long = 20_000,
        val bridgeEnabled: Boolean = true
    ) {
        init {
            require(url.isNotBlank()) { "EMPTY_URL" }
            require(startupTimeoutMs > 0) { "INVALID_STARTUP_TIMEOUT" }
            require(bridgeEnabled || allowedMethods.isEmpty()) { "METHODS_REQUIRE_JS_BRIDGE" }
        }
    }

    /** The engine lives until Hybrid closes. Each transport belongs to one navigation. */
    data class Backend(
        val engine: WebEngine,
        val createTransport: ((PageRequest) -> Transport)? = null
    )

    /** A specific load. Its readiness never changes to another document's readiness. */
    class Document internal constructor(
        val request: PageRequest,
        private val dispatcher: CoroutineDispatcher
    ) {
        private val ready = CompletableDeferred<Unit>()
        private var endCause: Exception? = null

        /** Caller's wait budget. A timeout here does not stop the document startup. */
        suspend fun awaitReady(timeoutMs: Long = 20_000) {
            require(timeoutMs > 0) { "INVALID_WAIT_TIMEOUT" }
            withContext(dispatcher) {
                withTimeout(timeoutMs) { waitUntilReady() }
            }
        }

        internal suspend fun waitUntilReady() {
            endCause?.let { throw it }
            ready.await()
            endCause?.let { throw it }
        }

        internal fun markReady() {
            ready.complete(Unit)
        }

        internal fun end(error: Exception) {
            endCause = error
            ready.completeExceptionally(error)
        }
    }

    private val pluginFactories = plugins.toList()
    private val engine = backend.engine
    private var lease: HostLease? = null
    private var document: DocumentSession? = null
    private var visible: Boolean? = null
    private var changing = false
    private var closeCause: Exception? = null
    private var disposed = false

    init {
        environment.checkUiThread()
        try {
            engine.onInvalidated { reason ->
                environment.checkUiThread()
                requestClose(IllegalStateException(reason))
            }
            checkOpen()
        } catch (error: Exception) {
            requestClose(error)
            throw error
        }
    }

    /** Begins a fresh document even if the URL is the same. The current host stays attached. */
    fun load(request: PageRequest): Document = edit { startDocument(validate(request)) }.handle

    /**
     * Starts or joins the current request and waits for its configured readiness signal.
     * The supplied timeout limits this waiter. PageRequest controls the shared startup deadline.
     */
    suspend fun preload(request: PageRequest, timeoutMs: Long = 20_000): Document {
        require(timeoutMs > 0) { "INVALID_WAIT_TIMEOUT" }
        val handle = withContext(environment.uiDispatcher) {
            edit {
                val validated = validate(request)
                document?.takeIf { it.request == validated && it.failure == null }
                    ?: startDocument(validated)
            }.handle
        }
        handle.awaitReady(timeoutMs)
        return handle
    }

    /** Mounts this WebView. Use transfer if another host is attached. */
    fun attach(host: HybridHost): HostLease = mount(host, transfer = false)

    /** Detaches the current host before moving the same view and document to [host]. */
    fun transfer(host: HybridHost): HostLease = mount(host, transfer = true)

    /** Releases the document, active lease and engine. Repeated calls are harmless. */
    fun close() {
        environment.checkUiThread()
        requestClose(null)
    }

    private fun validate(request: PageRequest): PageRequest {
        require(allowUrl(request.url)) { "URL_DENIED" }
        checkOpen()
        return request.copy(allowedMethods = request.allowedMethods.toSet())
    }

    private fun startDocument(request: PageRequest): DocumentSession {
        val createTransport = if (request.bridgeEnabled) {
            checkNotNull(backend.createTransport) { "JS_BRIDGE_UNAVAILABLE" }
        } else null
        retireDocument(IllegalStateException("DOCUMENT_REPLACED"), stopLoading = true)
        checkOpen()

        val transport = try {
            createTransport?.invoke(request.copy(allowedMethods = request.allowedMethods.toSet()))
        } catch (error: Exception) {
            refreshAfterCleanup()
            throw error
        }
        val session = DocumentSession(environment, request, transport, ::currentHost)
        document = session
        try {
            checkOpen()
            session.bind(pluginFactories) {
                checkOpen()
                session.failure?.let { throw it }
            }
            updateVisibility()
            checkOpen()
            session.load(engine) { reason ->
                environment.checkUiThread()
                failDocument(session, IllegalStateException(reason))
            }
            checkOpen()
            if (session.failure == null) {
                session.awaitStartup(
                    onReady = ::drainPending,
                    onFailure = { failDocument(session, it) }
                )
            }
            updateVisibility()
        } catch (error: Exception) {
            failDocument(session, error)
        }
        return session
    }

    private fun mount(host: HybridHost, transfer: Boolean): HostLease {
        val mounted = edit {
            check(lease == null || transfer) { "HOST_ALREADY_ATTACHED" }
            lease?.let(::detach)
            checkOpen()

            val owner = HostLease(this, host, environment)
            lease = owner
            try {
                engine.attach(host)
                checkOwner(owner)
                owner.binding = host.bind(owner)
                checkOwner(owner)
                updateVisibility()
                checkOwner(owner)
            } catch (error: Exception) {
                detach(owner)
                throw error
            }
            owner
        }
        checkOwner(mounted)
        return mounted
    }

    internal fun owns(owner: HostLease): Boolean =
        closeCause == null && lease === owner && !owner.closing

    internal fun setVisible(owner: HostLease, value: Boolean) {
        if (!owns(owner)) return
        owner.visible = value
        if (!changing) edit(::updateVisibility)
    }

    internal suspend fun awaitReady(owner: HostLease, timeoutMs: Long) {
        checkOwner(owner)
        requireDocument().withLease(owner, timeoutMs) { Unit }
    }

    internal suspend fun callJs(
        owner: HostLease,
        method: String,
        arguments: JsonObject,
        timeoutMs: Long
    ): JsonElement {
        checkOwner(owner)
        return requireDocument().callJs(owner, method, arguments, timeoutMs)
    }

    internal fun release(owner: HostLease) {
        if (lease !== owner || owner.closing) return
        owner.closing = true
        drainPending()
    }

    private fun requireDocument(): DocumentSession =
        document?.takeIf { it.failure == null } ?: error("NO_ACTIVE_DOCUMENT")

    private fun currentHost(): HostLease? =
        lease?.takeIf(::owns)

    private fun checkOwner(owner: HostLease) {
        checkOpen()
        check(owns(owner)) { "STALE_LEASE" }
    }

    private fun checkOpen() {
        closeCause?.let { throw it }
    }

    private inline fun <T> edit(block: () -> T): T {
        environment.checkUiThread()
        checkOpen()
        check(!changing) { "REENTRANT_OPERATION" }
        changing = true
        val result = try {
            block()
        } finally {
            changing = false
            drainPending()
        }
        checkOpen()
        return result
    }

    private fun failDocument(session: DocumentSession, error: Exception) {
        if (document !== session || closeCause != null || session.failure != null) return
        session.failure = error
        environment.log(error)
        drainPending()
    }

    private fun requestClose(error: Exception?) {
        if (closeCause != null) return
        closeCause = error ?: IllegalStateException("HYBRID_CLOSED")
        error?.let(environment::log)
        drainPending()
    }

    /** Platform callbacks can synchronously request cleanup from inside a UI operation. */
    private fun drainPending() {
        if (changing || disposed) return
        changing = true
        try {
            while (true) {
                val cause = closeCause
                if (cause != null) {
                    disposed = true
                    retireDocument(cause, stopLoading = false)
                    lease?.let(::detach)
                    environment.cleanup { engine.close() }
                    return
                }

                val failure = document?.failure
                if (failure != null) {
                    retireDocument(failure, stopLoading = true)
                    refreshAfterCleanup()
                    continue
                }

                val released = lease?.takeIf { it.closing }
                if (released != null) {
                    detach(released)
                    refreshAfterCleanup()
                    continue
                }

                val current = document
                if (current?.isReady == true) {
                    refreshAfterCleanup()
                    if (closeCause != null || current.failure != null || lease?.closing == true) continue
                }
                break
            }
        } finally {
            changing = false
        }
        document?.takeIf { it.isReady }?.handle?.markReady()
    }

    private fun detach(owner: HostLease) {
        if (lease !== owner) return
        lease = null
        owner.closing = true
        val unbind = owner.binding
        owner.clearOwner()
        owner.job.cancel()

        environment.cleanup { unbind?.invoke() }
        try {
            engine.detach()
        } catch (error: Exception) {
            requestClose(error)
        }
    }

    private fun retireDocument(cause: Exception, stopLoading: Boolean) {
        val previous = document ?: return
        document = null
        previous.close(cause)
        if (stopLoading) {
            try {
                engine.stopLoading()
            } catch (error: Exception) {
                requestClose(error)
            }
        }
    }

    private fun refreshAfterCleanup() {
        if (closeCause == null) environment.cleanup(::updateVisibility)
    }

    private fun updateVisibility() {
        val next = lease?.visible ?: (document?.isStarting == true)
        if (visible == next) return
        try {
            engine.setVisible(next)
            visible = next
        } catch (error: Exception) {
            requestClose(error)
            throw error
        }
    }
}
